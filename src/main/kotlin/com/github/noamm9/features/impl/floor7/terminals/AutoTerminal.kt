package com.github.noamm9.features.impl.floor7.terminals

//#if CHEAT

import com.github.noamm9.compat.warpMouse
import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.*
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.features.Feature
import com.github.noamm9.features.impl.floor7.terminals.impl.*
import com.github.noamm9.features.impl.floor7.terminals.sim.TerminalSimScreen
import com.github.noamm9.mixin.IAbstractContainerScreen
import com.github.noamm9.mixin.IMouseHandler
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.GuiUtils
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.equalsOneOf
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.RenderHelper.width
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import kotlin.math.pow

object AutoTerminal: Feature("Automatically clicks terminals for you.") {
    private val mode by DropdownSetting("Mode", 0, listOf("Auto", "Triggerbot")).withDescription("Auto clicks the whole terminal by itself. Triggerbot clicks only the solution slot under your mouse (Melody: the button you hover, once it lines up), with the same delays and settings").section("Settings")
    private val autoDelay by RangeSliderSetting("Click Delay", 150 to 150, 80, 500, 5, "ms").withDescription("Fixed delay between clicks in milliseconds.")
    private val offtick by ToggleSetting("Off Tick Clicks").withDescription("Makes the auto check every frame if it can click or not instead of every server tick.")
    private val clickOrder by DropdownSetting("Click Order", 2, listOf("None", "Random", "Human", "Skizo")).withDescription("Human: Logic pathing. Skizo: Chaotic/Furthest.").showIf { mode.value == 0 }
    private val invwalk by ToggleSetting("Fake InvWalk").withDescription("Draws the Term name and progress on screen rather then the solution").showIf { mode.value == 0 }
    private val aimFirst by ToggleSetting("Aim At First", true).withDescription("Moves your cursor onto the first slot to click when a terminal opens (Numbers: the 1, Melody: the button). Nothing is clicked until it gets there").showIf { mode.value == 1 }
    private val aimTime by SliderSetting("Aim Time", 100, 0, 300, 10, "ms").withDescription("How long the cursor takes to get there. 0 jumps straight there").showIf { mode.value == 1 && aimFirst.value }

    private val autoMelody by ToggleSetting("Melody", true).section("Melody-AutoTerm")
    private val melodyFcDelay by ToggleSetting("First Click Delay", true).showIf { autoMelody.value }
    private val melodySkip by ToggleSetting("Melody Skip").showIf { autoMelody.value }
    private val melodySkipMode by DropdownSetting("Skip Mode", 0, listOf("Edges", "All")).showIf { autoMelody.value && melodySkip.value }
    private val melodySkipFirstRow by ToggleSetting("Skip First Row").showIf { autoMelody.value && melodySkip.value }

    private val autoNumbers by ToggleSetting("Numbers", true).section("Terminals")
    private val autoColors by ToggleSetting("Colors", true)
    private val autoRubix by ToggleSetting("Rubix", true)
    private val autoRedGreen by ToggleSetting("Red-Green", true)
    private val autoStartWith by ToggleSetting("Start-With", true)

    private var lastClickedSlot: Int? = null
    private var lastClickTime = 0L
    private var lastClickTick = 0L
    private var clickDelay = 0

    private var aimFor: Any? = null
    private var aimSlot: Int? = null
    private var aimFrom: Pair<Double, Double>? = null
    private var aimStart = 0L
    private var aimDone = false

    override fun init() {
        hudElement(
            "AutoTerminal - FakeInvWalk",
            centered = { true },
            enabled = { invwalk.value && ! triggerbot },
            shouldDraw = { currentHandler?.enabled() == true }
        ) { ctx, e ->
            val handler = if (e) NumberTerminal else currentHandler !!
            val maxClicks = if (e) NumberTerminal.gridSize.run { first * second } else handler.maxClicks()
            val completed = if (e) 4 else handler.completedClicks()

            val title = "§3In Terminal (${handler.displayName})"
            val progress = "§b[${completed.coerceIn(0, maxClicks)}/$maxClicks]${handler.progressSuffix()}"

            ctx.drawCenteredString(title, 0, 0)
            if (maxClicks != null && maxClicks > 0) ctx.drawCenteredString(progress, 0, 10f)

            maxOf(title.width(), progress.width()).toFloat() to 20f
        } defaults {
            x = Resolution.width / 2
            y = Resolution.height / 2 - Resolution.height / 10
            scale = 3f
        }

        register<TerminalEvent.SlotUpdate> {
            if (! autoMelody.value) return@register
            if (event.handler !is MelodyTerminal) return@register
            lastClickedSlot = null
        }

        register<RenderWorldEvent> {
            aimTick()
            if (offtick.value) autoTick()
        }

        register<TickEvent.Server> {
            if (! offtick.value) autoTick()
            melodyTick()
        }

        register<ContainerEvent.MouseClick>(EventPriority.HIGH) {
            val handler = currentHandler ?: return@register
            if (handler.enabled()) event.isCanceled = true
        }

        register<ContainerEvent.Keyboard>(EventPriority.HIGH) {
            if (event.key.equalsOneOf(KeyMappingHelper.getBoundKeyOf(mc.options.keyInventory).value, InputConstants.KEY_ESCAPE)) return@register
            val handler = currentHandler ?: return@register
            if (handler.enabled()) event.isCanceled = true
        }

        register<ScreenEvent.PreRender>(EventPriority.HIGH) {
            if (! invwalk.value || triggerbot) return@register
            val handler = currentHandler ?: return@register
            if (handler.enabled()) event.isCanceled = true
        }

        register<TerminalEvent.Break> { lastClickedSlot = null }

        register<TerminalEvent.Close> {
            lastClickedSlot = null
            lastClickTime = 0L
            lastClickTick = 0L
            clickDelay = 0
            aimFor = null
        }
    }

