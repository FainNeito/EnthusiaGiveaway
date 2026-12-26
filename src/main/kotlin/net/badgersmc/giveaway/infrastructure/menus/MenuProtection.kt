package net.badgersmc.giveaway.infrastructure.menus

import com.github.stefvanschie.inventoryframework.gui.type.util.Gui

/**
 * Stops players putting items into a button-only menu. Anything left in the menu's
 * inventory is discarded when it closes.
 *
 * InventoryFramework treats a one-slot drag as a click, but a drag across several
 * slots and a shift-click from the player's inventory need their own handlers.
 */
internal fun Gui.blockItemInsertion() {
    setOnTopClick { it.isCancelled = true }
    setOnTopDrag { it.isCancelled = true }
    setOnBottomClick { if (it.isShiftClick) it.isCancelled = true }
}
