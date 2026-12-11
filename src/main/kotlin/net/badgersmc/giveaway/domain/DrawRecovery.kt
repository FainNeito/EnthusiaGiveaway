package net.badgersmc.giveaway.domain

import java.time.Instant
import java.util.UUID

/** Console outcomes describe an attempt, not a prize receipt. */
enum class PrizeAttempt {
    PENDING, NOT_REQUIRED, IN_FLIGHT, ACCEPTED_UNVERIFIED, REVIEW_REQUIRED, OPERATOR_RECONCILED;

    val mayCloseDraw: Boolean
        get() = this == NOT_REQUIRED || this == ACCEPTED_UNVERIFIED || this == OPERATOR_RECONCILED
}

data class PrizeRecord(
    val winner: UUID,
    val state: PrizeAttempt,
    val changedAt: Instant,
    val note: String? = null,
    val reviewedBy: String? = null,
)

data class DrawRecovery(
    val giveaway: Giveaway,
    val storedWinnerIds: List<UUID>,
    val attempts: List<PrizeRecord>,
    val legacy: Boolean,
    val consistent: Boolean,
    val legacyReviewedBy: String? = null,
    val legacyReference: String? = null,
)
