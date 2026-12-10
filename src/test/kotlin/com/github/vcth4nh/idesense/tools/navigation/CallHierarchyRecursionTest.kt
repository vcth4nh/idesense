package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.CallElement
import com.github.vcth4nh.idesense.tools.models.CallHierarchyResult
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A recursion stops at the first repeat: a node whose method is already on its own path from the
 * root gets no children. The Java provider stops there by itself; the Kotlin provider does not.
 */
class CallHierarchyRecursionTest : BasePlatformTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("demo/Loops.java", """
            package demo;
            class Loops {
                void loop(int n) { if (n > 0) loop(n - 1); }
                void start() { loop(3); }
                void ping(int n) { if (n > 0) pong(n - 1); }
                void pong(int n) { if (n > 0) ping(n - 1); }
                void kick() { ping(3); }
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/Recursion.kt", """
            package demo
            fun kRecur(n: Int) { if (n > 0) kRecur(n - 1) }
            fun kStart() { kRecur(3) }
            fun kPing(n: Int) { if (n > 0) kPong(n - 1) }
            fun kPong(n: Int) { if (n > 0) kPing(n - 1) }
            fun kKick() { kPing(3) }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    fun testJavaSelfCallStopsAtTheFirstRepeat() {
        assertEquals(listOf("loop", "start"), pathsFrom("demo.Loops#loop", "callers"))
        assertEquals(listOf("loop"), pathsFrom("demo.Loops#loop", "callees"))
    }

    fun testJavaMutualRecursionStopsAtTheFirstRepeat() {
        assertEquals(listOf("kick", "pong/ping"), pathsFrom("demo.Loops#ping", "callers"))
        // The Java callees tree leaves out a callee that is already above the expanded node
        // (`CalleeMethodsTreeStructure` calls `JavaCallReferenceProcessor.isRecursiveNode`).
        assertEquals(listOf("pong"), pathsFrom("demo.Loops#ping", "callees"))
    }

    fun testKotlinSelfCallStopsAtTheFirstRepeat() {
        assertEquals(listOf("kRecur", "kStart"), pathsFrom("kRecur", "callers"))
        assertEquals(listOf("kRecur"), pathsFrom("kRecur", "callees"))
    }

    fun testKotlinMutualRecursionStopsAtTheFirstRepeat() {
        assertEquals(listOf("kKick", "kPong/kPing"), pathsFrom("kPing", "callers"))
        assertEquals(listOf("kPong/kPing"), pathsFrom("kPing", "callees"))
    }

    /** Each path from a top node of `calls` to a node with `children: null`, sorted. */
    private fun pathsFrom(symbol: String, direction: String): List<String> = runBlocking {
        val result = CallHierarchyTool().execute(project, buildJsonObject {
            put("symbol", symbol)
            put("direction", direction)
            put("maxDepth", 6)
        })
        val text = (result.content.single() as ContentBlock.Text).text
        assertFalse(text, result.isError)
        val hierarchy = Json.decodeFromString<CallHierarchyResult>(text)
        assertFalse(text, hierarchy.truncated)
        hierarchy.calls.flatMap(::paths).sorted()
    }

    private fun paths(node: CallElement): List<String> {
        val method = node.name.substringBefore('(').substringAfterLast('.').trim()
        val branches = node.children ?: return listOf(method)
        return branches.flatMap(::paths).map { "$method/$it" }
    }
}
