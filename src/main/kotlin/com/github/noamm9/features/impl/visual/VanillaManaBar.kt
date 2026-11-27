package com.github.noamm9.features.impl.visual

import com.github.noamm9.NoammAddons.MOD_ID
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.MainThreadPacketReceivedEvent
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.features.Feature
import com.github.noamm9.utils.ActionBarParser
import com.github.noamm9.utils.ChatUtils.formattedText
import com.github.noamm9.utils.location.LocationUtils
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.resources.Identifier
import net.minecraft.util.Util
import kotlin.math.ceil

/**
 * Skyblocker's vanilla style mana bar, ported: in SkyBlock your mana takes the hunger bar's place as 20 mana icons in two
 * rows, with overflow mana in its own colour, and the icons blink when mana is spent.
 *
 * From Skyblocker (VanillaStyleManaBar and StatusBarTracker's mana estimate, LGPL-3.0), with its sprites:
 * https://github.com/SkyblockerMod/Skyblocker
 */
object VanillaManaBar: Feature(name = "Vanilla Mana Bar", description = "Shows your mana in place of the hunger bar, like Skyblocker's vanilla style mana bar.") {
    private val blinking by ToggleSetting("Blink on Mana Use", true)

    private const val NOTCHES = 20
    private const val BLINK_LENGTH = 1000L
    private const val BLINK_FREQUENCY = 300L

    private fun sprite(name: String) = Identifier.fromNamespaceAndPath(MOD_ID, "vanilla_mana/$name")
    private val containerSprite = sprite("container")
    private val containerBlinkSprite = sprite("container_blink")
    private val manaFull = sprite("mana_full")
    private val manaHalf = sprite("mana_half")
    private val manaFullBlink = sprite("mana_full_blink")
    private val manaHalfBlink = sprite("mana_half_blink")
    private val overflowFull = sprite("overflow_full")
    private val overflowHalf = sprite("overflow_half")
    private val overflowFullBlink = sprite("overflow_full_blink")
    private val overflowHalfBlink = sprite("overflow_half_blink")
    private val overflowDarkFull = sprite("overflow_dark_full")
    private val overflowDarkHalf = sprite("overflow_dark_half")
    private val overflowDarkFullBlink = sprite("overflow_dark_full_blink")
    private val overflowDarkHalfBlink = sprite("overflow_dark_half_blink")

    // (the mana shown: the action bar's, and between its updates an estimate of the regeneration, as Skyblocker does)
    private var mana = 0
    private var max = 0
    private var overflow = 0
    private var perSecond = 0
    private var lastValue = 0
    private var lastChangeTick = 0
    private var ticks = 0

    // (for the blinking after mana is spent)
    private var lastMana = 0
    private var lastOverflow = 0
    private var manaBlinkStart = 0
    private var overflowBlinkStart = 0
    private var blinkEnd = 0L

    private val active get() = enabled && LocationUtils.inSkyblock

    override fun init() {
        // (the hunger bar and the mount's health bar are hidden while it's on; one of the two is drawn at a time)
        for (vanilla in listOf(VanillaHudElements.FOOD_BAR, VanillaHudElements.MOUNT_HEALTH)) {
            HudElementRegistry.replaceElement(vanilla) { original ->
                HudElement { context, delta -> if (! active) original.extractRenderState(context, delta) }
            }
            HudElementRegistry.attachElementBefore(vanilla, Identifier.fromNamespaceAndPath(MOD_ID, "vanilla_mana_bar_" + vanilla.path)) { context, _ ->
                if (active) draw(context)
            }
        }

        // (after ActionBarParser, which reads the numbers)
        register<MainThreadPacketReceivedEvent.Post>(EventPriority.LOWEST) {
            if (! LocationUtils.inSkyblock) return@register
            val text = when (val packet = event.packet) {
                is ClientboundSystemChatPacket -> if (packet.overlay()) packet.content.formattedText else return@register
                is ClientboundSetActionBarTextPacket -> packet.text.formattedText
                else -> return@register
            }
            when {
                ActionBarParser.MANA_REGEX.containsMatchIn(text) ->
                    update(ActionBarParser.currentMana, ActionBarParser.maxMana, ActionBarParser.overflowMana)
                // (a "-50 Mana (Ability)" bar hides the mana and overflow; ActionBarParser takes the cost off already)
                ActionBarParser.MANA_USAGE_REGEX.containsMatchIn(text) ->
                    update(ActionBarParser.currentMana, ActionBarParser.maxMana, overflow)
            }
        }

        register<TickEvent.End> {
            ticks ++
            if (ticks - lastChangeTick > 0 && (ticks - lastChangeTick) % 20 == 0) mana = (mana + perSecond).coerceAtMost(max)
        }
    }

