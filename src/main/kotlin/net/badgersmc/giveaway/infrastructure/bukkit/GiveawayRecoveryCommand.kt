package net.badgersmc.giveaway.infrastructure.bukkit

import net.badgersmc.giveaway.application.DrawWinners
import net.badgersmc.giveaway.domain.GiveawayId
import net.badgersmc.giveaway.domain.ports.Clock
import net.badgersmc.giveaway.domain.ports.DrawJournal
import net.badgersmc.giveaway.domain.ports.Logger
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import java.util.UUID

internal class GiveawayRecoveryCommand(
    private val journal: DrawJournal,
    private val draws: DrawWinners,
    private val clock: Clock,
    private val logger: Logger,
) {
    fun allowed(sender: CommandSender): Boolean =
        sender is ConsoleCommandSender || (sender is Player && sender.hasPermission(PERMISSION))

    fun execute(sender: CommandSender, args: Array<out String>): Boolean {
        if (!allowed(sender)) {
            sender.sendMessage("You don't have permission to reconcile giveaways.")
            return true
        }
        val id = args.getOrNull(2)?.let(::parseUuid)?.let(::GiveawayId)
        if (id == null) return usage(sender)
        try {
            when (args[1].lowercase()) {
                "status" -> {
                    if (args.size != 3) return usage(sender)
                    val plan = journal.inspect(id)
                    if (plan == null) {
                        sender.sendMessage("Giveaway not found.")
                        return true
                    }
                    sender.sendMessage("Giveaway ${id.value}: ${plan.giveaway.state}. Console acceptance is not proof of prize delivery.")
                    if (!plan.consistent) sender.sendMessage("Journal inconsistency. No automatic dispatch; preserve evidence.")
                    if (plan.legacy) {
                        sender.sendMessage(if (plan.legacyReference == null) "Legacy draw without a known dispatch history."
                            else "Legacy draw reconciled by ${plan.legacyReviewedBy}; reference ${plan.legacyReference}.")
                    }
                    sender.sendMessage("Recorded winners: ${plan.storedWinnerIds.joinToString().ifEmpty { "(none)" }}")
                    plan.attempts.forEach {
                        sender.sendMessage("${it.winner}: ${it.state} at ${it.changedAt}" +
                            (it.note?.let { note -> " ($note)" } ?: "") +
                            (it.reviewedBy?.let { actor -> " by $actor" } ?: ""))
                    }
                }
                "resume" -> {
                    if (args.size != 3) return usage(sender)
                    val plan = journal.inspect(id)
                    if (plan == null || plan.giveaway.state != net.badgersmc.giveaway.domain.GiveawayState.DRAWING ||
                        plan.legacy || !plan.consistent) {
                        sender.sendMessage("There is no trusted interrupted draw to resume.")
                        return true
                    }
                    draws.resume(id)
                    sender.sendMessage("Recovery check requested. Only known unattempted prizes can be dispatched.")
                }
                "reconcile" -> {
                    if (args.size != 5 || !REFERENCE.matches(args[4])) return usage(sender)
                    val target = args[3]
                    val player = if (target.equals("legacy", ignoreCase = true)) null else parseUuid(target) ?: return usage(sender)
                    val actor = if (sender is Player) sender.uniqueId.toString() else "CONSOLE"
                    if (journal.reconcile(id, player, actor, args[4], clock.now())) {
                        logger.info("Giveaway ${id.value}: $actor recorded external reconciliation for $target, reference ${args[4]}; no prize dispatched")
                        sender.sendMessage("Reconciliation recorded. This did not send or verify a prize.")
                        // Do not indirectly dispatch anything during operator reconciliation.
                        // resume is separate; finish only attempts to close a fully resolved draw.
                        journal.finish(id)
                    } else {
                        sender.sendMessage("Nothing reconciled. Only an unresolved legacy draw or ambiguous prize can be acknowledged.")
                    }
                }
                else -> return usage(sender)
            }
        } catch (e: Exception) {
            logger.warn("Giveaway ${id.value}: recovery command failed (${e.javaClass.simpleName}); inspect status")
            sender.sendMessage("Recovery operation did not finish. Check status before taking another action.")
        }
        return true
    }

    private fun parseUuid(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()
        ?.takeIf { it.toString().equals(value, ignoreCase = true) }

    private fun usage(sender: CommandSender): Boolean {
        sender.sendMessage("/giveaway recovery <status|resume> <giveaway-uuid>")
        sender.sendMessage("/giveaway recovery reconcile <giveaway-uuid> <winner-uuid|legacy> <audit-reference>")
        return true
    }

    companion object {
        const val PERMISSION = "enthusiagiveaway.recovery"
        private val REFERENCE = Regex("[A-Za-z0-9._:/-]{3,120}")
    }
}
