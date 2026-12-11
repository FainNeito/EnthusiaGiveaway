package net.badgersmc.giveaway.infrastructure.bukkit

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import net.badgersmc.giveaway.application.DrawWinners
import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.ports.DrawJournal
import net.badgersmc.giveaway.domain.ports.Logger
import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import io.mockk.verify

class GiveawayRecoveryCommandTest {
    private val id = GiveawayId(UUID.randomUUID())
    private val winner = UUID.randomUUID()
    private val now = Instant.EPOCH

    @Test fun `ordinary player cannot inspect resume or acknowledge`() {
        val actor = mockk<Player>(relaxed = true)
        val journal = mockk<DrawJournal>()
        val draws = mockk<DrawWinners>()
        val command = GiveawayRecoveryCommand(journal, draws, { now }, mockk<Logger>(relaxed = true))
        command.execute(actor, arrayOf("recovery", "status", id.value.toString()))
        command.execute(actor, arrayOf("recovery", "resume", id.value.toString()))
        command.execute(actor, arrayOf("recovery", "reconcile", id.value.toString(), winner.toString(), "case-1"))
        verify(exactly = 0) { journal.inspect(any()) }
        verify(exactly = 0) { journal.reconcile(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { draws.resume(any()) }
    }

    @Test fun `acknowledgement records operator evidence without scheduling dispatch`() {
        val console = mockk<ConsoleCommandSender>(relaxed = true)
        val journal = mockk<DrawJournal> {
            every { reconcile(id, winner, "CONSOLE", "case-1", now) } returns true
            every { finish(id) } returns true
        }
        val draws = mockk<DrawWinners>()
        val command = GiveawayRecoveryCommand(journal, draws, { now }, mockk<Logger>(relaxed = true))
        command.execute(console, arrayOf("recovery", "reconcile", id.value.toString(), winner.toString(), "case-1"))
        verify(exactly = 1) { journal.reconcile(id, winner, "CONSOLE", "case-1", now) }
        verify(exactly = 0) { draws.resume(any()) }
    }

    @Test fun `name lookup neither guesses offline names nor redirects a reused name to its new owner`() {
        val oldName = ".OldName"
        val target = mockk<OfflinePlayer> { every { name } returns oldName }
        val different = mockk<OfflinePlayer> { every { uniqueId } returns UUID.randomUUID() }
        val original = mockk<OfflinePlayer> { every { uniqueId } returns winner }
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getPlayer(winner) } returns null
            every { Bukkit.getOfflinePlayer(winner) } returns target
            every { Bukkit.getOfflinePlayerIfCached(oldName) } returnsMany listOf(null, different, original)
            val lookup = BukkitNameLookup()
            assertNull(lookup.nameOf(winner))
            assertNull(lookup.nameOf(winner))
            assertEquals(oldName, lookup.nameOf(winner))
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }
}
