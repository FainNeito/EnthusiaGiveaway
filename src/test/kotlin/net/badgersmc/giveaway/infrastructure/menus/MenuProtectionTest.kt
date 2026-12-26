package net.badgersmc.giveaway.infrastructure.menus

import com.github.stefvanschie.inventoryframework.gui.type.util.Gui
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import java.util.function.Consumer
import kotlin.test.Test

class MenuProtectionTest {
    private val topDrag = slot<Consumer<InventoryDragEvent>>()
    private val bottomClick = slot<Consumer<InventoryClickEvent>>()
    private val gui = mockk<Gui>(relaxed = true).also { gui ->
        every { gui.setOnTopDrag(capture(topDrag)) } returns Unit
        every { gui.setOnBottomClick(capture(bottomClick)) } returns Unit
        gui.blockItemInsertion()
    }

    @Test
    fun `cancels a drag into the menu`() {
        val event = mockk<InventoryDragEvent>(relaxed = true)

        topDrag.captured.accept(event)

        verify { event.isCancelled = true }
    }

    @Test
    fun `cancels a shift-click from the player inventory`() {
        val event = mockk<InventoryClickEvent>(relaxed = true)
        every { event.isShiftClick } returns true

        bottomClick.captured.accept(event)

        verify { event.isCancelled = true }
    }

    @Test
    fun `leaves ordinary player inventory clicks alone`() {
        val event = mockk<InventoryClickEvent>(relaxed = true)
        every { event.isShiftClick } returns false

        bottomClick.captured.accept(event)

        verify(exactly = 0) { event.isCancelled = any() }
    }
}
