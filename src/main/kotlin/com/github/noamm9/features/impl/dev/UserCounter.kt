package com.github.noamm9.features.impl.dev

import com.github.noamm9.NoammAddons
import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.network.UserCounterLink
import net.fabricmc.loader.api.FabricLoader
import kotlin.concurrent.thread

object UserCounter: Feature(
    "Counts you among this build's online and total users (/na users). While you play, your username and a random ID are sent to the build's owner, who alone can see names. Off, nothing is sent and you aren't counted.",
    toggled = true
) {
    private val folder = FabricLoader.getInstance().configDir.resolve(NoammAddons.MOD_NAME).toFile()

    /** There once the notice below has been shown: nothing is sent before that. */
    private val told = folder.resolve("user_counter_told.txt")

    private val link = UserCounterLink(
        "noamm", folder.resolve("user_counter_id.txt"), player = { mc.user.name }
    ) { enabled && told.isFile }

    override fun init() {
        // (the link waits a little for the game to start, and looks at the switch itself)
        if (! FabricLoader.getInstance().isDevelopmentEnvironment) link.start()
        register<WorldChangeEvent> { if (! told.isFile) ThreadUtils.scheduledTask(TELL_AFTER) { tell() } }
        ThreadUtils.addShutdownHook(link::stop)
    }

    private fun tell() {
        if (! enabled || told.isFile || mc.player == null) return
        ChatUtils.modMessage("§eThis build counts its users. While you play, your username is sent to its owner, who alone can see it. To turn that off: §f/na§e, then Dev, then User Counter.")
        runCatching {
            told.parentFile.mkdirs()
            told.writeText("The User Counter notice has been shown.\n")
        }.onFailure { logger.warn("Couldn't save that the User Counter notice was shown.", it) }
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

    /** Ticks after joining a world: past the server's own join messages. */
    private const val TELL_AFTER = 100
}
