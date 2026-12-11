package net.badgersmc.giveaway.domain.ports

/** Enqueue a draw step on the platform's dedicated command/interaction thread. */
fun interface DrawTask {
    fun enqueue(step: () -> Unit)
}
