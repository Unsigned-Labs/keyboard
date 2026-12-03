package `in`.unsigned.keyboard.panels

import android.text.InputType
import org.junit.Assert.*
import org.junit.Test

class SelectionActionPolicyTest {
    @Test fun blocksPasswordFieldsAndMissingSessions() {
        val text = InputType.TYPE_CLASS_TEXT
        val pw = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertNotNull(SelectionActionPolicy.blockedReason(text, hasSession = false))
        assertNotNull(SelectionActionPolicy.blockedReason(pw, hasSession = true))
        assertNull(SelectionActionPolicy.blockedReason(text, hasSession = true))
    }

    @Test fun extractsBoundedSelectionsAndAppliesCaseTransforms() {
        assertNull(SelectionActionPolicy.extractSelection("   "))
        assertNull(SelectionActionPolicy.extractSelection("x".repeat(SELECTION_ACTION_MAX_CHARS + 1)))
        assertEquals("hello world", SelectionActionPolicy.extractSelection("  hello world  "))
        assertEquals("HELLO WORLD", SelectionActionPolicy.applyCase("hello world", CaseTransform.UPPER))
        assertEquals("hello world", SelectionActionPolicy.applyCase("HeLLo WoRLd", CaseTransform.LOWER))
        assertEquals("Hello World", SelectionActionPolicy.applyCase("hello WORLD", CaseTransform.TITLE))
    }

    @Test fun verifiesSelectionSnapshotBeforeApplyingReplacement() {
        val snap = SelectionSnapshot("hello", 0, 5)
        assertTrue(SelectionActionPolicy.selectionMatches("hello", snap))
        assertTrue(SelectionActionPolicy.selectionMatches(" hello ", snap))
        assertFalse(SelectionActionPolicy.selectionMatches("world", snap))
        assertFalse(SelectionActionPolicy.selectionMatches(null, snap))
        assertEquals("hello (नमस्ते)", SelectionActionPolicy.insertAfterText("hello", "नमस्ते"))
    }
}
