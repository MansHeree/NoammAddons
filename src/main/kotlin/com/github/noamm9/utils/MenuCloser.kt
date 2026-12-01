package com.github.noamm9.utils

import com.github.noamm9.NoammAddons.mc
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.world.inventory.AbstractContainerMenu

/**
 * Automatic closes go out a tick late: never in the tick a menu opened or was clicked in, as no hand closes one that
 * fast. Each is dropped if by then that menu isn't the open one any more (the server closed it, or another opened).
 */
object MenuCloser {
    /** Closes [menu] the next tick, if it's still the open one. */
    fun closeLater(menu: AbstractContainerMenu? = mc.player?.containerMenu) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (menu == null || menu === player.inventoryMenu) return
        ThreadUtils.scheduledTask(0) {
            if (mc.player === player && mc.level === level && player.containerMenu === menu) player.closeContainer()
        }
    }

    /**
     * The container [containerId] the server opened and the client never showed (its open was cancelled): closed the
     * next tick, unless a container has opened on the client since.
     */
    fun closeUnshownLater(containerId: Int) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        ThreadUtils.scheduledTask(0) {
            if (mc.player === player && mc.level === level && player.containerMenu === player.inventoryMenu) {
                mc.connection?.send(ServerboundContainerClosePacket(containerId))
            }
        }
    }
}
