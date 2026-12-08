package com.github.vcth4nh.idesense.tools.navigation.dataflow

import com.github.vcth4nh.idesense.tools.models.DataFlowNode
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.slicer.DuplicateMap
import com.intellij.slicer.SliceNode
import com.intellij.slicer.SliceRootNode
import com.intellij.slicer.SliceTreeBuilder
import com.intellij.slicer.SliceUsage
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The limits of a walk. A null [maxDepth] is no depth limit; the top row has depth 0. */
internal data class SliceWalkLimits(val maxNodes: Int, val maxDepth: Int?, val timeBudgetMs: Long)

/** Why a row has `truncated = true`. [FAILED]: the analysis of the row threw an exception. */
internal enum class SliceTruncation { NODE_BUDGET, DEPTH, TIME, FAILED }

/** The tree, the count of its rows, and the counts of the rows with each mark. */
internal data class SliceWalkResult(
    val root: DataFlowNode,
    val nodeCount: Int,
    val truncatedRows: Map<SliceTruncation, Int>,
    val duplicateRows: Int,
)

/**
 * Walks the tree of the IDE's Dataflow window (the slicer) breadth first, from the top row (the
 * root usage). The nodes and the duplicate map are those of the window (`SliceRootNode`,
 * `DuplicateMap`): a row whose usage is an earlier row is a duplicate and gets no children, as in
 * the window. Breadth first, the shallowest copy of a usage holds its children.
 *
 * Each row taken from the queue gets, in a read action, `update()` (the row text), the duplicate
 * check and its data. A row that is no duplicate is expanded if the depth limit, the node budget
 * and the time budget allow it; else it gets `truncated = true`. The children come from
 * `SliceNode.getChildren()` with no outer read action: its own read actions yield to a write
 * action. They are sorted as in the window (`SliceTreeBuilder.SLICE_NODE_COMPARATOR`).
 *
 * An exception of the analysis of one row (not a cancel) does not end the walk: the row keeps the
 * data that it has, or else its position, and gets `truncated = true` ([SliceTruncation.FAILED]).
 */
internal object SliceTreeWalker {

    private val LOG = logger<SliceTreeWalker>()

    private const val DUMB_MODE_POLL_MS = 50L