    private fun update(value: Int, maxValue: Int, overflowValue: Int) {
        mana = value
        max = maxValue
        overflow = overflowValue
        if (mana != max && lastValue < mana) perSecond = (mana - lastValue).coerceAtLeast(0)
        if (lastValue != mana || mana == max) lastChangeTick = ticks
        lastValue = mana
    }

    private fun draw(context: GuiGraphicsExtractor) {
        if (max <= 0) return
        val now = Util.getMillis()
        if (blinking.value && lastMana + lastOverflow > mana + overflow && mana != max) {
            if (blinkEnd <= now) {
                manaBlinkStart = lastMana
                overflowBlinkStart = lastOverflow
            }
            // (already blinking: keep the same frame of the blink going)
            blinkEnd = if (blinkEnd >= now) (now + BLINK_LENGTH) / BLINK_FREQUENCY * BLINK_FREQUENCY + blinkEnd % BLINK_FREQUENCY
            else now + BLINK_LENGTH
        }
        val blink = blinking.value && blinkEnd > now && (blinkEnd - now) / (BLINK_FREQUENCY / 2) % 2 == 1L
        if (blinkEnd <= now) {
            manaBlinkStart = 0
            overflowBlinkStart = 0
        }
        lastMana = mana
        lastOverflow = overflow

        val manaHalves = mana * NOTCHES * 2 / max
        val manaNotches = ceil(manaHalves / 2.0).toInt()
        val manaBlinkHalves = manaBlinkStart * NOTCHES * 2 / max
        val manaBlinkNotches = ceil(manaBlinkHalves / 2.0).toInt()
        val overflowHalves = overflow * NOTCHES * 2 / max
        val overflowNotches = ceil(overflowHalves / 2.0).toInt()
        val overflowBlinkHalves = overflowBlinkStart * NOTCHES * 2 / max
        val overflowBlinkNotches = ceil(overflowBlinkHalves / 2.0).toInt()

        for (i in 0 until NOTCHES) {
            val row = i / 10
            val column = i % 10
            fun half(notches: Int, halves: Int) = i < notches && notches - 1 == i && halves % 2 == 1
            fun notch(sprite: Identifier) {
                val top = context.guiHeight() - 39
                val right = context.guiWidth() / 2 + 91
                context.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, right - column * 8 - 9, top - row * 10, 9, 9)
            }

            notch(if (blink) containerBlinkSprite else containerSprite)
            if (manaNotches > 0) {
                if (i < overflowNotches) notch(overflowDark(half(overflowNotches, overflowHalves), blink))
                if (i < manaBlinkNotches && blink) notch(manaSprite(half(manaBlinkNotches, manaBlinkHalves), true))
                if (i < manaNotches) notch(manaSprite(half(manaNotches, manaHalves), false))
            }
            else {
                if (i < manaBlinkNotches && blink) notch(manaSprite(half(manaBlinkNotches, manaBlinkHalves), true))
                if (i < overflowBlinkNotches && blink) notch(overflowSprite(half(overflowBlinkNotches, overflowBlinkHalves), true))
                if (i < overflowNotches) notch(overflowSprite(half(overflowNotches, overflowHalves), false))
            }
        }
    }

    private fun manaSprite(isHalf: Boolean, isBlink: Boolean) =
        if (isHalf) (if (isBlink) manaHalfBlink else manaHalf) else (if (isBlink) manaFullBlink else manaFull)

    private fun overflowSprite(isHalf: Boolean, isBlink: Boolean) =
        if (isHalf) (if (isBlink) overflowHalfBlink else overflowHalf) else (if (isBlink) overflowFullBlink else overflowFull)

    private fun overflowDark(isHalf: Boolean, isBlink: Boolean) =
        if (isHalf) (if (isBlink) overflowDarkHalfBlink else overflowDarkHalf) else (if (isBlink) overflowDarkFullBlink else overflowDarkFull)
}
