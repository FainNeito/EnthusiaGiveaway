package net.badgersmc.giveaway.infrastructure.bukkit

import net.badgersmc.giveaway.domain.ports.PlayerNameLookup
import org.bukkit.Bukkit
import java.util.UUID

/** Avoid guessing a missing or reused name when a configured prize targets the name. */
class BukkitNameLookup : PlayerNameLookup {
    override fun nameOf(uuid: UUID): String? {
        Bukkit.getPlayer(uuid)?.let { return it.name }
        val name = Bukkit.getOfflinePlayer(uuid).name ?: return null
        // The cache-only reverse check cannot turn an obsolete historical name into a different recipient.
        // If the cache lacks corroboration, hold for review rather than networking or guessing on the tick.
        return name.takeIf { Bukkit.getOfflinePlayerIfCached(it)?.uniqueId == uuid }
    }
}
