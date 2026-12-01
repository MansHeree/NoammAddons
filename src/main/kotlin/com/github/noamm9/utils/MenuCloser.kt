package com.github.noamm9.utils

import com.github.noamm9.NoammAddons.mc
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.world.inventory.AbstractContainerMenu

/**
 * Automatic closes go out a tick late: at the first client tick at least a whole tick after the click or open (the next
 * tick alone can start a moment after a click, landing in the same server tick), as no hand closes a menu that fast.
 * Each is dropped if by then that menu isn't the open one any more (the server closed it, or another opened).
 */
object MenuCloser {
    /** A tick of real time (a little under 50 ms, as client ticks drift). */
    private const val TICK_NANOS = 45_000_000L

    /** Runs [block] at the first client tick at least a whole tick of real time from now. */
    fun aTickLater(block: () -> Unit) {
        val due = System.nanoTime() + TICK_NANOS
        fun check() {
            if (System.nanoTime() - due >= 0) block() else ThreadUtils.scheduledTask(0) { check() }
        }
        ThreadUtils.scheduledTask(0) { check() }
    }

    /** Closes [menu] a tick later, if it's still the open one. */
    fun closeLater(menu: AbstractContainerMenu? = mc.player?.containerMenu) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (menu == null || menu === player.inventoryMenu) return
        aTickLater {
            if (mc.player === player && mc.level === level && player.containerMenu === menu) player.closeContainer()
        }
    }

    /**
     * The container [containerId] the server opened and the client never showed (its open was cancelled): closed a
     * tick later, unless a container has opened on the client since.
     */
    fun closeUnshownLater(containerId: Int) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        aTickLater {
            if (mc.player === player && mc.level === level && player.containerMenu === player.inventoryMenu) {
                mc.connection?.send(ServerboundContainerClosePacket(containerId))
            }
        }
    }
}
