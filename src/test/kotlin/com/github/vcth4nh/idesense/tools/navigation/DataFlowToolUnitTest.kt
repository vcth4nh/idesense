package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceTruncation
import junit.framework.TestCase

/** The notes of `ide_data_flow`. */
class DataFlowToolUnitTest : TestCase() {

    fun testNoNoteForAWalkWithNoMarkAndNoIndexChange() {
        assertNull(DataFlowTool.notes(emptyMap(), duplicateRows = 0, maxNodes = 200, maxDepth = null, indexChanged = false))
    }

    // Each reason that occurs gets its count and its advice, in the order budget, depth, time.
    fun testTruncationNoteGivesTheCountAndTheAdviceOfEachReason() {
        val truncatedRows = mapOf(SliceTruncation.TIME to 1, SliceTruncation.DEPTH to 4, SliceTruncation.NODE_BUDGET to 2)

        val notes = DataFlowTool.notes(truncatedRows, duplicateRows = 0, maxNodes = 50, maxDepth = 3, indexChanged = false)

        assertEquals(
            listOf(
                "7 rows have truncated=true: the children are not computed, or only some of them are in the result " +
                    "(2 after the limit maxNodes=50, 4 at maxDepth=3, 1 after the time limit of $SECONDS seconds). " +
                    "For a row after the limit maxNodes, raise maxNodes (at most ${DataFlowTool.MAX_NODES_LIMIT}) or $AT_ROW. " +
                    "For a row at maxDepth, raise maxDepth or omit it. " +
                    "For a row after the time limit, $AT_ROW."
            ),
            notes
        )
    }

    // At the limit, maxNodes cannot go higher: the advice for the node budget is only the call at the row.
    fun testNodeBudgetAdviceAtTheLimitIsOnlyTheCallAtTheRow() {
        val limit = DataFlowTool.MAX_NODES_LIMIT

        val notes = DataFlowTool.notes(mapOf(SliceTruncation.NODE_BUDGET to 3), duplicateRows = 0, maxNodes = limit, maxDepth = null, indexChanged = false)

        assertEquals(
            listOf(
                "3 rows have truncated=true: the children are not computed, or only some of them are in the result " +
                    "(3 after the limit maxNodes=$limit). For a row after the limit maxNodes, $AT_ROW."
            ),
            notes
        )
    }

    // A row where the analysis failed has a count and no advice.
    fun testFailedRowsHaveACountAndNoAdvice() {
        val truncatedRows = mapOf(SliceTruncation.FAILED to 1, SliceTruncation.DEPTH to 2)

        val notes = DataFlowTool.notes(truncatedRows, duplicateRows = 0, maxNodes = 200, maxDepth = 3, indexChanged = false)

        assertEquals(
            listOf(
                "3 rows have truncated=true: the children are not computed, or only some of them are in the result " +
                    "(2 at maxDepth=3, 1 where the analysis failed). For a row at maxDepth, raise maxDepth or omit it."
            ),
            notes
        )
    }

    fun testOnlyFailedRowsGiveNoAdvice() {
        val notes = DataFlowTool.notes(mapOf(SliceTruncation.FAILED to 1), duplicateRows = 0, maxNodes = 200, maxDepth = null, indexChanged = false)

        assertEquals(
            listOf(
                "1 row has truncated=true: the children are not computed, or only some of them are in the result " +
                    "(1 where the analysis failed)."
            ),
            notes
        )
    }

    // A count of one has the singular verb.
    fun testNotesInTheOrderTruncationDuplicateIndex() {
        val notes = DataFlowTool.notes(mapOf(SliceTruncation.TIME to 1), duplicateRows = 1, maxNodes = 200, maxDepth = null, indexChanged = true)

        assertEquals(
            listOf(
                "1 row has truncated=true: the children are not computed, or only some of them are in the result " +
                    "(1 after the time limit of $SECONDS seconds). For a row after the time limit, $AT_ROW.",
                "1 row has duplicate=true: $DUPLICATE_HOLDER",
                "The IDE updated its index during the analysis, so rows can be missing. Call the tool again.",
            ),
            notes
        )
    }

    fun testDuplicateNoteOfSeveralRows() {
        val notes = DataFlowTool.notes(emptyMap(), duplicateRows = 3, maxNodes = 200, maxDepth = null, indexChanged = false)

        assertEquals(listOf("3 rows have duplicate=true: $DUPLICATE_HOLDER"), notes)
    }

    fun testWalkTimeBudgetIsBelowTheDefaultRequestLimitOfClaudeCode() {
        val requestLimitMs = 60_000L

        assertTrue(
            "The walk limit ${DataFlowTool.WALK_TIME_BUDGET_MS} ms must be at least 10 s below $requestLimitMs ms",
            DataFlowTool.WALK_TIME_BUDGET_MS <= requestLimitMs - 10_000L,
        )
    }

    private companion object {
        val SECONDS = DataFlowTool.WALK_TIME_BUDGET_MS / 1000
        const val AT_ROW = "call the tool at the file, line and column of the row"
        const val DUPLICATE_HOLDER = "another row with the same file, line and column holds the children " +
            "(the first such row in breadth-first order, which can come later in the result)."
    }
}
