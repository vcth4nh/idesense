package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.handlers.PopupSearchLock
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.registerOrReplaceServiceInstance
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.runBlocking

// A position or a file that the request cannot use is a reason to retry, not a plugin bug.
class NovaBackendTest : BasePlatformTestCase() {
    fun testPositionAfterTheEndOfTheFileGivesToolError() {
        val file = myFixture.addFileToProject("short.cpp", "int x;\n").virtualFile
        assertToolError("The source position has changed.", file, offset = 100)
    }

    fun testFileWithNoTextGivesToolError() {
        val folder = myFixture.tempDirFixture.findOrCreateDir("folder")
        assertToolError("Could not read the text of folder.", folder, offset = 0)
    }

    // While CLion loads the C/C++ symbols, a usage search by position gave a part of the usages as a normal result.
    fun testRequestGivesIndexNotReadyWhileTheEngineLoads() {
        val file = myFixture.addFileToProject("loading.cpp", "int x;\n").virtualFile
        val engine = LoadingEngine()
        project.registerOrReplaceServiceInstance(PopupSearchLock::class.java, engine, testRootDisposable)
        AbstractMcpTool.searchEngineWaitLimitMs = TEST_WAIT_LIMIT_MS
        try {
            val start = System.nanoTime()
            // Off the EDT, as in a tool call: the backend call runs on the EDT.
            val future = ApplicationManager.getApplication().executeOnPooledThread<Throwable?> {
                runCatching { runBlocking { NovaBackend.request(project, "definition", file, offset = 0) } }.exceptionOrNull()
            }
            PlatformTestUtil.waitWithEventsDispatching("The request did not end", { future.isDone }, 60)
            val error = future.get(1, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

            assertTrue("Expected IndexNotReadyException, got $error", error is IndexNotReadyException)
            assertEquals(engine.engineNotReadyMessage(AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS / 1000), error!!.message)
            assertTrue("The request ended after $elapsedMs ms, before the limit", elapsedMs >= TEST_WAIT_LIMIT_MS - TOLERANCE_MS)
            assertTrue("The engine was asked again during the wait", engine.reads > 1)
        } finally {
            AbstractMcpTool.searchEngineWaitLimitMs = AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS
        }
    }

    fun testRequestTimeBudgetIsBelowTheDefaultRequestLimitOfClaudeCode() {
        val requestLimitMs = 60_000L

        assertTrue(
            "The request budget ${NovaBackend.REQUEST_TIME_BUDGET_MS} ms must be at least 10 s below $requestLimitMs ms",
            NovaBackend.REQUEST_TIME_BUDGET_MS <= requestLimitMs - 10_000L,
        )
        assertTrue(
            "The wait for the engine (${AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS} ms) must end inside the request budget",
            AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS < NovaBackend.REQUEST_TIME_BUDGET_MS,
        )
    }

    private fun assertToolError(expected: String, file: VirtualFile, offset: Int) {
        val error = runCatching { runBlocking { NovaBackend.request(project, "definition", file, offset) } }.exceptionOrNull()
        assertTrue("Expected ToolAnalysisException, got $error", error is ToolAnalysisException)
        assertEquals(expected, error!!.message)
    }

    private class LoadingEngine : PopupSearchLock {
        @Volatile
        var reads = 0
        override val lock: Lock = ReentrantLock()
        override val engineReady: Boolean
            get() {
                reads++
                return false
            }

        override fun engineNotReadyMessage(waitSeconds: Long) = "The fake engine still loads ($waitSeconds s)."
    }

    private companion object {
        const val TEST_WAIT_LIMIT_MS = 400L
        const val TOLERANCE_MS = 50L
    }
}
