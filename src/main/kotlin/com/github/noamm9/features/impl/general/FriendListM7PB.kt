package com.github.noamm9.features.impl.general

import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.NoammAddons.scope
import com.github.noamm9.event.impl.ChatMessageEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.interfaces.IChatComponent
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.NumbersUtils.romanToDecimal
import com.github.noamm9.utils.network.ApiAuth
import com.github.noamm9.utils.network.NoammAPI
import com.github.noamm9.utils.network.ProfileUtils
import com.github.noamm9.utils.network.cache.MojangCache
import com.github.noamm9.utils.network.cache.ProfileCache
import com.github.noamm9.utils.network.data.DungeonStats
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import java.util.*
import java.util.concurrent.ConcurrentHashMap

object FriendListM7PB: Feature(
    name = "Friend List PB",
    // (saved under its old name, from when it only showed M7)
    jsonName = "Friend List M7 PB",
    description = "Shows each friend's PB for the floor of your choice in the friends list."
) {
    internal val FLOORS = (1 .. 7).map { "F$it" } + (1 .. 7).map { "M$it" }

    private val floor by DropdownSetting("Floor", FLOORS.indexOf("M7"), FLOORS).withDescription("The floor whose PB is shown.")
    private val sPlus by ToggleSetting("S+", true).withDescription("On, S+ PBs are shown. Off, S PBs, which show as N/A while Noamm's API doesn't send S times.")
    private val shortenDungeonLocations by ToggleSetting("Shorten Dungeon Locations", true)
        .withDescription("Shortens Master Mode friend locations to In MM1-7.")

    private val delimiter = Regex("^-{10,}$")
    private val friendListHeader = Regex("(?:^|\\s)Friends \\(Page \\d+ of \\d+\\)", RegexOption.IGNORE_CASE)
    private val friendLine = Regex(
        "^(?:\\[[^]]+]\\s+)?(?<name>[A-Za-z0-9_]{1,16})(?:\\s+\\((?<other>[A-Za-z0-9_]{1,16})\\))?\\s+is\\b",
        RegexOption.IGNORE_CASE
    )
    private val masterModeLocation = Regex(
        " is in SkyBlock - Master Mode The Catacombs - \\[MM] Floor (?<floor>[IVXLCDM]+)",
        RegexOption.IGNORE_CASE
    )
    private val personalBestCache = ConcurrentHashMap<String, Lookup>()
    private val lookupJobs = ConcurrentHashMap<String, Job>()
    private val pages = ConcurrentHashMap<Int, PageState>()

    private var requestId = 0

    override fun init() {
        register<ChatMessageEvent> {
            if (! isFriendList(event.component.unformattedText)) return@register

            event.isCanceled = true
            enrichFriendList(splitStyledLines(event.component))
        }
    }

    private fun enrichFriendList(lines: List<Component>) {
        val thisRequest = ++ requestId
        val friends = lines.mapNotNull { extractFriend(it.unformattedText) }
            .distinctBy { it.displayName.lowercase() }

        val personalBests = ConcurrentHashMap<String, Lookup>()
        friends.forEach {
            val key = it.displayName.lowercase()
            personalBests[key] = personalBestCache[key] ?: Lookup.Retrying
        }
        val page = PageState(lines, personalBests)
        pages[thisRequest] = page
        showPage(page, false)

        friends.forEach(::startLookup)
    }

    private fun startLookup(friend: FriendEntry) {
        val key = friend.displayName.lowercase()
        if (personalBestCache.containsKey(key)) return

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val personalBest = lookup(friend)
                personalBestCache[key] = personalBest
                pages.values.forEach { page ->
                    if (page.personalBests.containsKey(key)) {
                        page.personalBests[key] = personalBest
                        showPage(page, true)
                    }
                }
            }
            finally {
                lookupJobs.remove(key, coroutineContext.job)
            }
        }

        if (lookupJobs.putIfAbsent(key, job) == null) job.start() else job.cancel()
    }

    private fun enrichLines(lines: List<Component>, personalBests: Map<String, Lookup>): List<Component> {
        val shownFloor = FLOORS[floor.value.coerceIn(FLOORS.indices)]
        return lines.map { line ->
            val friend = extractFriend(line.unformattedText) ?: return@map line
            val personalBest = when (val found = personalBests[friend.displayName.lowercase()] ?: Lookup.Unavailable) {
                is Lookup.Found -> personalBest(found.times, shownFloor, sPlus.value).also {
                    if (it == PersonalBest.Unavailable && ! warnedNoSTimes) {
                        warnedNoSTimes = true
                        logger.warn("[Friend List PB] The PB data has S+ times but no S times, so S PBs show as N/A")
                    }
                }
                Lookup.NoData -> PersonalBest.None
                Lookup.Unavailable -> PersonalBest.Unavailable
                Lookup.Retrying -> PersonalBest.Retrying
            }
            formatFriendLine(line, friend.displayName, personalBest, shownFloor, sPlus.value, shortenDungeonLocations.value)
        }
    }

    /** The PB for [floor] (like F6 or M7) in [times]. */
    internal fun personalBest(times: PbTimes, floor: String, sPlus: Boolean): PersonalBest {
        val tier = if (floor.startsWith("M")) times.master else times.floors
        val number = floor.drop(1)
        (if (sPlus) tier.sPlus else tier.s)[number]?.let { return PersonalBest.Time(it) }
        // Noamm's API sends only S+ times for now: with no S times at all, a missing S PB says nothing.
        if (! sPlus && times.floors.s.isEmpty() && times.master.s.isEmpty()) return PersonalBest.Unavailable
        // An S+ run is an S run too: an S+ time without an S time means the data has no S times.
        if (! sPlus && tier.sPlus[number] != null) return PersonalBest.Unavailable
        return PersonalBest.None
    }

    internal fun splitStyledLines(component: Component): List<Component> {
        val lines = mutableListOf(Component.empty())

        component.visit({ style, text ->
            var start = 0
            for (index in text.indices) {
                if (text[index] != '\n') continue
                if (index > start) lines.last().append(styledText(text.substring(start, index), style))
                lines.add(Component.empty())
                start = index + 1
            }
            if (start < text.length) lines.last().append(styledText(text.substring(start), style))
            Optional.empty<String>()
        }, Style.EMPTY)

        while (lines.lastOrNull()?.unformattedText?.isBlank() == true) lines.removeLast()
        return lines
    }

    private suspend fun lookup(friend: FriendEntry): Lookup {
        lookup@ while (true) {
            if (ApiAuth.token == null) {
                delay(RETRY_DELAY_MS)
                continue
            }

            var retryNameLookup = false
            for (name in friend.lookupNames) {
                val result = fetchProfile(name)
                val profile = result.getOrNull()
                if (profile != null) {
                    val times = profile.dungeons.let { PbTimes(TierTimes.of(it.catacombs), TierTimes.of(it.masterCatacombs)) }
                    if (! loggedDataShape) {
                        loggedDataShape = true
                        logger.info("[Friend List PB] PB data has S times: ${times.floors.s.isNotEmpty() || times.master.s.isNotEmpty()}, S+ times: ${times.floors.sPlus.isNotEmpty() || times.master.sPlus.isNotEmpty()}")
                    }
                    return Lookup.Found(times)
                }

                val error = result.exceptionOrNull()
                if (isNoProfileDataFailure(error)) return Lookup.NoData
                if (shouldRetryLookupFailure(error, MojangCache.getOrNull(name) != null)) {
                    delay(RETRY_DELAY_MS)
                    continue@lookup
                }
                if (isNameLookupFailure(error?.message)) retryNameLookup = true
            }

            if (! retryNameLookup) return Lookup.Unavailable
            delay(RETRY_DELAY_MS)
        }
    }

    private suspend fun fetchProfile(name: String): Result<DungeonStats> {
        MojangCache.clearFailed(name)
        ProfileCache.clearFailed(name)
        return ProfileUtils.getProfile(name)
    }

    private fun formatFriendLine(
        original: Component,
        name: String,
        personalBest: PersonalBest,
        floor: String,
        sPlus: Boolean,
        shortenLocations: Boolean
    ): Component {
        val visibleText = original.unformattedText
        val nameStart = findName(visibleText, name)
        if (nameStart == - 1) return original.copy().append(personalBestComponent(personalBest, floor, sPlus))

        val nameEnd = nameStart + name.length
        val locationMatch = masterModeLocation.find(visibleText).takeIf { shortenLocations }
        val result = Component.empty()

        appendStyledRange(original, 0, nameStart, result)
        appendStyledRange(original, nameStart, nameEnd, result)
        result.append(personalBestComponent(personalBest, floor, sPlus))

        if (locationMatch == null) {
            appendStyledRange(original, nameEnd, visibleText.length, result)
            return result
        }

        val floor = locationMatch.groups["floor"]?.value?.romanToDecimal()?.takeIf { it > 0 }
        if (floor == null) {
            appendStyledRange(original, nameEnd, visibleText.length, result)
            return result
        }

        appendStyledRange(original, nameEnd, locationMatch.range.first, result)
        result.append(Component.literal(" is in SkyBlock - ").withStyle(ChatFormatting.YELLOW))
        result.append(Component.literal("In MM$floor").withStyle(ChatFormatting.RED))
        appendStyledRange(original, locationMatch.range.last + 1, visibleText.length, result)
        return result
    }

    private fun personalBestComponent(personalBest: PersonalBest, floor: String, sPlus: Boolean): MutableComponent {
        val rank = if (sPlus) "S+" else "S"
        val value = when (personalBest) {
            is PersonalBest.Time -> Component.literal(formatPB(personalBest.milliseconds)).withStyle(ChatFormatting.AQUA)
            PersonalBest.None -> Component.literal("No $rank").withStyle(ChatFormatting.GRAY)
            PersonalBest.Unavailable -> Component.literal("N/A").withStyle(ChatFormatting.GRAY)
            PersonalBest.Retrying -> Component.literal("...").withStyle(ChatFormatting.GRAY)
        }

        return Component.literal(" [").withStyle(ChatFormatting.DARK_GRAY)
            .append(Component.literal(floor).withStyle(if (floor.startsWith("M")) ChatFormatting.RED else ChatFormatting.GREEN))
            .append(Component.literal(" $rank").withStyle(ChatFormatting.GOLD))
            .append(Component.literal(": ").withStyle(ChatFormatting.DARK_GRAY))
            .append(value)
            .append(Component.literal("]").withStyle(ChatFormatting.DARK_GRAY))
    }

    private fun styledText(text: String, style: Style) = Component.literal(text).setStyle(style)

    private fun showPage(page: PageState, replace: Boolean) {
        val lines = enrichLines(page.lines, page.personalBests)
        if (lines.isEmpty()) return
        val output = joinLines(lines)

        mc.execute {
            if (replace) {
                val current = page.displayedMessage ?: return@execute
                val modified = ClientReceiveMessageEvents.MODIFY_GAME.invoker().modifyReceivedGameMessage(output, false)
                if ((mc.gui.hud.chat as IChatComponent).replaceMessage(current, modified)) page.displayedMessage = modified
                return@execute
            }

            if (! ClientReceiveMessageEvents.ALLOW_GAME.invoker().allowReceiveGameMessage(output, false)) {
                ClientReceiveMessageEvents.GAME_CANCELED.invoker().onReceiveGameMessageCanceled(output, false)
                return@execute
            }

            val modified = ClientReceiveMessageEvents.MODIFY_GAME.invoker().modifyReceivedGameMessage(output, false)
            ChatUtils.chat(modified)
            page.displayedMessage = modified
            ClientReceiveMessageEvents.GAME.invoker().onReceiveGameMessage(modified, false)
        }
    }

    internal fun joinLines(lines: List<Component>): MutableComponent {
        val output = Component.empty()
        lines.forEachIndexed { index, line ->
            val root = line.copy()
            val siblings = root.siblings.toList()
            root.siblings.clear()
            if (root.string.isNotEmpty()) output.append(root)
            siblings.forEach(output::append)
            if (index != lines.lastIndex) output.append("\n")
        }
        return output
    }

    internal fun extractFriend(text: String): FriendEntry? {
        val match = friendLine.find(text.trim()) ?: return null
        val displayName = match.groups["name"]?.value ?: return null
        val alternateName = match.groups["other"]?.value
        return FriendEntry(displayName, listOfNotNull(displayName, alternateName).distinct())
    }

    internal fun formatPB(milliseconds: Long): String {
        val totalSeconds = milliseconds / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = (totalSeconds % 60).toString().padStart(2, '0')
        return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$seconds" else "$minutes:$seconds"
    }

    internal fun compactLocationText(text: String): String {
        return masterModeLocation.replace(text) { match ->
            val floor = match.groups["floor"]?.value?.romanToDecimal()?.takeIf { it > 0 } ?: return@replace match.value
            " is in SkyBlock - In MM$floor"
        }
    }

    internal fun isAuthorizationFailure(message: String?): Boolean {
        return message?.contains("401") == true || message?.contains("Missing authorization token", ignoreCase = true) == true
    }

    internal fun isRetryableLookupFailure(error: Throwable?): Boolean {
        if (error == null) return false
        val message = error.message.orEmpty()
        if (isAuthorizationFailure(message) || error is NoammAPI.NoammAPIException) return true

        val status = httpFailure.find(message)?.groups?.get("status")?.value?.toIntOrNull()
        if (status != null) return status == 408 || status == 425 || status == 429 || status >= 500
        if (isNameLookupFailure(message) || message.contains("not found", ignoreCase = true)) return false
        return true
    }

    internal fun isNameLookupFailure(message: String?): Boolean {
        return message?.matches(nameLookupFailure) == true
    }

    internal fun isNoProfileDataFailure(message: String?): Boolean {
        return httpFailure.find(message.orEmpty())?.groups?.get("status")?.value == "404"
    }

    internal fun isNoProfileDataFailure(error: Throwable?): Boolean {
        return error is SerializationException || isNoProfileDataFailure(error?.message)
    }

    internal fun shouldRetryLookupFailure(error: Throwable?, uuidResolved: Boolean): Boolean {
        return ! isNoProfileDataFailure(error) && (uuidResolved || isRetryableLookupFailure(error))
    }

    internal fun isFriendList(text: String): Boolean {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 3) return false
        if (! delimiter.matches(lines.first().trim()) || ! delimiter.matches(lines.last().trim())) return false
        return lines.any { friendListHeader.containsMatchIn(it) }
    }

    private fun findName(text: String, name: String): Int {
        var start = text.indexOf(name, ignoreCase = true)
        while (start != - 1) {
            val before = text.getOrNull(start - 1)
            val after = text.getOrNull(start + name.length)
            if (before?.isUsernameCharacter() != true && after?.isUsernameCharacter() != true) return start
            start = text.indexOf(name, start + 1, ignoreCase = true)
        }
        return - 1
    }

    private fun appendStyledRange(
        component: Component,
        start: Int,
        end: Int,
        output: MutableComponent,
        transformStyle: (Style) -> Style = { it }
    ) {
        if (start >= end) return
        var visibleOffset = 0

        component.visit({ style, text ->
            val visible = text.removeFormatting()
            val segmentStart = visibleOffset
            val segmentEnd = segmentStart + visible.length
            val overlapStart = maxOf(start, segmentStart)
            val overlapEnd = minOf(end, segmentEnd)

            if (overlapStart < overlapEnd) {
                val rawStart = rawIndexAtVisibleOffset(text, overlapStart - segmentStart)
                val rawEnd = rawIndexAtVisibleOffset(text, overlapEnd - segmentStart)
                val formatting = legacyFormattingCode.findAll(text.substring(0, rawStart)).joinToString("") { it.value }
                output.append(Component.literal(formatting + text.substring(rawStart, rawEnd)).setStyle(transformStyle(style)))
            }

            visibleOffset = segmentEnd
            Optional.empty<String>()
        }, Style.EMPTY)
    }

    private fun rawIndexAtVisibleOffset(text: String, visibleOffset: Int): Int {
        var rawIndex = 0
        var visibleIndex = 0

        while (rawIndex < text.length) {
            if ((text[rawIndex] == '§' || text[rawIndex] == '&') && rawIndex + 1 < text.length) {
                rawIndex += 2
                continue
            }
            if (visibleIndex == visibleOffset) return rawIndex
            visibleIndex ++
            rawIndex ++
        }

        return text.length
    }

    internal fun formatFriendLine(
        original: Component,
        name: String,
        milliseconds: Long,
        shortenLocations: Boolean = true,
        floor: String = "M7",
        sPlus: Boolean = true
    ): Component {
        return formatFriendLine(original, name, PersonalBest.Time(milliseconds), floor, sPlus, shortenLocations)
    }

    private fun Char.isUsernameCharacter() = isLetterOrDigit() || this == '_'

    internal data class FriendEntry(val displayName: String, val lookupNames: List<String>)

    private class PageState(
        val lines: List<Component>,
        val personalBests: ConcurrentHashMap<String, Lookup>
    ) {
        @Volatile
        var displayedMessage: Component? = null
    }

    /** What the API said about a friend: their PB times (fetched once for every floor), or why there are none. */
    private sealed interface Lookup {
        data class Found(val times: PbTimes): Lookup
        data object NoData: Lookup
        data object Unavailable: Lookup
        data object Retrying: Lookup
    }

    /** PB times by floor number ("1" to "7"), for normal floors and Master Mode. */
    internal data class PbTimes(val floors: TierTimes, val master: TierTimes)

    internal data class TierTimes(val s: Map<String, Long>, val sPlus: Map<String, Long>) {
        companion object {
            fun of(tier: DungeonStats.TierData) = TierTimes(tier.fastestTimeS, tier.fastestTimeSPlus)
        }
    }

    internal sealed interface PersonalBest {
        data class Time(val milliseconds: Long): PersonalBest
        data object None: PersonalBest
        data object Unavailable: PersonalBest
        data object Retrying: PersonalBest
    }

    @Volatile private var loggedDataShape = false
    @Volatile private var warnedNoSTimes = false
    private const val RETRY_DELAY_MS = 5_000L
    private val nameLookupFailure = Regex("^[A-Za-z0-9_]{1,16} not found$", RegexOption.IGNORE_CASE)
    private val httpFailure = Regex("HTTP\\s+(?<status>\\d{3})", RegexOption.IGNORE_CASE)
    private val legacyFormattingCode = Regex("[§&][0-9a-fk-or]", RegexOption.IGNORE_CASE)
}
