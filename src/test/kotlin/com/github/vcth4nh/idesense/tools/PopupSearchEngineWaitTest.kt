package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
import com.github.vcth4nh.idesense.handlers.PopupSearchLock
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.models.FindSymbolResult
import com.github.vcth4nh.idesense.tools.navigation.FindClassTool
import com.github.vcth4nh.idesense.tools.navigation.FindSymbolTool
import com.github.vcth4nh.idesense.tools.navigation.FindUsagesTool
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.registerServiceInstance
import com.intellij.testFramework.unregisterService
import java.util.EnumSet
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Platform tests for the wait of a popup search for the engine of its items. In CLion Nova the
 * C/C++ symbols load after the end of dumb mode, and a search before the end gave an empty or a
 * partial list as a normal result. A fake engine stands in for the C/C++ symbol cache.
 */
class PopupSearchEngineWaitTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private val engine = FakeEngine()

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("demo/Greeter.java", "package demo;\n\npublic class Greeter {\n    public void greet() {}\n}\n")
        myFixture.addFileToProject("demo/Caller.java", "package demo;\n\npublic class Caller {\n    void run() { new Greeter().greet(); }\n}\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        // The light project outlives the test, and registerOrReplaceServiceInstance unregisters a
        // component, not a service, so tearDown unregisters the service.
        project.registerServiceInstance(PopupSearchLock::class.java, engine)
        AbstractMcpTool.searchEngineWaitLimitMs = TEST_WAIT_LIMIT_MS
    }

    override fun tearDown() {
        try {
            AbstractMcpTool.searchEngineWaitLimitMs = AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS
            project.unregisterService(PopupSearchLock::class.java)
        } finally {
            super.tearDown()
        }
    }

    fun testReadyEngineGivesTheResultWithNoWait() {
        engine.ready.set(true)

        val call = callOffTheEdt { FindSymbolTool().execute(project, symbolQuery("Greeter")) }

        assertEquals(listOf("demo.Greeter"), symbols(call.outcome.getOrThrow()))
        assertTrue("A ready engine adds no wait: ${call.elapsedMs} ms", call.elapsedMs < TEST_WAIT_LIMIT_MS)
        assertEquals("Errors logged during the call", emptyList<String>(), call.errors)
    }

    fun testSymbolSearchGivesIndexNotReadyWhileTheEngineLoads() {
        assertNotReadyAfterTheLimit { FindSymbolTool().execute(project, symbolQuery("Greeter")) }
    }

    fun testClassSearchGivesIndexNotReadyWhileTheEngineLoads() {
        assertNotReadyAfterTheLimit { FindClassTool().execute(project, symbolQuery("Greeter")) }
    }

    // ide_find_usages has no dumb mode check at its start, so its read action is no smart read.
    fun testSymbolAnchorGivesIndexNotReadyWhileTheEngineLoads() {
        assertNotReadyAfterTheLimit { FindUsagesTool().execute(project, buildJsonObject { put("symbol", "greet") }) }
    }

    fun testSymbolSearchWaitsForTheEngineAndGivesTheFullResult() {
        AbstractMcpTool.searchEngineWaitLimitMs = LONG_WAIT_LIMIT_MS
        val timer = AppTimer(READY_AFTER_MS) { engine.ready.set(true) }

        val call = callOffTheEdt { FindSymbolTool().execute(project, symbolQuery("Greeter")) }
        timer.join()

        assertEquals(listOf("demo.Greeter"), symbols(call.outcome.getOrThrow()))
        assertTrue("The call waited for the engine: ${call.elapsedMs} ms", call.elapsedMs >= READY_AFTER_MS - TOLERANCE_MS)
        assertTrue("The engine was asked again during the wait", engine.reads.get() > 1)
        assertEquals("Errors logged during the call", emptyList<String>(), call.errors)
    }

    private fun assertNotReadyAfterTheLimit(tool: suspend () -> ToolCallResult) {
        val call = callOffTheEdt(tool)

        val error = call.outcome.exceptionOrNull()
        assertTrue("Expected index_not_ready, got ${call.outcome}", error is IndexNotReadyException)
        assertEquals(engine.engineNotReadyMessage(AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS / 1000), error!!.message)
        assertTrue("The call ended after ${call.elapsedMs} ms, before the limit", call.elapsedMs >= TEST_WAIT_LIMIT_MS - TOLERANCE_MS)
        assertEquals("Errors logged during the call", emptyList<String>(), call.errors)
    }

    /** The tools wait off the EDT; a call on the EDT would hold the test thread. */
    private fun callOffTheEdt(tool: suspend () -> ToolCallResult): Call {
        val errors = ConcurrentLinkedQueue<String>()
        var outcome: Result<ToolCallResult>? = null
        val start = System.nanoTime()
        LoggedErrorProcessor.executeWith<Throwable>(collectInto(errors)) {
            val future = ApplicationManager.getApplication().executeOnPooledThread<Result<ToolCallResult>> {
                runCatching { runBlocking { tool() } }
            }
            com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("The call did not end", { future.isDone }, 60)
            outcome = future.get(1, TimeUnit.SECONDS)
        }
        return Call(outcome!!, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), errors.toList())
    }

    private fun collectInto(errors: MutableCollection<String>) = object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
            errors.add("$category: $message${t?.let { " ($it)" } ?: ""}")
            return EnumSet.of(Action.LOG)
        }
    }

    private fun symbolQuery(query: String): JsonObject = buildJsonObject { put("query", query) }

    private fun symbols(result: ToolCallResult): List<String?> {
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return json.decodeFromString<FindSymbolResult>(text).symbols.map { it.qualifiedName }
    }

    private data class Call(val outcome: Result<ToolCallResult>, val elapsedMs: Long, val errors: List<String>)

    /** Runs [action] on a pooled thread after [delayMs]. */
    private class AppTimer(delayMs: Long, action: () -> Unit) {
        private val future = ApplicationManager.getApplication().executeOnPooledThread {
            Thread.sleep(delayMs)
            action()
        }

        fun join() {
            future.get(10, TimeUnit.SECONDS)
        }
    }

    private class FakeEngine : PopupSearchLock {
        val ready = AtomicBoolean(false)
        val reads = AtomicInteger()
        override val lock: Lock = ReentrantLock()
        override val engineReady: Boolean
            get() {
                reads.incrementAndGet()
                return ready.get()
            }

        override fun engineNotReadyMessage(waitSeconds: Long) = "The fake engine still loads ($waitSeconds s)."
    }

    private companion object {
        const val TEST_WAIT_LIMIT_MS = 400L
        const val LONG_WAIT_LIMIT_MS = 20_000L
        const val READY_AFTER_MS = 500L
        const val TOLERANCE_MS = 50L
    }
}
