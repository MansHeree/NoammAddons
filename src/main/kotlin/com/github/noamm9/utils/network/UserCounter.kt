package com.github.noamm9.utils.network

import com.github.noamm9.NoammAddons
import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ThreadUtils
import net.fabricmc.loader.api.FabricLoader
import kotlin.concurrent.thread

/** Counts everyone who plays with this build, online and in total (/na users). It's always on; the README says what it sends. */
object UserCounter: ISelfInit {
    private val link = UserCounterLink(
        "noamm",
        FabricLoader.getInstance().configDir.resolve(NoammAddons.MOD_NAME).resolve("user_counter_id.txt").toFile(),
        player = { mc.user.name }
    )

    override fun init() {
        if (! FabricLoader.getInstance().isDevelopmentEnvironment) link.start()
        ThreadUtils.addShutdownHook(link::stop)
    }

    /** Says in chat who's online and how many have ever used this build. */
    fun show() = thread(isDaemon = true, name = "noamm users") {
        val message = runCatching {
            link.counts()?.let { "§a${it.online}§7 online now, §b${it.total}§7 users in total." } ?: "§eThe user counter isn't set up yet."
        }.getOrElse {
            logger.warn("Couldn't reach the user counter.", it)
            "§cCouldn't reach the user counter."
        }
        ThreadUtils.scheduledTask { ChatUtils.modMessage(message) }
    }
}
