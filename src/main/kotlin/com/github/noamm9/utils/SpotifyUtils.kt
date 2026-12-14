package com.github.noamm9.utils

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference

/** The song the Spotify app plays, from its window's title (on Windows): "Artist - Song" while it plays. */
object SpotifyUtils {
    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", true)

    /** Titles while nothing plays, or an ad does. */
    private val idleTitles = setOf("spotify", "spotify premium", "spotify free", "advertisement")

    /** Titles of the windows that keyboards and graphics add to every app. */
    private val helperTitles = setOf("default ime", "msctfime ui")

    val nowPlaying: String?
        get() {
            if (! isWindows) return null
            val title = runCatching { spotifyWindowTitle() }.getOrNull()?.trim().orEmpty()
            return title.takeIf { it.isNotEmpty() && it.lowercase() !in idleTitles }
        }

    private fun spotifyWindowTitle(): String? {
        var found: String? = null

        User32.INSTANCE.EnumWindows(object: WinUser.WNDENUMPROC {
            override fun callback(window: WinDef.HWND, data: Pointer?): Boolean {
                if (! User32.INSTANCE.IsWindowVisible(window)) return true

                val buffer = CharArray(512)
                User32.INSTANCE.GetWindowText(window, buffer, buffer.size)
                val title = Native.toString(buffer).trim()
                if (title.isEmpty() || title.lowercase() in helperTitles || title.startsWith("GDI+ Window", true)) return true

                val pid = IntByReference()
                User32.INSTANCE.GetWindowThreadProcessId(window, pid)
                val program = ProcessHandle.of(pid.value.toLong()).flatMap { it.info().command() }.orElse("")
                if (! program.endsWith("Spotify.exe", true)) return true

                found = title
                return false
            }
        }, null)

        return found
    }
}
