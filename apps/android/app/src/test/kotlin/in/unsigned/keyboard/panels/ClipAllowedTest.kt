package `in`.unsigned.keyboard.panels

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipAllowedTest {
    @Test fun ordinaryTextCopiedOutsideIncognitoIsKept() {
        assertEquals(true, clipAllowed(sensitive = false, incognito = false, text = "meet at 5"))
    }

    @Test fun sensitiveClipsAreNeverKept() {
        assertEquals(false, clipAllowed(sensitive = true, incognito = false, text = "hunter2"))
    }

    @Test fun copiesWhileIncognitoAreNeverKept() {
        assertEquals(false, clipAllowed(sensitive = false, incognito = true, text = "meet at 5"))
    }

    @Test fun missingOrBlankTextIsNotKept() {
        assertEquals(false, clipAllowed(sensitive = false, incognito = false, text = null))
        assertEquals(false, clipAllowed(sensitive = false, incognito = false, text = " \n"))
    }
}
