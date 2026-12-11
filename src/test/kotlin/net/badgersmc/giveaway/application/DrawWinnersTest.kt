package net.badgersmc.giveaway.application

import net.badgersmc.giveaway.domain.Entry
import net.badgersmc.giveaway.domain.Giveaway
import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.GiveawayState
import net.badgersmc.giveaway.domain.PrizeAttempt
import net.badgersmc.giveaway.domain.Winner
import net.badgersmc.giveaway.domain.WinnerHandle
import net.badgersmc.giveaway.domain.ports.CelebrationBroadcaster
import net.badgersmc.giveaway.domain.ports.DrawJournal
import net.badgersmc.giveaway.domain.ports.EntryReservation
import net.badgersmc.giveaway.domain.ports.Logger
import net.badgersmc.giveaway.domain.ports.RandomDraw
import net.badgersmc.giveaway.infrastructure.persistence.DatabaseFactory
import net.badgersmc.giveaway.infrastructure.persistence.ExposedDrawJournal
import net.badgersmc.giveaway.infrastructure.persistence.ExposedEntryRepository
import net.badgersmc.giveaway.infrastructure.persistence.ExposedGiveawayRepository
import net.badgersmc.giveaway.infrastructure.persistence.ExposedWinnerRepository
import net.badgersmc.giveaway.infrastructure.persistence.Migrations
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.*

/** Actual SQLite journal and startup entry point with a deterministic, tick-gated console replacement. */
class DrawWinnersTest {
    @TempDir lateinit var temp: File
    private lateinit var factory: DatabaseFactory
    private val now = Instant.parse("2026-05-25T12:00:00Z")
    private val id = GiveawayId(UUID.randomUUID())
    private val alice = UUID(0L, 1L)
    private val bob = UUID(0L, 2L)
    private val carol = UUID(0L, 3L)
    private val giveaways = ExposedGiveawayRepository()
    private val entries = ExposedEntryRepository()
    private val durable = ExposedDrawJournal()
    private val calls = mutableListOf<String>()
    private val announcements = mutableListOf<List<WinnerHandle>>()
    private val log = mutableListOf<String>()
    private var picks = 0
    private val logger = object : Logger {
        override fun info(message: String) { log += message }
        override fun warn(message: String) { log += message }
    }
    private val celebration = object : CelebrationBroadcaster {
        override fun announce(giveaway: Giveaway, winners: List<WinnerHandle>) { announcements += winners }
        override fun notifyCancellation(giveaway: Giveaway) = Unit
        override fun notifyNew(giveaway: Giveaway) = Unit
    }

    @BeforeEach fun boot() {
        factory = DatabaseFactory(temp, "fixture.db")
        Migrations.run()
    }

    @AfterEach fun close() = factory.close()

    private fun reboot() {
        close()
        boot()
    }

    private fun seed(state: GiveawayState = GiveawayState.ACTIVE, command: String = "award <player>") {
        giveaways.save(Giveaway(id, "Test giveaway", command = command, scheduledAt = now.minusSeconds(120),
            endsAt = now.minusSeconds(1), maxWinners = 2, state = state, createdBy = carol))
    }

    private fun entrant(player: UUID) = Entry(id, player, now.minusSeconds(20))

    private inner class Runner(journal: DrawJournal = durable,
        private val respond: (String) -> Boolean = { true },
        private val name: (UUID) -> String? = { if (it == alice) "Alice" else "Bob" },
    ) {
        val tasks = ArrayDeque<() -> Unit>()
        val draw = DrawWinners(
            journal, object : RandomDraw {
                override fun <T> pick(k: Int, from: List<T>): List<T> { picks++; return from.take(k) }
            }, { name(it) }, { template, _, winner -> template.replace("<player>", winner) },
            { command ->
                val claimed = durable.inspect(id)!!.attempts.single { it.state == PrizeAttempt.IN_FLIGHT && it.winner ==
                    if (command == "award Alice") alice else bob }
                assertEquals(PrizeAttempt.IN_FLIGHT, claimed.state, "fence must be durable before the command")
                calls += command
                respond(command)
            },
            celebration, logger, { now }, { tasks.addLast(it) },
        )

        fun startup() = ResumeGiveawaysOnStartup(giveaways, { draw(it) }, draw::resume, { now }, logger)()
        fun tick() = tasks.removeFirst()()
        fun drain() {
            repeat(8) { if (tasks.isNotEmpty()) tick() }
            assertTrue(tasks.isEmpty(), "recovery should terminate")
        }
    }

