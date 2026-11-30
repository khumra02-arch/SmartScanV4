package com.smartscan.print

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfRangesTest {
    @Test fun parsesRanges() {
        assertEquals(listOf(listOf(0, 1, 2), listOf(4)), PdfTools.parseRanges("1-3, 5", 10))
    }
    @Test fun clampsToPageCount() {
        assertEquals(listOf(listOf(8, 9)), PdfTools.parseRanges("9-20", 10))
    }
    @Test fun rejectsBadInput() {
        assertNull(PdfTools.parseRanges("abc", 10))
        assertNull(PdfTools.parseRanges("5-3", 10))
        assertNull(PdfTools.parseRanges("11", 10))
        assertNull(PdfTools.parseRanges("", 10))
    }
}
