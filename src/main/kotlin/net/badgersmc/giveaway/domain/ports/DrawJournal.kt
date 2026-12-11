package net.badgersmc.giveaway.domain.ports

import net.badgersmc.giveaway.domain.DrawRecovery
import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.PrizeAttempt
import java.time.Instant
import java.util.UUID

interface DrawJournal {
    /** Commits ACTIVE -> DRAWING and the entire immutable selection together; no side effects in pick. */
    fun prepare(id: GiveawayId, now: Instant, pick: (Int, List<UUID>) -> List<UUID>): DrawRecovery?
    fun inspect(id: GiveawayId): DrawRecovery?
    fun claim(id: GiveawayId, winner: UUID, now: Instant): Boolean
    fun recordOutcome(id: GiveawayId, winner: UUID, state: PrizeAttempt, now: Instant, note: String? = null): Boolean
    fun finish(id: GiveawayId): Boolean
    /** Records an operator's external reconciliation; never executes a prize command. Null winner is legacy only. */
    fun reconcile(id: GiveawayId, winner: UUID?, actor: String, reference: String, now: Instant): Boolean
}