    @Test fun `fresh expiry freezes the exact selection before the first tick and never reruns on restart`() {
        seed()
        listOf(alice, bob).forEach { assertEquals(EntryReservation.ACCEPTED, entries.insertWhileOpen(entrant(it))) }
        val runner = Runner()
        assertEquals(DrawResult.Drawn(2), runner.draw(id))
        assertEquals(DrawResult.NotActive, runner.draw(id))
        assertEquals(GiveawayState.DRAWING, giveaways.findById(id)?.state)
        assertEquals(listOf(alice, bob), durable.inspect(id)?.storedWinnerIds)
        assertTrue(calls.isEmpty(), "queued is not accepted")
        assertEquals(EntryReservation.CLOSED, entries.insertWhileOpen(entrant(carol)))
        val canceller = CancelGiveaway(giveaways, celebration)
        assertEquals(CancelResult.AlreadyFinal, canceller(id))
        runner.drain()
        assertEquals(listOf("award Alice", "award Bob"), calls)
        assertEquals(listOf(PrizeAttempt.ACCEPTED_UNVERIFIED, PrizeAttempt.ACCEPTED_UNVERIFIED),
            durable.inspect(id)?.attempts?.map { it.state })
        assertEquals(GiveawayState.COMPLETED, giveaways.findById(id)?.state)
        assertEquals(1, announcements.size)
        reboot()
        Runner().apply { startup(); drain(); draw.resume(id); drain() }
        assertEquals(2, calls.size)
        assertEquals(1, picks)
        assertEquals(1, announcements.size)
    }

    @Test fun `restart after commit before any dispatch recovers fixed winners and does not select again`() {
        seed()
        entries.insert(entrant(alice))
        val first = Runner()
        assertEquals(DrawResult.Drawn(1), first.draw(id))
        assertTrue(calls.isEmpty())
        assertEquals(PrizeAttempt.PENDING, durable.inspect(id)?.attempts?.single()?.state)
        reboot() // previous scheduler queue is intentionally discarded
        Runner().apply { startup(); drain() }
        assertEquals(listOf("award Alice"), calls)
        assertEquals(1, picks)
        assertEquals(listOf(alice), durable.inspect(id)?.storedWinnerIds)
    }

    @Test fun `dispatch before outcome persistence stays ambiguous and only remaining pending winner runs`() {
        seed()
        listOf(alice, bob).forEach { entries.insert(entrant(it)) }
        val brokenWrite = object : DrawJournal by durable {
            override fun recordOutcome(id: GiveawayId, winner: UUID, state: PrizeAttempt, now: Instant, note: String?): Boolean =
                error("simulated outcome-write failure after the console returned")
        }
        Runner(brokenWrite).apply { draw(id); drain() }
        assertEquals(listOf("award Alice"), calls)
        assertEquals(PrizeAttempt.IN_FLIGHT, durable.inspect(id)?.attempts?.first()?.state)
        reboot()
        Runner().apply { startup(); drain() }
        assertEquals(listOf("award Alice", "award Bob"), calls)
        assertEquals(GiveawayState.DRAWING, giveaways.findById(id)?.state)
        assertEquals(1, picks)
        assertTrue(log.any { alice.toString() in it && "IN_FLIGHT" in it })
        assertTrue(announcements.isEmpty())
        assertFalse(durable.reconcile(id, bob, "CONSOLE", "case-123", now))
        assertTrue(durable.reconcile(id, alice, "CONSOLE", "case-123", now))
        assertTrue(durable.finish(id))
        assertFalse(durable.reconcile(id, alice, "CONSOLE", "case-123", now))
        val record = durable.inspect(id)!!.attempts.first()
        assertEquals(PrizeAttempt.OPERATOR_RECONCILED, record.state)
        assertEquals("case-123", record.note)
        assertEquals("CONSOLE", record.reviewedBy)
        assertEquals(2, calls.size)
    }

