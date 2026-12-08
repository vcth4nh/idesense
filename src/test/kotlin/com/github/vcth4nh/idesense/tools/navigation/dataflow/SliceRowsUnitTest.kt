package com.github.vcth4nh.idesense.tools.navigation.dataflow

import junit.framework.TestCase

class SliceRowsUnitTest : TestCase() {

    // The chunks of a Java row (IDE test SliceTreeTest): the line number, a space and a thin space,
    // the line text in parts, and the place of the usage.
    fun testJoinDropsLineNumberAndThinSpace() {
        assertEquals(
            "l = d; in X.set(String)",
            SliceRows.joinRowChunks(listOf("52", SEPARATOR, "l = ", "d", ";", " in X.set(String)"), lineNumberFirst = true, SEPARATOR)
        )
    }

    fun testJoinOfOnlyTheLineNumberIsEmpty() {
        assertEquals("", SliceRows.joinRowChunks(listOf("7"), lineNumberFirst = true, SEPARATOR))
    }

    // With no document, chunk 0 is the element text (UsageInfo2UsageAdapter.computeText), and Java
    // puts the separator and the place after it.
    fun testJoinKeepsChunkZeroWhenItIsNoLineNumber() {
        assertEquals(
            "d in X.set(String)",
            SliceRows.joinRowChunks(listOf("d", SEPARATOR, " in X.set(String)"), lineNumberFirst = false, SEPARATOR)
        )
    }

    // A row of a language with no separator: chunk 1 is text of the row.
    fun testJoinKeepsAChunkOneThatIsNoSeparator() {
        assertEquals("Method foo", SliceRows.joinRowChunks(listOf("Method", " ", "foo"), lineNumberFirst = false, SEPARATOR))
    }

    private companion object {
        // FontUtil.spaceAndThinSpace() with a font that has the thin space.
        const val SEPARATOR = " \u2009"
    }
}