    /**
     * The walk runs on a background thread under an own progress indicator. Without it, the time
     * budget and the cancel of the call cannot stop a search: `SliceNode.getChildren` makes its own
     * indicator when the thread has none, and the search checks only the indicator of the thread.
     * The indicator is cancelled at the end of the time budget, and when the coroutine is
     * cancelled. At the end of the time budget the walk gives the rows that it has; a cancel of the
     * coroutine gives no result.
     */
    suspend fun walk(project: Project, rootUsage: SliceUsage, limits: SliceWalkLimits): SliceWalkResult = coroutineScope {
        val indicator = ProgressIndicatorBase()
        val timeUp = AtomicBoolean()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.timeBudgetMs)
        // The finally block also runs when the coroutine is cancelled: the cancel reaches the
        // blocking walk through the indicator. UNDISPATCHED enters the try block before launch
        // returns, so a cancel that comes before a thread runs the watcher also runs the block.
        val watch = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                delay(limits.timeBudgetMs)
                timeUp.set(true)
            } finally {
                indicator.cancel()
            }
        }
        try {
            withContext(Dispatchers.Default) {
                val walk = Walk(project, limits, indicator, timeUp, deadline)
                walk.start(rootUsage)
                ProgressManager.getInstance().runProcess(Runnable { walk.expandAll() }, indicator)
                walk.finish()
                walk.result()
            }
        } finally {
            watch.cancel()
        }
    }

    private class Row(val node: SliceNode, val depth: Int) {
        var data: DataFlowNode? = null
        var duplicate = false
        var truncation: SliceTruncation? = null
        val children = mutableListOf<Row>()
    }

    private class Walk(
        private val project: Project,
        private val limits: SliceWalkLimits,
        private val indicator: ProgressIndicator,
        private val timeUp: AtomicBoolean,
        private val deadline: Long,
    ) {
        private val queue = ArrayDeque<Row>()
        private lateinit var top: Row

        /** The rows in the result: the top row and each row added to the queue. */
        private var nodeCount = 0

        fun start(rootUsage: SliceUsage) {
            val topNode = ReadAction.compute<SliceNode, Throwable> {
                SliceRootNode(project, DuplicateMap(), rootUsage).children.single()
            }
            top = Row(topNode, depth = 0)
            queue.addLast(top)
            nodeCount = 1
        }

        /** Takes the rows from the queue until it is empty or the time budget ends. Runs under [indicator]. */
        fun expandAll() {
            while (queue.isNotEmpty()) {
                val row = queue.first()
                try {
                    retrying { visit(row) }
                } catch (e: ProcessCanceledException) {
                    // The indicator is cancelled: at the end of the time budget the rows that are
                    // left get their mark in finish(); a cancel of the coroutine goes on.
                    if (!timeUp.get()) throw e
                    return
                } catch (e: Exception) {
                    // At the end of the time budget the exception can come from the cancelled
                    // indicator: finish() gives the row its data and the mark TIME.
                    if (timeUp.get()) return
                    fail(row, e)
                }
                queue.removeFirst()
                if (row.truncation == SliceTruncation.TIME) return
            }
        }

        /**
         * After the end of the time budget: the current row and each queued row get their data and
         * a mark. Runs with no indicator (the cancelled indicator would stop the read actions).
         */
        fun finish() {
            for (row in queue) {
                try {
                    if (row.data == null) describe(row)
                    if (!row.duplicate) row.truncation = limitOf(row)
                } catch (e: Exception) {
                    fail(row, e)
                }
            }
            queue.clear()
        }

        /**
         * The row whose analysis threw [e] keeps the data that it has, or else its position, and
         * gets the mark [SliceTruncation.FAILED]. A cancel goes on to the caller.
         */
        private fun fail(row: Row, e: Exception) {
            if (e is CancellationException || e is ControlFlowException) throw e
            val data = row.data ?: ReadAction.compute<DataFlowNode, Throwable> { SliceRows.position(project, row.node) }
            row.data = data
            row.truncation = SliceTruncation.FAILED
            LOG.warn("The data-flow analysis failed at ${data.file}:${data.line}:${data.column}", e)
        }

        fun result(): SliceWalkResult {
            val truncatedRows = mutableMapOf<SliceTruncation, Int>()
            var duplicateRows = 0
            fun build(row: Row): DataFlowNode {
                row.truncation?.let { truncatedRows.merge(it, 1, Int::plus) }
                if (row.duplicate) duplicateRows++
                return row.data!!.copy(
                    duplicate = row.duplicate,
                    truncated = row.truncation != null,
                    children = row.children.map { build(it) }.ifEmpty { null },
                )
            }
            val root = build(top)
            return SliceWalkResult(root, nodeCount, truncatedRows, duplicateRows)
        }

        /** Can run again after a foreign cancel: each step that is done stays done. */
        private fun visit(row: Row) {
            if (row.data == null) describe(row)
            if (row.duplicate) return
            row.truncation = limitOf(row)
            if (row.truncation == null) expand(row)
        }

        private fun describe(row: Row) {
            val node = row.node
            row.data = ReadAction.compute<DataFlowNode, Throwable> {
                node.update()
                node.calculateDupNode()
                SliceRows.describe(project, node)
            }
            val duplicate = node.duplicate
            row.duplicate = duplicate != null && duplicate !== node
        }

        private fun limitOf(row: Row): SliceTruncation? = when {
            limits.maxDepth != null && row.depth >= limits.maxDepth -> SliceTruncation.DEPTH
            nodeCount >= limits.maxNodes -> SliceTruncation.NODE_BUDGET
            timeOver() -> SliceTruncation.TIME
            else -> null
        }

        private fun timeOver(): Boolean {
            if (System.nanoTime() - deadline >= 0) timeUp.set(true)
            return timeUp.get()
        }

        private fun expand(row: Row) {
            // No outer read action: the read actions of the slicer yield to a write action.
            val children = row.node.children
            val sorted = ReadAction.compute<List<SliceNode>, Throwable> {
                children.sortedWith(SliceTreeBuilder.SLICE_NODE_COMPARATOR)
            }
            val room = limits.maxNodes - nodeCount
            for (child in sorted.take(room)) {
                val childRow = Row(child, row.depth + 1)
                row.children.add(childRow)
                queue.addLast(childRow)
            }
            nodeCount += minOf(room, sorted.size)
            if (sorted.size > room) row.truncation = SliceTruncation.NODE_BUDGET
        }

        /**
         * Runs [action] again after a cancel that is not ours (a write action, or a read of the
         * impatient reader while a write action waits) and after [IndexNotReadyException]. Our
         * cancel (the time budget, the coroutine) ends the waits and goes to the caller.
         *
         * A write action during a search does not come here: the non-blocking read action of
         * `SliceUsage.processChildren` runs the search again. An [IndexNotReadyException] of a
         * query executor does not come here either: `ExecutorsQuery.processResults` skips that
         * executor, and the children are incomplete with no signal.
         *
         * The [IndexNotReadyException] branch has no test: a search in dumb mode does not throw it
         * (see the index note of `DataFlowTool.doExecute`), and no other step of a row is known
         * to throw it.
         */
        private fun <T> retrying(action: () -> T): T {
            while (true) {
                try {
                    return action()
                } catch (e: ProcessCanceledException) {
                    if (indicator.isCanceled) throw e
                    // Deprecated for code with no read action; this cancel comes from a read action.
                    @Suppress("DEPRECATION")
                    ProgressIndicatorUtils.yieldToPendingWriteActions(indicator)
                } catch (e: IndexNotReadyException) {
                    waitForSmartMode()
                }
            }
        }

        private fun waitForSmartMode() {
            do {
                ProgressIndicatorUtils.awaitWithCheckCanceled(DUMB_MODE_POLL_MS)
            } while (DumbService.isDumb(project))
        }
    }
}
