package net.badgersmc.giveaway.infrastructure.persistence

import net.badgersmc.giveaway.domain.DrawRecovery
import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.GiveawayState
import net.badgersmc.giveaway.domain.PrizeAttempt
import net.badgersmc.giveaway.domain.PrizeRecord
import net.badgersmc.giveaway.domain.ports.DrawJournal
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.Instant
import java.util.UUID

/** All authoritative transitions are SQLite transactions. No console action runs inside a transaction. */
class ExposedDrawJournal : DrawJournal {
    override fun prepare(id: GiveawayId, now: Instant, pick: (Int, List<UUID>) -> List<UUID>): DrawRecovery? = transaction {
        val key = id.value.toString()
        if (GiveawaysTable.update({
            (GiveawaysTable.id eq key) and (GiveawaysTable.state eq GiveawayState.ACTIVE.name) and
                (GiveawaysTable.endsAt lessEq now)
        }) { it[state] = GiveawayState.DRAWING.name } != 1) return@transaction null

        // Surviving winner data must never be replaced by newly picked winners.
        check(WinnersTable.selectAll().where { WinnersTable.giveawayId eq key }.empty())
        val row = GiveawaysTable.selectAll().where { GiveawaysTable.id eq key }.single()
        val entries = EntriesTable.selectAll().where { (EntriesTable.giveawayId eq key) and (EntriesTable.enteredAt less row[GiveawaysTable.endsAt]) }
            .map { UUID.fromString(it[EntriesTable.playerUuid]) }
        val winnerLimit = row[GiveawaysTable.maxWinners]
        val picked = pick(winnerLimit, entries)
        check(picked.size == minOf(winnerLimit, entries.size) && picked.distinct().size == picked.size &&
            entries.toHashSet().containsAll(picked))
        val prizeState = if (row[GiveawaysTable.command].isBlank()) PrizeAttempt.NOT_REQUIRED else PrizeAttempt.PENDING
        DrawPlansTable.insert {
            it[giveawayId] = key
            it[winnerCount] = picked.size
            it[plannedAt] = now
        }
        picked.forEach { uuid ->
            WinnersTable.insert {
                it[giveawayId] = key
                it[playerUuid] = uuid.toString()
                it[drawnAt] = now
            }
            PrizeAttemptsTable.insert {
                it[giveawayId] = key
                it[playerUuid] = uuid.toString()
                it[state] = prizeState.name
                it[changedAt] = now
            }
        }
        checkNotNull(read(id))
    }

    override fun inspect(id: GiveawayId): DrawRecovery? = transaction { read(id) }

    override fun claim(id: GiveawayId, winner: UUID, now: Instant): Boolean = transaction {
        if (!isDrawing(id)) return@transaction false
        change(id, winner, PrizeAttempt.PENDING, PrizeAttempt.IN_FLIGHT, now, null)
    }

    override fun recordOutcome(id: GiveawayId, winner: UUID, state: PrizeAttempt, now: Instant, note: String?): Boolean = transaction {
        require(state == PrizeAttempt.ACCEPTED_UNVERIFIED || state == PrizeAttempt.REVIEW_REQUIRED)
        if (!isDrawing(id)) return@transaction false
        change(id, winner, PrizeAttempt.IN_FLIGHT, state, now, note)
    }

    override fun finish(id: GiveawayId): Boolean = transaction {
        val plan = read(id) ?: return@transaction false
        if (plan.legacy || !plan.consistent || plan.attempts.any { !it.state.mayCloseDraw }) return@transaction false
        complete(id)
    }

    override fun reconcile(id: GiveawayId, winner: UUID?, actor: String, reference: String, now: Instant): Boolean = transaction {
        require(actor.isNotBlank() && reference.matches(Regex("[A-Za-z0-9._:/-]{3,120}")))
        val plan = read(id) ?: return@transaction false
        if (plan.giveaway.state != GiveawayState.DRAWING) return@transaction false
        if (plan.legacy) {
            if (winner != null || !plan.consistent) return@transaction false
            // Acknowledgement, not delivery: preserve the old winner rows and never invent replacements.
            DrawPlansTable.insert {
                it[giveawayId] = id.value.toString()
                it[winnerCount] = LEGACY_RECONCILED
                it[plannedAt] = now
                it[legacyReviewedBy] = actor
                it[legacyReference] = reference
            }
            check(complete(id))
            return@transaction true
        }
        if (!plan.consistent || winner == null) return@transaction false
        val attempt = plan.attempts.singleOrNull { it.winner == winner } ?: return@transaction false
        if (attempt.state !in setOf(PrizeAttempt.IN_FLIGHT, PrizeAttempt.REVIEW_REQUIRED)) return@transaction false
        change(id, winner, attempt.state, PrizeAttempt.OPERATOR_RECONCILED, now, reference, actor)
    }

    private fun read(id: GiveawayId): DrawRecovery? {
        val key = id.value.toString()
        val giveaway = GiveawaysTable.selectAll().where { GiveawaysTable.id eq key }.singleOrNull()?.toGiveaway()
            ?: return null
        val winners = WinnersTable.selectAll().where { WinnersTable.giveawayId eq key }
            .map { UUID.fromString(it[WinnersTable.playerUuid]) }.sortedBy(UUID::toString)
        val marker = DrawPlansTable.selectAll().where { DrawPlansTable.giveawayId eq key }.singleOrNull()
        val attempts = PrizeAttemptsTable.selectAll().where { PrizeAttemptsTable.giveawayId eq key }.map {
            PrizeRecord(
                UUID.fromString(it[PrizeAttemptsTable.playerUuid]),
                PrizeAttempt.valueOf(it[PrizeAttemptsTable.state]), it[PrizeAttemptsTable.changedAt],
                it[PrizeAttemptsTable.note], it[PrizeAttemptsTable.reviewedBy],
            )
        }.sortedBy { it.winner.toString() }
        val count = marker?.get(DrawPlansTable.winnerCount)
        val legacy = count == null || count == LEGACY_RECONCILED
        val consistent = if (legacy) attempts.isEmpty()
            else count == winners.size && attempts.map { it.winner } == winners
        return DrawRecovery(giveaway, winners, attempts, legacy, consistent,
            marker?.get(DrawPlansTable.legacyReviewedBy), marker?.get(DrawPlansTable.legacyReference))
    }

    private fun isDrawing(id: GiveawayId): Boolean =
        !GiveawaysTable.selectAll().where {
            (GiveawaysTable.id eq id.value.toString()) and (GiveawaysTable.state eq GiveawayState.DRAWING.name)
        }.empty()

    private fun complete(id: GiveawayId): Boolean = GiveawaysTable.update({
        (GiveawaysTable.id eq id.value.toString()) and (GiveawaysTable.state eq GiveawayState.DRAWING.name)
    }) { it[state] = GiveawayState.COMPLETED.name } == 1

    private fun change(id: GiveawayId, winner: UUID, from: PrizeAttempt, to: PrizeAttempt, now: Instant,
        detail: String?, actor: String? = null): Boolean = PrizeAttemptsTable.update({
        (PrizeAttemptsTable.giveawayId eq id.value.toString()) and
            (PrizeAttemptsTable.playerUuid eq winner.toString()) and (PrizeAttemptsTable.state eq from.name)
    }) {
        it[state] = to.name
        it[changedAt] = now
        it[note] = detail
        it[reviewedBy] = actor
    } == 1

    private companion object {
        const val LEGACY_RECONCILED = -1
    }
}
