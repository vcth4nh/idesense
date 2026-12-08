package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceTruncation
import junit.framework.TestCase

/** The notes of `ide_data_flow`. */
class DataFlowToolUnitTest : TestCase() {

    fun testNoNoteForAWalkWithNoMarkAndNoIndexChange() {
        assertNull(DataFlowTool.notes(emptyMap(), duplicateRows = 0, maxNodes = 200, maxDepth = null, indexChanged = false))
    }

    fun testTruncationNoteJoinsTheReasonsInTheOrderBudgetDepthTime() {
        val truncatedRows = mapOf(SliceTruncation.TIME to 1, SliceTruncation.DEPTH to 4, SliceTruncation.NODE_BUDGET to 2)

        val notes = DataFlowTool.notes(truncatedRows, duplicateRows = 0, maxNodes = 50, maxDepth = 3, indexChanged = false)

        assertEquals(
            listOf(
                "7 rows have truncated=true: their children are not computed, or only some of them are in the result " +
                    "(2 after the limit maxNodes=50, 4 at maxDepth=3, 1 after the time limit of ${DataFlowTool.WALK_TIME_BUDGET_MS / 1000} seconds). " +
                    "Call the tool again on such a row, or raise maxNodes (at most ${DataFlowTool.MAX_NODES_LIMIT})."
            ),
            notes
        )
    }

    fun testNotesInTheOrderTruncationDuplicateIndex() {
        val notes = DataFlowTool.notes(mapOf(SliceTruncation.TIME to 1), duplicateRows = 3, maxNodes = 200, maxDepth = null, indexChanged = true)

        assertEquals(
            listOf(
                "1 rows have truncated=true: their children are not computed, or only some of them are in the result " +
                    "(1 after the time limit of ${DataFlowTool.WALK_TIME_BUDGET_MS / 1000} seconds). " +
                    "Call the tool again on such a row, or raise maxNodes (at most ${DataFlowTool.MAX_NODES_LIMIT}).",
                "3 rows have duplicate=true: the same expression at the same position is an earlier row of the tree, which holds its children.",
                "The IDE updated its index during the analysis, so rows can be missing. Call the tool again.",
            ),
            notes
        )
    }
}
