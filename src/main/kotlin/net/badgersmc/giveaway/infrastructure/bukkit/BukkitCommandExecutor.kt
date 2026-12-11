package net.badgersmc.giveaway.infrastructure.bukkit

import net.badgersmc.giveaway.domain.ports.CommandExecutor
import net.badgersmc.giveaway.domain.ports.DrawTask
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin

class BukkitCommandExecutor : CommandExecutor {
    override fun dispatch(commandLine: String): Boolean {
        check(Bukkit.isPrimaryThread()) { "Prize command must run on the server thread" }
        return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), commandLine)
    }
}

class BukkitDrawTask(private val plugin: JavaPlugin) : DrawTask {
    override fun enqueue(step: () -> Unit) {
        plugin.server.scheduler.runTask(plugin, Runnable { step() })
    }
}
