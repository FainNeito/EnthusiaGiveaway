package net.badgersmc.giveaway.application

import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.GiveawayState
import net.badgersmc.giveaway.domain.ports.Clock
import net.badgersmc.giveaway.domain.ports.GiveawayRepository
import net.badgersmc.giveaway.domain.ports.Logger

/** Missed expiry may start a new draw. Already drawing is strictly recovery, never selection. */
class ResumeGiveawaysOnStartup(
    private val giveaways: GiveawayRepository,
    private val drawExpired: (GiveawayId) -> Unit,
    private val recover: (GiveawayId) -> Unit,
    private val clock: Clock,
    private val logger: Logger,
) {
    operator fun invoke() {
        val now = clock.now()
        giveaways.listByState(GiveawayState.DRAWING).forEach { run(it.id, recover) }
        giveaways.listByState(GiveawayState.ACTIVE)
            .filter { !it.endsAt.isAfter(now) }
            .forEach { run(it.id, drawExpired) }
    }

    private fun run(id: GiveawayId, operation: (GiveawayId) -> Unit) {
        try {
            operation(id)
        } catch (e: Exception) {
            logger.warn("Giveaway ${id.value}: startup draw check failed (${e.javaClass.simpleName}); use recovery status")
        }
    }
}
