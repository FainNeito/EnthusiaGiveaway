package net.badgersmc.giveaway.infrastructure.persistence

import net.badgersmc.giveaway.domain.Entry
import net.badgersmc.giveaway.domain.Giveaway
import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.GiveawayState
import net.badgersmc.giveaway.domain.Winner
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Integration check for INFRA-03 — exercises Hikari + Exposed against a
 * real on-disk SQLite file in a JUnit-managed temp directory.
 */
class MigrationsIntegrationTest {

    @Test
    fun `creates schema in a fresh data folder and is idempotent`(@TempDir tempDir: Path) {
        val dataFolder = File(tempDir.toFile(), "EnthusiaGiveaway")
        val factory = DatabaseFactory(dataFolder, "giveaways.db")
        try {
            Migrations.run()
            Migrations.run() // second call must be a no-op

            assertTrue(File(dataFolder, "giveaways.db").exists(), "DB file should be created")

            // After migration, no further DDL should be needed.
            transaction {
                val pending = SchemaUtils.statementsRequiredToActualizeScheme(
                    GiveawaysTable, EntriesTable, WinnersTable, DrawPlansTable, PrizeAttemptsTable
                )
                assertEquals(
                    emptyList(), pending,
                    "schema should be in sync after Migrations.run() — pending: $pending"
                )
            }
        } finally {
            factory.close()
        }
    }
    @Test
    fun `upgrade preserves legacy entrants and winner evidence without fabricating a journal`(@TempDir tempDir: Path) {
        val folder = tempDir.toFile()
        val id = GiveawayId(UUID.randomUUID())
        val winner = UUID.randomUUID()
        val entrant = UUID.randomUUID()
        val now = Instant.EPOCH.plusSeconds(100)
        val old = DatabaseFactory(folder, "legacy.db")
        try {
            transaction { SchemaUtils.create(GiveawaysTable, EntriesTable, WinnersTable) }
            ExposedGiveawayRepository().save(Giveaway(id, "Legacy", command = "say fixture", scheduledAt = now.minusSeconds(60),
                endsAt = now.minusSeconds(5), maxWinners = 2, state = GiveawayState.DRAWING, createdBy = entrant))
            ExposedEntryRepository().insert(Entry(id, entrant, now.minusSeconds(10)))
            ExposedWinnerRepository().insert(Winner(id, winner, now))
        } finally {
            old.close()
        }
        val upgraded = DatabaseFactory(folder, "legacy.db")
        try {
            repeat(2) { Migrations.run() }
            val recovery = requireNotNull(ExposedDrawJournal().inspect(id))
            assertEquals(GiveawayState.DRAWING, recovery.giveaway.state)
            assertTrue(recovery.legacy)
            assertEquals(emptyList(), recovery.attempts)
            assertEquals(listOf(winner), recovery.storedWinnerIds)
            assertEquals(listOf(entrant), ExposedEntryRepository().playerUuidsFor(id))
        } finally {
            upgraded.close()
        }
    }

}
