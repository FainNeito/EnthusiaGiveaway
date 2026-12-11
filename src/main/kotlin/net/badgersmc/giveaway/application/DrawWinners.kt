package net.badgersmc.giveaway.application

import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.GiveawayState
import net.badgersmc.giveaway.domain.PrizeAttempt
import net.badgersmc.giveaway.domain.WinnerHandle
import net.badgersmc.giveaway.domain.ports.CelebrationBroadcaster
import net.badgersmc.giveaway.domain.ports.Clock
import net.badgersmc.giveaway.domain.ports.CommandExecutor
import net.badgersmc.giveaway.domain.ports.DrawJournal
import net.badgersmc.giveaway.domain.ports.DrawTask
import net.badgersmc.giveaway.domain.ports.Logger
import net.badgersmc.giveaway.domain.ports.PlaceholderExpander
import net.badgersmc.giveaway.domain.ports.PlayerNameLookup
import net.badgersmc.giveaway.domain.ports.RandomDraw
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DrawWinners(
    private val journal: DrawJournal,
    private val draw: RandomDraw,
    private val nameLookup: PlayerNameLookup,
    private val placeholders: PlaceholderExpander,
    private val commands: CommandExecutor,
    private val celebration: CelebrationBroadcaster,
    private val logger: Logger,
    private val clock: Clock,
    private val task: DrawTask,
) {
    private val queued = ConcurrentHashMap.newKeySet<GiveawayId>()

    operator fun invoke(id: GiveawayId): DrawResult {
        val plan = journal.prepare(id, clock.now(), draw::pick)
            ?: return if (journal.inspect(id) == null) DrawResult.NotFound else DrawResult.NotActive
        logger.info("Giveaway ${id.value}: recorded ${plan.storedWinnerIds.size} winners; prize delivery is not verified by the draw")
        if (plan.giveaway.command.isBlank()) logger.warn("Giveaway ${id.value} has no prize command")
        resume(id)
        return DrawResult.Drawn(plan.storedWinnerIds.size)
    }

    /** Distinct entry point: never selects winners. A legacy DRAWING has no proof any dispatch is safe. */
    fun resume(id: GiveawayId) {
        if (!queued.add(id)) return
        enqueue(id)
    }

    private fun enqueue(id: GiveawayId) {
        try {
            task.enqueue { step(id) }
        } catch (e: Exception) {
            queued.remove(id)
            logger.warn("Giveaway ${id.value}: recovery task not queued (${e.javaClass.simpleName}); use recovery status")
        }
    }

    private fun step(id: GiveawayId) {
        var more = false
        try {
            val plan = journal.inspect(id) ?: return
            if (plan.giveaway.state != GiveawayState.DRAWING) return
            if (plan.legacy || !plan.consistent) {
                logger.warn("Giveaway ${id.value}: ${if (plan.legacy) "legacy draw without a dispatch journal" else "inconsistent draw journal"}; no replay; stored winners=${plan.storedWinnerIds.joinToString()}; use recovery status")
                return
            }
            val pending = plan.attempts.firstOrNull { it.state == PrizeAttempt.PENDING }
            if (pending != null) {
                // One irreversible dispatch at most per platform tick, with a committed fence before dispatch.
                if (journal.claim(id, pending.winner, clock.now())) {
                    attempt(id, pending.winner, plan.giveaway.command)
                }
                more = true
                return
            }
            val unresolved = plan.attempts.filterNot { it.state.mayCloseDraw }
            if (unresolved.isNotEmpty()) {
                logger.warn("Giveaway ${id.value}: operator review needed; no replay for " +
                    unresolved.joinToString { "${it.winner}:${it.state}" })
                return
            }
            if (journal.finish(id)) {
                val handles = plan.storedWinnerIds.map { WinnerHandle(it, nameLookup.nameOf(it) ?: "Unknown player") }
                // This is a winner announcement only. Do not repeat it after completion.
                celebration.announce(plan.giveaway, handles)
                logger.info("Giveaway ${id.value}: draw lifecycle closed; console acceptance is not prize delivery")
            }
        } catch (e: Exception) {
            logger.warn("Giveaway ${id.value}: draw recovery interrupted (${e.javaClass.simpleName}); inspect journal before any action")
        } finally {
            if (more) enqueue(id) else queued.remove(id)
        }
    }

    private fun attempt(id: GiveawayId, winner: UUID, template: String) {
        val outcome = try {
            val name = nameLookup.nameOf(winner)
            if (name == null || !COMMAND_SAFE_PLAYER_NAME.matches(name)) {
                PrizeAttempt.REVIEW_REQUIRED to "NO_VERIFIED_NAME"
            } else {
                val expanded = placeholders.expand(template, winner, name)
                when {
                    expanded.isBlank() -> PrizeAttempt.REVIEW_REQUIRED to "EMPTY_EXPANSION"
                    commands.dispatch(expanded) -> PrizeAttempt.ACCEPTED_UNVERIFIED to null
                    else -> PrizeAttempt.REVIEW_REQUIRED to "CONSOLE_DID_NOT_ACCEPT"
                }
            }
        } catch (e: Exception) {
            PrizeAttempt.REVIEW_REQUIRED to "ATTEMPT_EXCEPTION_${e.javaClass.simpleName}"
        }
        // Failure here must leave IN_FLIGHT (possible side effect); it is never reissued.
        check(journal.recordOutcome(id, winner, outcome.first, clock.now(), outcome.second)) {
            "Prize journal no longer IN_FLIGHT"
        }
    }

    private companion object {
        // Bukkit may expose a Floodgate-prefixed name; accept a single safe argument, not a fabricated player name.
        val COMMAND_SAFE_PLAYER_NAME = Regex("[A-Za-z0-9_.-]{1,32}")
    }
}
