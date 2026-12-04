package `in`.unsigned.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardStateTest {

    @Test
    fun shiftState_tapCycle() {
        assertEquals(ShiftState.MANUAL_SHIFTED, ShiftState.OFF.onShiftTap())
        assertEquals(ShiftState.CAPS_LOCKED, ShiftState.MANUAL_SHIFTED.onShiftTap())
        assertEquals(ShiftState.OFF, ShiftState.CAPS_LOCKED.onShiftTap())
        assertEquals(ShiftState.OFF, ShiftState.AUTO_SHIFTED.onShiftTap())
    }

    @Test
    fun shiftState_textCommittedClearsSingleShotOnly() {
        assertEquals(ShiftState.OFF, ShiftState.OFF.onTextCommitted())
        assertEquals(ShiftState.OFF, ShiftState.AUTO_SHIFTED.onTextCommitted())
        assertEquals(ShiftState.OFF, ShiftState.MANUAL_SHIFTED.onTextCommitted())
        assertEquals(ShiftState.CAPS_LOCKED, ShiftState.CAPS_LOCKED.onTextCommitted())
    }

    @Test
    fun shiftState_autoShiftRespectsManualAndCapsLock() {
        assertEquals(ShiftState.AUTO_SHIFTED, ShiftState.OFF.onAutoShift(true))
        assertEquals(ShiftState.OFF, ShiftState.AUTO_SHIFTED.onAutoShift(false))
        assertEquals(ShiftState.MANUAL_SHIFTED, ShiftState.MANUAL_SHIFTED.onAutoShift(false))
        assertEquals(ShiftState.CAPS_LOCKED, ShiftState.CAPS_LOCKED.onAutoShift(false))
        assertTrue(ShiftState.CAPS_LOCKED.isCapsLock)
        assertTrue(ShiftState.MANUAL_SHIFTED.isSingleShift)
        assertFalse(ShiftState.CAPS_LOCKED.isSingleShift)
    }

    @Test
    fun layerState_togglesAndPages() {
        val letters: LayerState = LayerState.Letters()
        assertFalse(letters.isSymbols)
        val page2 = letters.withPage("alt")
        assertEquals("alt", page2.pageId)
        assertFalse(page2.isSymbols)

        val symbols = page2.toggleSymbols()
        assertTrue(symbols.isSymbols)
        assertEquals(null, symbols.pageId)

        val symPage2 = symbols.withPage("sym2")
        assertEquals("sym2", symPage2.pageId)
        assertEquals(LayerState.Letters(null), symPage2.toggleSymbols())
    }

    @Test
    fun stripState_priorityOrder() {
        // Suppressed beats everything
        assertEquals(
            StripState.Suppressed,
            StripState.resolve(
                suppressed = true,
                inlineShown = true,
                showStrip = true,
                incognito = true,
                toolbarExpanded = true,
                hasToolbar = true,
                clipChip = "clip",
                candidates = listOf("a"),
                hardwareIndex = 0,
            )
        )
        // InlineAutofill beats toolbar and candidates
        assertEquals(
            StripState.InlineAutofill,
            StripState.resolve(
                suppressed = false,
                inlineShown = true,
                showStrip = true,
                incognito = false,
                toolbarExpanded = true,
                hasToolbar = true,
                clipChip = "clip",
                candidates = listOf("a"),
                hardwareIndex = 0,
            )
        )
        // Candidates beat collapsed toolbar
        assertEquals(
            StripState.Candidates(listOf("hello"), -1),
            StripState.resolve(
                suppressed = false,
                inlineShown = false,
                showStrip = true,
                incognito = false,
                toolbarExpanded = false,
                hasToolbar = true,
                clipChip = "clip",
                candidates = listOf("hello"),
                hardwareIndex = -1,
            )
        )
        // Expanded toolbar beats candidates
        assertEquals(
            StripState.ToolbarExpanded,
            StripState.resolve(
                suppressed = false,
                inlineShown = false,
                showStrip = true,
                incognito = false,
                toolbarExpanded = true,
                hasToolbar = true,
                clipChip = "clip",
                candidates = listOf("hello"),
                hardwareIndex = -1,
            )
        )
        // ClipboardChip shows when no candidates and no toolbar
        assertEquals(
            StripState.ClipboardChip("hello"),
            StripState.resolve(
                suppressed = false,
                inlineShown = false,
                showStrip = true,
                incognito = false,
                toolbarExpanded = false,
                hasToolbar = false,
                clipChip = "hello",
                candidates = emptyList(),
                hardwareIndex = -1,
            )
        )
        // Incognito hides clipboard chip and candidates
        assertEquals(
            StripState.Incognito,
            StripState.resolve(
                suppressed = false,
                inlineShown = false,
                showStrip = true,
                incognito = true,
                toolbarExpanded = false,
                hasToolbar = false,
                clipChip = "hello",
                candidates = listOf("a"),
                hardwareIndex = -1,
            )
        )
    }

    @Test
    fun overlayState_exclusivityFlags() {
        assertTrue(OverlayState.Keyboard.isKeyboard)
        assertFalse(OverlayState.Keyboard.isPanel)
        assertFalse(OverlayState.Keyboard.isBar)

        val panel = OverlayState.Panel(OverlayState.PanelKind.VOICE)
        assertTrue(panel.isPanel)
        assertFalse(panel.isBar)

        val bar = OverlayState.Bar(OverlayState.BarKind.TRANSLATE)
        assertTrue(bar.isBar)
        assertFalse(bar.isPanel)
    }
}
