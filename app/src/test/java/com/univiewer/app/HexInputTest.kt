package com.univiewer.app

import com.univiewer.app.hex.formatByteCount
import com.univiewer.app.hex.formatHexOffset
import com.univiewer.app.hex.parseHexOffsetInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HexInputTest {

    @Test
    fun parseHexOffsetAcceptsHexAndDecimal() {
        assertEquals(0L, parseHexOffsetInput("0", 100))
        assertEquals(0L, parseHexOffsetInput("0x0", 100))
        assertEquals(512L, parseHexOffsetInput("0x200", 1000))
        assertEquals(512L, parseHexOffsetInput("0X200", 1000))
        assertEquals(255L, parseHexOffsetInput("0xFF", 256))
        assertEquals(255L, parseHexOffsetInput("255", 256))
        assertEquals(255L, parseHexOffsetInput(" 0x00FF ", 256))
        assertEquals(255L, parseHexOffsetInput("0FFh", 256))
        assertEquals(1024L, parseHexOffsetInput("1_024", 4096))
        assertEquals(26L, parseHexOffsetInput("0x1A", 32))
    }

    @Test
    fun parseHexOffsetRejectsInvalidOrOutOfRange() {
        assertNull(parseHexOffsetInput("", 100))
        assertNull(parseHexOffsetInput("   ", 100))
        assertNull(parseHexOffsetInput("-1", 100))
        assertNull(parseHexOffsetInput("0x", 100))
        assertNull(parseHexOffsetInput("xyz", 100))
        assertNull(parseHexOffsetInput("0xGG", 100))
        assertNull(parseHexOffsetInput("100", 100))
        assertNull(parseHexOffsetInput("0x100", 256))
        assertEquals(0L, parseHexOffsetInput("0", 0))
        assertNull(parseHexOffsetInput("1", 0))
    }

    @Test
    fun hexOffsetAndByteCountFormattingAreStable() {
        assertEquals("0x00000200", formatHexOffset(512))
        assertEquals("0xFFFFFFFF", formatHexOffset(0xFFFFFFFFL))
        assertEquals("0 B", formatByteCount(0))
        assertEquals("1023 B", formatByteCount(1023))
        assertEquals("1.0 KB", formatByteCount(1024))
        assertEquals("1.50 MB", formatByteCount(1024L * 1536))
        assertEquals("1.00 GB", formatByteCount(1024L * 1024 * 1024))
    }
}
