package com.livebilingual.app

import com.livebilingual.app.core.BidiHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BidiHelperTest {

    @Test
    fun detectsMixedEgyptianArabicAndEnglishDirectionCorrectly() {
        assertTrue(BidiHelper.isFirstStrongRtl("عملت deploy للـ APK النهارده"))
        assertTrue(BidiHelper.containsArabic("عملت deploy للـ APK"))
        assertTrue(BidiHelper.containsLatin("عملت deploy للـ APK"))

        assertFalse(BidiHelper.isFirstStrongRtl("We shipped the APK release اليوم"))
        assertFalse(BidiHelper.isFirstStrongRtl("12345 — test line"))
        assertTrue(BidiHelper.isFirstStrongRtl("12345 — أهلاً بيك"))
    }

    @Test
    fun formatsClocksAndOffsetsAccurately() {
        assertEquals("00:00:00", BidiHelper.formatDurationClock(0L))
        assertEquals("02:05:09", BidiHelper.formatDurationClock(7_509_000L))
        assertEquals("00:45", BidiHelper.formatOffsetBadge(45_000L))
        assertEquals("1:02:03", BidiHelper.formatOffsetBadge(3_723_000L))
        assertEquals("hello world", BidiHelper.normalizeTranscriptText("  hello   world \n "))
    }
}
