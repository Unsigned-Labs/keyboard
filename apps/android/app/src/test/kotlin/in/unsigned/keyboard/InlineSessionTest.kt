package `in`.unsigned.keyboard

import org.junit.Assert.*
import org.junit.Test

class InlineSessionTest {
    @Test fun newResponseAndEditorInvalidatePendingInflations() {
        val session = InlineSession()
        val first = session.advance()
        assertTrue(session.isCurrent(first))
        val second = session.advance()
        assertFalse(session.isCurrent(first))
        assertTrue(session.isCurrent(second))
        session.advance()
        assertFalse(session.isCurrent(second))
    }
}