    private fun melodyTick() {
        if (! autoMelody.value) return
        if (melodyFcDelay.value && checkFcDelay()) return
        val handler = currentHandler ?: return
        if (handler !is MelodyTerminal) return
        if (System.currentTimeMillis() - lastClickTime < 250) return

        val current = MelodyTerminal.current ?: return
        val correct = MelodyTerminal.correct ?: return
        val buttonRow = MelodyTerminal.buttonRow ?: return
        if (current != correct) return

        val actualSlot = buttonRow * 9 + 16
        if (triggerbot && (aiming() || hoveredSlot(handler) != actualSlot)) return
        val screen = simScreen
        if (screen == null && lastClickedSlot == actualSlot) return
        if (checkLastClickDelay(actualSlot)) return

        clickSlot(actualSlot)
        lastClickTime = System.currentTimeMillis()
        lastClickedSlot = actualSlot

        if (buttonRow == 2) return
        if (! melodySkip.value) return
        if (! melodySkipFirstRow.value && buttonRow == 0 && current != 4) return
        if (! (melodySkipMode.value == 1 || (melodySkipMode.value == 0 && (current == 0 || current == 4)))) return

        val windowId = TerminalListener.lastWindowId
        val check = {
            if (screen != null) mc.gui.screen() === screen
            else TerminalListener.inTerm && TerminalListener.currentHandler is MelodyTerminal && windowId == TerminalListener.lastWindowId
        }
        val skip = { slot: Int -> if (check() && ! checkLastClickDelay(slot)) clickSlot(slot) }
        if (buttonRow < 3) ThreadUtils.scheduledTask(1) { skip(actualSlot + 9) }
        if (buttonRow < 2) ThreadUtils.scheduledTask(2) { skip(actualSlot + 18) }
    }

    private fun autoTick() {
        val handler = currentHandler ?: return
        if (handler is MelodyTerminal) return
        if (! handler.enabled()) return
        if (handler.solution.isEmpty()) return
        if (checkFcDelay() || checkLastClickDelay(handler.solution.first().slotId)) return
        if (offtick.value && simScreen == null && lastClickTick == DungeonListener.currentTime) return
        if (System.currentTimeMillis() - lastClickTime < clickDelay) return
        if (triggerbot) {
            handler.triggerClick()
            return
        }

        lastClickTime = System.currentTimeMillis()
        lastClickTick = DungeonListener.currentTime
        clickDelay = autoDelay.random()

        handler.autoClick()
    }

    /** Once per opened terminal, moves the cursor onto the first slot to click, easing out over Aim Time. */
    private fun aimTick() {
        if (! triggerbot || ! aimFirst.value) return
        val handler = currentHandler ?: return
        if (! handler.enabled()) return
        val opened = openedTerminal() ?: return
        if (opened != aimFor) {
            aimFor = opened
            aimSlot = null
            aimFrom = null
            aimDone = false
        }
        if (aimDone) return

        val inSolver = simScreen != null || TerminalSolver.draws(handler)
        if (aimSlot == null) aimSlot = firstSlot(handler, inSolver)
        val slot = aimSlot ?: run {
            aimDone = true
            return
        }
        val (x, y) = (if (inSolver) TerminalSolver.slotCentre(handler, slot) else chestSlotCentre(slot)) ?: return
        val now = System.currentTimeMillis()
        val (fromX, fromY) = aimFrom ?: (mc.mouseHandler.xpos() to mc.mouseHandler.ypos()).also {
            aimFrom = it
            aimStart = now
        }

        val t = if (aimTime.value <= 0) 1.0 else ((now - aimStart) / aimTime.value.toDouble()).coerceAtMost(1.0)
        val eased = 1 - (1 - t).pow(3)
        moveCursor(fromX + (x - fromX) * eased, fromY + (y - fromY) * eased)
        if (t >= 1.0) aimDone = true
    }

