package com.github.vcth4nh.idesense.tools.navigation.dataflow

import junit.framework.TestCase

class SliceRowsUnitTest : TestCase() {

    // The chunks of a Java row (IDE test SliceTreeTest): the line number, a space and a thin space,
    // the line text in parts, and the place of the usage.
    fun testJoinDropsLineNumberAndThinSpace() {
        assertEquals(
            "l = d; in X.set(String)",
            SliceRows.joinRowChunks(listOf("52", " \u2009", "l = ", "d", ";", " in X.set(String)"))
        )
    }

    fun testJoinOfOnlyTheLineNumberIsEmpty() {
        assertEquals("", SliceRows.joinRowChunks(listOf("7")))
    }
}
