package com.github.vcth4nh.idesense.tools.navigation.dataflow

import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.DataFlowNode
import com.intellij.analysis.AnalysisScope
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.slicer.SliceAnalysisParams
import com.intellij.slicer.SliceLanguageSupportProvider
import com.intellij.slicer.SliceUsage
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.usages.TextChunk
import com.intellij.util.Processor
import com.intellij.util.QueryExecutor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/**
 * Platform tests of the breadth-first walk of the slicer tree. The expected trees come from the
 * IDE's own test data at tag idea/263.7307.200, `java/java-tests/testData/codeInsight/slice/`: the
 * `<flownN>` markers are removed, and their positions are the expected rows (`line:column`).
 */
class SliceTreeWalkerTest : BasePlatformTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    // backward/Simple.java: <caret> on `i` of `return i+""`; flown1 = parameter `i`, flown11 = `1` of foo(1).
    fun testBackwardSimpleMatchesIdeTestData() {
        val result = walk(rootUsage("Simple.java", BACKWARD_SIMPLE, dataFlowToThis = true))

        assertEquals(
            """
            8:12
              7:26
                4:13
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(3, result.nodeCount)
        assertEquals(emptyMap<SliceTruncation, Int>(), result.truncatedRows)
        assertEquals(0, result.duplicateRows)

        // The rows of describe: the row text without the line number, and the bold part.
        val parameter = result.root.children!!.single()
        val literal = parameter.children!!.single()
        assertEquals("Simple.java", result.root.file)
        assertEquals("return i+\"\"; in WW.foo(int)", result.root.text)
        assertEquals("i", result.root.expression)
        assertEquals("private String foo(int i) { in WW.foo(int)", parameter.text)
        assertEquals("i", parameter.expression)
        assertEquals("ddd = foo(1); in WW", literal.text)
        assertEquals("1", literal.expression)
        // The tooltip of the rows: a plain Java usage has none (UsageInfo.getTooltipText returns
        // null, and JavaSliceUsage does not override it), so a plain row has no remark.
        assertEquals(listOf(null, null, null), listOf(result.root.remark, parameter.remark, literal.remark))
    }

    // backward/InterMethod.java. The IDE test (depth first, no duplicate map) gives the children to
    // both copies of `g` in `foo(g)` (flown12 and flown1111). Breadth first, the copy at depth 2
    // (flown12) holds the children, and the copy at depth 4 (flown1111) is the duplicate.
    fun testBackwardInterMethodBreadthFirstDuplicate() {
        val result = walk(rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true))

        assertEquals(
            """
            18:16
              17:20
                17:24
                  16:21
                    13:11
                22:16
                  21:31
                    17:24 duplicate
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(8, result.nodeCount)
        assertEquals(1, result.duplicateRows)
        assertEquals(emptyMap<SliceTruncation, Int>(), result.truncatedRows)
    }

    // InterMethod with foo above x: the sort order of the window puts `i` of `return i` (line 17)
    // before `g` of `foo(g)` (line 21). A depth-first walk in that order would reach the copy of
    // `g` at depth 4 first and give it the children; breadth first, the copy at depth 2 has them.
    fun testBreadthFirstGivesTheChildrenToTheShallowCopy() {
        val result = walk(rootUsage("InterMethod.java", INTER_METHOD_FOO_FIRST, dataFlowToThis = true))

        assertEquals(
            """
            22:16
              21:20
                17:16
                  16:31
                    21:24 duplicate
                21:24
                  20:21
                    13:11
            """.trimIndent(),
            render(result.root)
        )
    }

    // forward/Simple.java: the chain of the six <flown1…> markers.
    fun testForwardSimpleMatchesIdeTestData() {
        val usage = rootUsage("Simple.java", FORWARD_SIMPLE, dataFlowToThis = false, showInstanceDereferences = false)
        val result = walk(usage)

        assertEquals(
            """
            8:13
              14:16
                25:24
                  27:20
                    27:14
                      28:15
                        2:10
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(7, result.nodeCount)
    }

    // A forward row on a dereference has the tooltip of the IDE (JavaSliceDereferenceUsage).
    fun testRemarkIsTheTooltipOfADereferenceRow() {
        val usage = rootUsage("Deref.java", DEREFERENCE, dataFlowToThis = false, showInstanceDereferences = true)
        val result = walk(usage)

        assertNull(result.root.remark)
        assertEquals("Variable dereferenced", result.root.children!!.single().remark)
    }

    fun testDepthLimitMarksRowsTruncated() {
        val usage = rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true)
        val result = walk(usage, UNLIMITED.copy(maxDepth = 2))

        assertEquals(
            """
            18:16
              17:20
                17:24 truncated
                22:16 truncated
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(4, result.nodeCount)
        assertEquals(mapOf(SliceTruncation.DEPTH to 2), result.truncatedRows)
    }

    // The root has five children; the budget of three rows takes the root and the first two. The
    // two children are rows with children that are not computed.
    fun testNodeBudgetMarksParentAndQueuedRows() {
        val usage = rootUsage("Calls.java", FIVE_CALLS, dataFlowToThis = true)
        val result = walk(usage, UNLIMITED.copy(maxNodes = 3))

        assertEquals(
            """
            2:16 truncated
              6:11 truncated
              7:11 truncated
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(3, result.nodeCount)
        assertTrue(result.truncatedRows.toString(), result.truncatedRows.getValue(SliceTruncation.NODE_BUDGET) >= 1)
    }

    fun testTimeBudgetZeroTruncatesAtOnce() {
        val usage = rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true)
        val result = walk(usage, UNLIMITED.copy(timeBudgetMs = 0))

        assertEquals("18:16 truncated", render(result.root))
        assertEquals(1, result.nodeCount)
        assertEquals(mapOf(SliceTruncation.TIME to 1), result.truncatedRows)
    }

    // The time budget ends while a reference search holds: the walk gives the rows that it has,
    // and the current row and the queued rows are marked. The first walk of a test run loads the
    // slicer classes; a walk before the hold keeps that time out of the budget.
    fun testTimeBudgetStopsAHeldSearch() {
        walk(rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true))
        val usage = rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true)
        val hold = holdReferenceSearches()

        val result = walk(usage, UNLIMITED.copy(timeBudgetMs = 2_000))

        // Only the cancel of the time budget ends the hold before HOLD_LIMIT_MS.
        assertTrue("The time budget did not stop the held search", hold.interrupted)
        assertEquals(setOf(SliceTruncation.TIME), result.truncatedRows.keys)
        assertTrue(render(result.root), result.truncatedRows.getValue(SliceTruncation.TIME) >= 1)
        assertTrue(render(result.root), rows(result.root).filter { it.truncated }.all { it.children == null })
    }

    // A write action interrupts the reference search of the walk. The walk holds no read action
    // across the children, so the write action runs at once, and the non-blocking read action of
    // SliceUsage.processChildren runs the search again: the tree is the same as with no write
    // action. (With a read action across the children, the write action waits for the hold.)
    fun testWalkRetriesAfterWriteAction() {
        val undisturbed = walk(rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true))
        val usage = rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true)
        val other = FileDocumentManager.getInstance().getDocument(myFixture.addFileToProject("Other.txt", "x").virtualFile)!!
        val hold = holdReferenceSearches()

        val future = ApplicationManager.getApplication().executeOnPooledThread<SliceWalkResult> { walk(usage) }
        PlatformTestUtil.waitWithEventsDispatching("The walk did not reach a reference search", { hold.reached.count == 0L }, 30)
        WriteCommandAction.runWriteCommandAction(project) { other.insertString(0, "y") }
        PlatformTestUtil.waitWithEventsDispatching("The walk did not end", { future.isDone }, 30)

        assertTrue("The write action did not interrupt the search", hold.interrupted)
        assertEquals(render(undisturbed.root), render(future.get().root))
        assertEquals(undisturbed, future.get())
    }

    // A cancel that is not the walk's own escapes the search (as the cancel of a read of the
    // impatient reader while a write action waits): the walk computes the children again.
    fun testWalkRetriesAfterAForeignCancel() {
        val undisturbed = walk(rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true))
        val usage = rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true)
        val thrown = failFirstReferenceSearch { ProcessCanceledException() }

        val result = walkOnPooledThread(usage)

        assertTrue("The search did not throw", thrown.get())
        assertEquals(undisturbed, result)
    }

    fun testCancellationStopsTheWalk() {
        val usage = rootUsage("InterMethod.java", BACKWARD_INTER_METHOD, dataFlowToThis = true)
        val hold = holdReferenceSearches()

        // runBlocking owns the walk: when an assertion fails, it cancels the walk and waits for its end,
        // so the walk cannot run on into the next test.
        runBlocking {
            val walk = async(Dispatchers.Default) { SliceTreeWalker.walk(project, usage, UNLIMITED) }
            PlatformTestUtil.waitWithEventsDispatching("The walk did not reach a reference search", { hold.reached.count == 0L }, 30)
            walk.cancel()
            PlatformTestUtil.waitWithEventsDispatching("The walk did not stop after the cancel", { walk.isCompleted }, 20)

            val error = runCatching { walk.await() }.exceptionOrNull()
            assertTrue("Expected a CancellationException, got $error", error is CancellationException)
        }
        assertTrue("The cancel did not reach the held search", hold.interrupted)
    }

    // A CancellationException that is not a ProcessCanceledException goes on to the caller.
    fun testACancellationExceptionOfARowGoesOn() {
        val error = runCatching { walk(scriptedTree(failure = Failure(row = "b", step = Step.CANCELLED))) }.exceptionOrNull()
        assertTrue("Expected a CancellationException, got $error", error is CancellationException)
    }

    // The search for the children of one row throws: that row gets truncated=true, and the walk
    // gives the other rows and their children.
    fun testARowWhoseChildrenFailKeepsTheOtherRows() {
        val result = walk(scriptedTree(failure = Failure(row = "b", step = Step.CHILDREN)))

        assertEquals(
            """
            2:13
              3:13
                6:13
              4:13 truncated
              5:13
                7:13
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(6, result.nodeCount)
        assertEquals(mapOf("FAILED" to 1), result.truncatedRows.mapKeys { it.key.name })
    }

    // The row text of one row throws: that row keeps its position and expression, with no text,
    // and gets truncated=true; the walk gives the other rows.
    fun testARowWhoseTextFailsKeepsItsPositionAndTheOtherRows() {
        val result = walk(scriptedTree(failure = Failure(row = "c", step = Step.TEXT)))

        assertEquals(
            """
            2:13
              3:13
                6:13
              4:13
              5:13 truncated
            """.trimIndent(),
            render(result.root)
        )
        val failed = result.root.children!![2]
        assertEquals(listOf("", "3"), listOf(failed.text, failed.expression))
        assertEquals(mapOf("FAILED" to 1), result.truncatedRows.mapKeys { it.key.name })
    }

    // A usage in a file with no document (a file of PsiFileFactory): UsageInfo2UsageAdapter.computeText
    // gives the element text as chunk 0 (no line number), and JavaSliceUsage.computeText adds
    // FontUtil.spaceAndThinSpace and the location after it. The row text keeps the element text.
    fun testRowTextOfAUsageWithNoDocumentKeepsTheElementText() {
        val file = PsiFileFactory.getInstance(project).createFileFromText(
            "NoDocument.java", JavaFileType.INSTANCE, BACKWARD_INTER_METHOD.replace("<caret>", "")
        )
        val atCaret = file.findElementAt(BACKWARD_INTER_METHOD.indexOf("<caret>"))!!
        val usage = rootUsageOf(atCaret, dataFlowToThis = true)

        val result = walk(usage, UNLIMITED.copy(maxDepth = 0))

        assertEquals(listOf(0, 0), listOf(result.root.line, result.root.column))
        assertEquals("d in WW.x(String)", result.root.text)
        assertEquals("d", result.root.expression)
    }

    private fun rootUsage(
        fileName: String,
        text: String,
        dataFlowToThis: Boolean,
        showInstanceDereferences: Boolean = true,
    ): SliceUsage {
        myFixture.configureByText(fileName, text)
        return rootUsageOf(myFixture.file.findElementAt(myFixture.caretOffset)!!, dataFlowToThis, showInstanceDereferences)
    }

    private fun rootUsageOf(atCaret: PsiElement, dataFlowToThis: Boolean, showInstanceDereferences: Boolean = true): SliceUsage {
        val provider = SLICE_PROVIDERS.forLanguage(atCaret.language)!!
        val element = provider.getExpressionAtCaret(atCaret, dataFlowToThis)!!
        val params = SliceAnalysisParams().apply {
            scope = AnalysisScope(project)
            this.dataFlowToThis = dataFlowToThis
            this.showInstanceDereferences = showInstanceDereferences
        }
        return provider.createRootUsage(element, params)
    }

    private fun walk(usage: SliceUsage, limits: SliceWalkLimits = UNLIMITED): SliceWalkResult =
        runBlocking { SliceTreeWalker.walk(project, usage, limits) }

    /** A walk off the EDT, while the EDT runs its events (the walk can wait for a write action there). */
    private fun walkOnPooledThread(usage: SliceUsage): SliceWalkResult {
        val future = ApplicationManager.getApplication().executeOnPooledThread<SliceWalkResult> { walk(usage) }
        PlatformTestUtil.waitWithEventsDispatching("The walk did not end", { future.isDone }, 30)
        return future.get()
    }

    /** One line for each row, `line:column` and the marks, indented by the depth. */
    private fun render(node: DataFlowNode, indent: String = ""): String = buildString {
        append(indent).append("${node.line}:${node.column}")
        if (node.duplicate) append(" duplicate")
        if (node.truncated) append(" truncated")
        node.children?.forEach { append('\n').append(render(it, "$indent  ")) }
    }

    private fun rows(node: DataFlowNode): List<DataFlowNode> = listOf(node) + node.children.orEmpty().flatMap(::rows)

    private enum class Step { TEXT, CHILDREN, CANCELLED }

    /** The step of the row with the name [row] that throws. */
    private class Failure(val row: String, val step: Step)

    /**
     * The tree of the fields of [SCRIPTED] with no provider search: `r` has the children `a`, `b`
     * and `c`, `a` has `d`, `c` has `e`. Each row is the literal of its field, at column 13.
     */
    private fun scriptedTree(failure: Failure): SliceUsage {
        val file = myFixture.configureByText("Scripted.java", SCRIPTED) as PsiJavaFile
        val literals: Map<String, PsiElement> = file.classes.single().fields.associate { it.name to it.initializer!! }
        val children = mapOf("r" to listOf("a", "b", "c"), "a" to listOf("d"), "c" to listOf("e"))
            .map { (parent, names) -> literals.getValue(parent) to names.map { literals.getValue(it) } }
            .toMap()
        val params = SliceAnalysisParams().apply { scope = AnalysisScope(project) }
        val failing = literals.getValue(failure.row)
        return ScriptedUsage(literals.getValue("r"), params, ScriptedUsage.Script(children, failing, failure.step))
    }

    /**
     * A usage whose children come from a script, not from a search of a provider. The step
     * [Script.step] of the element [Script.failing] throws an [IllegalStateException].
     */
    private class ScriptedUsage : SliceUsage {
        class Script(val children: Map<PsiElement, List<PsiElement>>, val failing: PsiElement, val step: Step)

        private val target: PsiElement
        private val script: Script

        constructor(element: PsiElement, params: SliceAnalysisParams, script: Script) : super(element, params) {
            target = element
            this.script = script
        }

        constructor(element: PsiElement, parent: ScriptedUsage) : super(element, parent) {
            target = element
            script = parent.script
        }

        override fun computeText(): Array<TextChunk> {
            if (target === script.failing && script.step == Step.TEXT) throw IllegalStateException("The test row text fails")
            return super.computeText()
        }

        override fun processChildren(processor: Processor<in SliceUsage>) {
            if (target === script.failing && script.step == Step.CHILDREN) throw IllegalStateException("The test search fails")
            if (target === script.failing && script.step == Step.CANCELLED) throw java.util.concurrent.CancellationException("The test search is cancelled")
            val children = ReadAction.compute<List<SliceUsage>, Throwable> {
                script.children[target].orEmpty().map { ScriptedUsage(it, this) }
            }
            children.forEach { processor.process(it) }
        }

        override fun processUsagesFlownFromThe(element: PsiElement, uniqueProcessor: Processor<in SliceUsage>) = Unit

        override fun processUsagesFlownDownTo(element: PsiElement, uniqueProcessor: Processor<in SliceUsage>) = Unit

        override fun copy(): SliceUsage = this
    }

    /**
     * Holds the first reference search of the walk inside its read action until a cancel reaches
     * it, at most [HOLD_LIMIT_MS].
     */
    private class SearchHold {
        val reached = CountDownLatch(1)

        @Volatile
        var interrupted = false
        private val armed = AtomicBoolean(true)

        fun onSearch() {
            if (!armed.compareAndSet(true, false)) return
            reached.countDown()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HOLD_LIMIT_MS)
            try {
                while (System.nanoTime() < deadline) {
                    ProgressManager.checkCanceled()
                    Thread.sleep(5)
                }
            } catch (e: ProcessCanceledException) {
                interrupted = true
                throw e
            }
        }
    }

    private fun holdReferenceSearches(): SearchHold = SearchHold().also { hold -> onReferenceSearch(hold::onSearch) }

    /** Throws [error] from the first reference search of the walk; the value is true after the throw. */
    private fun failFirstReferenceSearch(error: () -> RuntimeException): AtomicBoolean {
        val thrown = AtomicBoolean()
        onReferenceSearch { if (thrown.compareAndSet(false, true)) throw error() }
        return thrown
    }

    /** The Java slicer finds the callers of a method with [MethodReferencesSearch]; other searches go to [ReferencesSearch]. */
    private fun onReferenceSearch(action: () -> Unit) {
        ReferencesSearch.EP_NAME.point.registerExtension(
            QueryExecutor { _, _ -> action(); true },
            LoadingOrder.FIRST,
            testRootDisposable
        )
        MethodReferencesSearch.EP_NAME.point.registerExtension(
            QueryExecutor { _, _ -> action(); true },
            LoadingOrder.FIRST,
            testRootDisposable
        )
    }

    private companion object {
        const val HOLD_LIMIT_MS = 30_000L

        val UNLIMITED = SliceWalkLimits(maxNodes = 1_000, maxDepth = null, timeBudgetMs = 60_000)

        val SLICE_PROVIDERS = LanguageExtension<SliceLanguageSupportProvider>("com.intellij.lang.sliceProvider")

        val BACKWARD_SIMPLE = """
            class WW {
            {
              String ddd;
              ddd = foo(1);
            }

              private String foo(int i) {
                return <caret>i+"";
              }

            }
        """.trimIndent()

        val BACKWARD_INTER_METHOD = """
            class WW {
                void f(String ddd) {
                    if (hashCode() == 0)
                        ddd = "dd";
                    foo(ddd);
                }

                {
                    f("xxx");
                }

                {
                    x("zzz");
                }

                String x(String g) {
                    String d = foo(g);
                    return <caret>d;
                }

                private String foo(String i) {
                    return i;
                }
            }
        """.trimIndent()

        val INTER_METHOD_FOO_FIRST = """
            class WW {
                void f(String ddd) {
                    if (hashCode() == 0)
                        ddd = "dd";
                    foo(ddd);
                }

                {
                    f("xxx");
                }

                {
                    x("zzz");
                }

                private String foo(String i) {
                    return i;
                }

                String x(String g) {
                    String d = foo(g);
                    return <caret>d;
                }
            }
        """.trimIndent()

        val FORWARD_SIMPLE = """
            class T2 {
                 int fff;

                 {
             //        f(fff);
                 }

             void f(int <caret>i2) {
                 int i = -1;
                 i = 0;
                 try {           //
                     i = 1;
                     if (i2 == 0) {
                         p(i2);//
                     }
                 }
                 catch (Exception e) {

                 }
                 finally {
                     i = 9;
                 }
             }

                 public void p(int i) {//
             //        fff = i;
                     int ddd = i;
                     fff =ddd;
                 }
             }
        """.trimIndent()

        val DEREFERENCE = """
            class Deref {
                int f(String <caret>s) {
                    return s.length();
                }
            }
        """.trimIndent()

        val SCRIPTED = """
            class Scripted {
                int r = 0;
                int a = 1;
                int b = 2;
                int c = 3;
                int d = 4;
                int e = 5;
            }
        """.trimIndent()

        val FIVE_CALLS = """
            class Calls {
                void f(int <caret>a) {
                }

                void g() {
                    f(1);
                    f(2);
                    f(3);
                    f(4);
                    f(5);
                }
            }
        """.trimIndent()
    }
}