    @Test fun `legacy partial winner rows are evidence only and explicit acknowledgement cannot pay or redraw`() {
        seed(GiveawayState.DRAWING)
        ExposedWinnerRepository().insert(Winner(id, alice, now.minusSeconds(10)))
        entries.insert(entrant(bob))
        Runner().apply { startup(); drain() }
        assertTrue(calls.isEmpty())
        assertEquals(0, picks)
        assertTrue(log.any { "legacy" in it && alice.toString() in it })
        assertTrue(durable.inspect(id)!!.legacy)
        assertEquals(GiveawayState.DRAWING, giveaways.findById(id)?.state)
        assertFalse(durable.finish(id))
        assertFalse(durable.reconcile(id, alice, "CONSOLE", "case-234", now))
        assertTrue(durable.reconcile(id, null, "CONSOLE", "case-234", now))
        assertEquals("case-234", durable.inspect(id)?.legacyReference)
        assertEquals(listOf(alice), durable.inspect(id)?.storedWinnerIds)
        assertEquals(GiveawayState.COMPLETED, giveaways.findById(id)?.state)
        assertTrue(calls.isEmpty())
        assertTrue(announcements.isEmpty())
    }

    @Test fun `zero winners has a real plan unlike a legacy draw and blank command needs no attempts`() {
        seed(command = "")
        Runner().apply { draw(id); drain() }
        assertFalse(durable.inspect(id)!!.legacy)
        assertEquals(emptyList(), durable.inspect(id)?.storedWinnerIds)
        assertEquals(GiveawayState.COMPLETED, giveaways.findById(id)?.state)
        assertTrue(calls.isEmpty())
    }

    @Test fun `blank command with winners still announces without dispatch`() {
        seed(command = "   ")
        entries.insert(entrant(alice))
        Runner().apply { startup(); drain() }
        assertEquals(PrizeAttempt.NOT_REQUIRED, durable.inspect(id)!!.attempts.single().state)
        assertEquals(1, announcements.size)
        assertTrue(calls.isEmpty())
    }

    @Test fun `refused command or unresolved name requires review and is not replayed`() {
        seed()
        listOf(alice, bob).forEach { entries.insert(entrant(it)) }
        Runner(respond = { false }, name = { if (it == alice) "Alice" else null }).apply { startup(); drain() }
        assertEquals(listOf("award Alice"), calls)
        assertEquals(listOf("CONSOLE_DID_NOT_ACCEPT", "NO_VERIFIED_NAME"), durable.inspect(id)!!.attempts.map { it.note })
        reboot()
        Runner().apply { startup(); drain() }
        assertEquals(listOf("award Alice"), calls)
        assertEquals(GiveawayState.DRAWING, giveaways.findById(id)?.state)
    }

    @Test fun `invalid draw selection rolls back lifecycle and plan atomically`() {
        seed()
        listOf(alice, bob).forEach { entries.insert(entrant(it)) }
        assertFailsWith<IllegalStateException> { durable.prepare(id, now) { _, _ -> listOf(alice, alice) } }
        assertEquals(GiveawayState.ACTIVE, giveaways.findById(id)?.state)
        assertTrue(durable.inspect(id)!!.storedWinnerIds.isEmpty())
        assertTrue(durable.inspect(id)!!.legacy)
        assertTrue(calls.isEmpty())
    }
}
