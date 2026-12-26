package com.github.noamm9.features.impl.general.chat

import com.github.noamm9.event.impl.PrintMessageEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.interfaces.IChatComponent
import com.github.noamm9.utils.ChatUtils.unformattedText

object HideMuteMessage: Feature("Hides Hypixel's \"You are currently muted\" message, its dashed lines too. Other messages keep their dashed lines.") {
    private val notice = MuteNotice()

    override fun init() {
        register<PrintMessageEvent> {
            val tick = mc.gui.hud.guiTicks
            if (! notice.hide(event.unformattedText, tick)) return@register
            event.cancel()
            if (notice.justStarted) removeShownStart(tick)
        }
    }

    // The blank line and dashes above the "muted" line are already in chat when it comes, so take them back out.
    private fun removeShownStart(tick: Int) {
        val chat = mc.gui.hud.chat as? IChatComponent ?: return
        val newest = chat.allChatMessages.take(2).map { it.content().unformattedText to it.addedTime() }
        chat.removeNewestMessages(MuteNotice.shownStart(newest, tick))
    }
}

/**
 * Spots Hypixel's mute notice line by line. It comes as: a blank line, dashes, "You are currently muted for ...",
 * the expiry, a space, the link, "Mute ID: #...", dashes and a space, all at once.
 * Only that box matches, so the same dashes around party, friend and guild messages stay.
 */
internal class MuteNotice(private val window: Int = WINDOW, private val maxLines: Int = 10) {
    private enum class State { IDLE, IN_BOX, AFTER_BOX }

    private var state = State.IDLE
    private var startTick = 0
    private var lines = 0

    /** True when the line just given to [hide] was the "muted" line, whose blank line and dashes are already in chat. */
    var justStarted = false
        private set

    /** Whether this chat line (unformatted) is part of the notice. [tick] is the chat's tick count. */
    fun hide(text: String, tick: Int): Boolean {
        justStarted = false
        if ('\n' in text) return text.lines().any { START.matches(it.trim()) }
        if (state != State.IDLE && tick - startTick !in 0 .. window) state = State.IDLE
        val line = text.trim()

        return when (state) {
            State.IDLE -> START.matches(line).also {
                if (! it) return@also
                state = State.IN_BOX
                startTick = tick
                lines = 1
                justStarted = true
            }

            State.IN_BOX -> {
                if (++ lines > maxLines) {
                    state = State.IDLE
                    return hide(text, tick)
                }
                if (SEPARATOR.matches(line)) state = State.AFTER_BOX
                true
            }

            State.AFTER_BOX -> {
                state = State.IDLE
                line.isEmpty() || hide(text, tick)
            }
        }
    }

    companion object {
        /** In ticks. The whole notice comes at once, so anything later is something else. */
        const val WINDOW = 20

        private val START = Regex("You are currently muted for .+")
        private val SEPARATOR = Regex("-{20,}")

        /** How many of the newest chat messages (text to the tick it came, newest first) are the notice's opening dashes and the blank line above them. */
        fun shownStart(newest: List<Pair<String, Int>>, tick: Int, window: Int = WINDOW): Int {
            val recent = newest.take(2).takeWhile { tick - it.second in 0 .. window }
            if (recent.isEmpty() || ! SEPARATOR.matches(recent[0].first.trim())) return 0
            return if (recent.size == 2 && recent[1].first.isBlank()) 2 else 1
        }
    }
}
