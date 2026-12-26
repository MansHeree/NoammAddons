package com.github.noamm9.features.impl.general.chat

import com.github.noamm9.event.impl.ChatMessageEvent
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.features.Feature
import com.github.noamm9.interfaces.IChatComponent
import com.github.noamm9.utils.ChatUtils.unformattedText

object HideMuteMessage: Feature("Hides Hypixel's \"You are currently muted\" message, its dashed lines too. Other messages keep their dashed lines.") {
    private val notice = MuteNotice()

    override fun init() {
        // Last and even when cancelled: WebSocket's Muted Party Chat takes the "muted" line first to relay your message
        register<ChatMessageEvent>(EventPriority.LOWEST, receiveCancelled = true) {
            if (! mc.isSameThread) return@register
            val tick = mc.gui.hud.guiTicks
            if (! notice.hide(event.unformattedText, tick)) return@register
            event.isCanceled = true
            if (notice.justStarted) removeShownStart(tick)
        }
    }

    // The blank line and dashes above the notice are already in chat when it's recognised, so take them back out.
    private fun removeShownStart(tick: Int) {
        val chat = mc.gui.hud.chat as? IChatComponent ?: return
        val newest = chat.allChatMessages.take(4)
        val picks = MuteNotice.shownStart(newest.map { it.content().unformattedText to it.addedTime() }, tick)
        if (picks.isNotEmpty()) chat.removeChatMessages(picks.map(newest::get))
    }
}

/**
 * Spots Hypixel's mute notice line by line. It comes as: a blank line, dashes, "You are currently muted for ...",
 * the expiry, a space, the link, "Mute ID: #...", dashes and a space, all at once.
 * Any of its own lines starts it (the "muted" one may have been taken by another feature), and only its lines are
 * hidden, so other messages, and the dashes around party, friend and guild messages, stay.
 */
internal class MuteNotice(private val window: Int = WINDOW, private val maxLines: Int = 10) {
    private enum class State { IDLE, IN_BOX, AFTER_BOX }

    private var state = State.IDLE
    private var startTick = 0
    private var lines = 0

    /** True when the line just given to [hide] started a notice, whose blank line and dashes are already in chat. */
    var justStarted = false
        private set

    /** Whether this chat line (unformatted) is part of the notice. [tick] is the chat's tick count. */
    fun hide(text: String, tick: Int): Boolean {
        justStarted = false
        if ('\n' in text) return text.lines().any { isNoticeLine(it.trim()) }
        if (state != State.IDLE && tick - startTick !in 0 .. window) state = State.IDLE
        val line = text.trim()

        return when (state) {
            State.IDLE -> isNoticeLine(line).also {
                if (! it) return@also
                state = State.IN_BOX
                startTick = tick
                lines = 1
                justStarted = true
            }

            State.IN_BOX -> {
                val own = line.isEmpty() || SEPARATOR.matches(line) || isNoticeLine(line)
                if (! own || ++ lines > maxLines) {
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

        private val SEPARATOR = Regex("-{20,}")
        private val NOTICE = listOf(
            Regex("You are currently muted for .+"),
            Regex("Your mute will expire in .+"),
            Regex("""Find out more here: \S*hypixel\.net/mutes\S*"""),
            Regex("""Mute ID: #\w+"""),
        )

        private fun isNoticeLine(line: String) = NOTICE.any { it.matches(line) }

        /**
         * Which of the newest chat messages (text to the tick it came, newest first) are the notice's opening dashes and
         * the blank line above them. Up to two other lines may be newer, such as WebSocket's relayed message; those stay.
         */
        fun shownStart(newest: List<Pair<String, Int>>, tick: Int, window: Int = WINDOW): List<Int> {
            val recent = newest.take(4).takeWhile { tick - it.second in 0 .. window }
            val dashes = recent.take(3).indexOfFirst { SEPARATOR.matches(it.first.trim()) }
            if (dashes < 0) return emptyList()
            return if (recent.getOrNull(dashes + 1)?.first?.isBlank() == true) listOf(dashes, dashes + 1) else listOf(dashes)
        }
    }
}
