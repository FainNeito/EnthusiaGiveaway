package net.badgersmc.giveaway.domain.ports

import net.badgersmc.giveaway.domain.Entry
import net.badgersmc.giveaway.domain.GiveawayId
import java.util.UUID

enum class EntryReservation { ACCEPTED, DUPLICATE, CLOSED }

interface EntryRepository {
    fun insertWhileOpen(entry: Entry): EntryReservation
    fun hasEntered(giveawayId: GiveawayId, playerUuid: UUID): Boolean
    fun insert(entry: Entry)
    fun playerUuidsFor(giveawayId: GiveawayId): List<UUID>
}