    /** The cursor is still on its way to the first slot: nothing is clicked meanwhile. */
    private fun aiming() = triggerbot && aimFirst.value && ! (aimDone && aimFor == openedTerminal())

    /** Which terminal is open: the simulator's screen, or the real one's opening time; null until the real one's items are in. */
    private fun openedTerminal(): Any? = simScreen ?: TerminalListener.initialOpenTime.takeIf { it != 0L }

    /** The first slot to click: Numbers' 1 (the solution's first for the rest), Melody's button in its current row. */
    private fun firstSlot(handler: Terminal, inSolver: Boolean): Int? {
        if (handler !is MelodyTerminal) return handler.solution.firstOrNull()?.slotId
        val row = MelodyTerminal.buttonRow ?: 0
        return if (inSolver) MelodyTerminal.buttonCell(row) else MelodyTerminal.claySlots.getOrNull(row)
    }

    /** The centre of [slot] in the open chest menu, in the mouse's window coordinates. */
    private fun chestSlotCentre(slot: Int): Pair<Double, Double>? {
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return null
        val (x, y) = GuiUtils.getSlotPos(screen, slot) ?: return null
        val window = mc.window
        return (x + 8.0) * window.screenWidth / window.guiScaledWidth to (y + 8.0) * window.screenHeight / window.guiScaledHeight
    }

    private fun moveCursor(x: Double, y: Double) {
        (mc.mouseHandler as IMouseHandler).apply {
            setXpos(x)
            setYpos(y)
        }
        warpMouse(x, y)
    }

    /** Clicks the solution slot under the mouse, if it is one; the click delay then counts from this click. */
    private fun Terminal.triggerClick() {
        if (aiming()) return
        val click = getClickForSlot(hoveredSlot(this) ?: return) ?: return
        if (lastClickedSlot == click.slotId && this !is RubixTerminal) return

        lastClickTime = System.currentTimeMillis()
        lastClickTick = DungeonListener.currentTime
        clickDelay = autoDelay.random()

        lastClickedSlot = click.slotId
        predict(click)
        click.click()
    }

    /** The terminal slot under the mouse: in the solver's menu when it draws this terminal (always in the simulator), else in the chest menu. */
    private fun hoveredSlot(handler: Terminal): Int? {
        if (simScreen != null || TerminalSolver.draws(handler)) {
            return if (handler is MelodyTerminal) MelodyTerminal.hoveredButton?.let(MelodyTerminal.claySlots::getOrNull)
            else TerminalSolver.hoveredSlot
        }
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return null
        return (screen as IAbstractContainerScreen).hoveredSlot?.index
    }

    private fun Terminal.autoClick() {
        val rawClick = if (this == NumberTerminal) solution.first()
        else when (clickOrder.value) {
            1 -> solution.random()
            2 -> HumanClickOrder.getBestClick(this)
            3 -> HumanClickOrder.getWorstClick(this)
            else -> solution.first()
        }

        if (lastClickedSlot == rawClick.slotId && this !is RubixTerminal) return

        val finalClick = if (this is RubixTerminal) getClickForSlot(rawClick.slotId) !! else rawClick

        lastClickedSlot = finalClick.slotId
        predict(finalClick)
        finalClick.click()
    }

    private fun Terminal.enabled() = when (this) {
        is NumberTerminal -> autoNumbers.value
        is ColorsTerminal -> autoColors.value
        is MelodyTerminal -> autoMelody.value
        is RubixTerminal -> autoRubix.value
        is RedGreenTerminal -> autoRedGreen.value
        is StartWithTerminal -> autoStartWith.value
    }

    private val triggerbot get() = mode.value == 1
    private val simScreen get() = mc.gui.screen() as? TerminalSimScreen
    private val currentHandler get() = simScreen?.terminal ?: TerminalListener.currentHandler

    private fun checkFcDelay() = simScreen?.isFirstClickDelay() ?: TerminalListener.checkFcDelay()
    private fun checkLastClickDelay(slot: Int) = simScreen?.isLastClickDelay(slot) ?: TerminalListener.checkLastClickDelay(slot)
    private fun TerminalClick.click() = simScreen?.click(this) ?: send()
    private fun clickSlot(slot: Int) = TerminalClick(slot).click()
}
//#endif