package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.tools.models.CallElement
import com.github.vcth4nh.idesense.tools.models.CallHierarchyResult
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CallHierarchyDiamondTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("demo/Callers.java", """
            package demo;
            class Callers {
                void leaf() {}
                void bottom() { leaf(); }
                void left() { bottom(); }
                void right() { bottom(); }
                void shared() { left(); right(); }
                void top() { shared(); }
                void entry() { top(); }
            }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    fun testCallersExpandTheSharedMethodInBothBranches() {
        assertEquals(
            listOf("left/shared/top/entry", "right/shared/top/entry"),
            pathsFrom("bottom", "callers")
        )
    }

    fun testCalleesExpandTheSharedMethodInBothBranches() {
        assertEquals(
            listOf("left/bottom/leaf", "right/bottom/leaf"),
            pathsFrom("shared", "callees")
        )
    }

    private fun pathsFrom(method: String, direction: String): List<String> = runBlocking {
        val result = CallHierarchyTool().execute(project, buildJsonObject {
            put("symbol", "demo.Callers#$method")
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
        val method = requireNotNull(node.qualifiedName).substringAfterLast('#')
        val branches = node.children ?: return listOf(method)
        return branches.flatMap(::paths).map { "$method/$it" }
    }
}
