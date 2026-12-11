package net.badgersmc.giveaway.infrastructure.bukkit

import net.badgersmc.giveaway.application.StartFromTemplateResult
import net.badgersmc.giveaway.application.StartGiveawayFromTemplate
import net.badgersmc.giveaway.infrastructure.menus.AdminGiveawayMenu
import net.badgersmc.giveaway.infrastructure.menus.PlayerGiveawayMenu
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.TabExecutor
import org.bukkit.entity.Player

class GiveawayCommand internal constructor(
    private val playerMenu: PlayerGiveawayMenu,
    private val adminMenu: AdminGiveawayMenu,
    private val startFromTemplate: StartGiveawayFromTemplate,
    private val recovery: GiveawayRecoveryCommand,
) : TabExecutor {

    override fun onCommand(
        sender: CommandSender,
        command: Command,
        label: String,
        args: Array<out String>,
    ): Boolean {
        val sub = args.firstOrNull()?.lowercase()

        if (sub == "recovery") return recovery.execute(sender, args)

        // Console template command (console always allowed, players need admin perm)
        if (sub == "template") {
            val templateName = args.getOrNull(1)?.lowercase()
            if (templateName == null) {
                sender.sendMessage("§cUsage: /giveaway template <name>")
                return true
            }
            if (sender is Player && !sender.hasPermission("enthusiagiveaway.admin")) {
                sender.sendMessage("§cYou don't have permission.")
                return true
            }
            val adminUuid = if (sender is Player) sender.uniqueId else java.util.UUID(0, 0)
            when (val result = startFromTemplate.invoke(templateName, adminUuid)) {
                is StartFromTemplateResult.Created ->
                    sender.sendMessage("§aStarted template giveaway: ${result.giveaway.title}")
                StartFromTemplateResult.NotFound ->
                    sender.sendMessage("§cTemplate not found: $templateName")
                is StartFromTemplateResult.Invalid ->
                    sender.sendMessage("§cInvalid template: $templateName — ${result.reason}")
            }
            return true
        }

        // Player-only paths below
        if (sender !is Player) {
            sender.sendMessage("§cOnly players can run this command.")
            return true
        }

        when (sub) {
            null -> {
                if (!sender.hasPermission("enthusiagiveaway.use")) {
                    sender.sendMessage("§cYou don't have permission.")
                    return true
                }
                playerMenu.open(sender)
            }
            "admin" -> {
                if (!sender.hasPermission("enthusiagiveaway.admin")) {
                    sender.sendMessage("§cYou don't have permission.")
                    return true
                }
                adminMenu.open(sender)
            }
            else -> sender.sendMessage("§cUsage: /giveaway [admin|template <name>]")
        }
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>,
    ): List<String> = when {
        args.size == 1 -> buildList {
            if (sender.hasPermission("enthusiagiveaway.admin")) addAll(listOf("admin", "template"))
            if (recovery.allowed(sender)) add("recovery")
        }.filter { it.startsWith(args[0], ignoreCase = true) }
        args.size == 2 && args[0].equals("recovery", ignoreCase = true) && recovery.allowed(sender) ->
            listOf("status", "resume", "reconcile").filter { it.startsWith(args[1], ignoreCase = true) }
        args.size == 2 && args[0].equals("template", ignoreCase = true) ->
            startFromTemplate.templates.map { it.name }.filter { it.startsWith(args[1], ignoreCase = true) }
        else -> emptyList()
    }

    /** Exposed for template tab-completion. */
    val templates get() = startFromTemplate.templates
}
