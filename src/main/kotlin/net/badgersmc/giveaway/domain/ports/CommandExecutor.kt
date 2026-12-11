package net.badgersmc.giveaway.domain.ports

fun interface CommandExecutor {
    /** True means the console accepted the command, never that the platform delivered a prize. */
    fun dispatch(commandLine: String): Boolean
}
