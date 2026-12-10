package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.navigation.CallHierarchyTool
import com.github.vcth4nh.idesense.tools.navigation.DataFlowTool
import com.github.vcth4nh.idesense.tools.navigation.FindUsagesTool
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class SymbolAnchorOverloadTest : BasePlatformTestCase() {

    fun testToolHelpShowsTheJavaMemberNameThatCanBePassedBackAsASymbol() {
        val explain = ExplainSymbolTool()
        for (tool in listOf(FindUsagesTool(), CallHierarchyTool(), explain)) {
            val schema = tool.inputSchema.getValue("properties").jsonObject.getValue("symbol").jsonObject
            val description = schema.getValue("description").jsonPrimitive.content
            assertTrue("${tool.name}: $description", "demo.UserService#authenticate" in description)
        }
        assertTrue(explain.description, "demo.UserService#authenticate" in explain.description)
    }

    fun testUnmatchedJavaSignaturePointsToTheNameThatListsTheOverloads() = runBlocking {
        myFixture.addFileToProject("demo/Format.java", """
            package demo;
            class Token<T> {}
            class Format {
                int render(Token<Format> token, int index) { return index; }
                int render(int index) { return index; }
            }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val method = "demo.Format#render"
        val badSignature = "$method(demo.Token,int)"
        val tools = listOf(FindUsagesTool(), CallHierarchyTool(), DataFlowTool(), ExplainSymbolTool())
        for (tool in tools) {
            val args = buildJsonObject {
                put("symbol", badSignature)
                when (tool) {
                    is CallHierarchyTool -> put("direction", "callers")
                    is DataFlowTool -> put("direction", "to_here")
                    else -> Unit
                }
            }
            val result = tool.execute(project, args)
            val body = Json.parseToJsonElement((result.content.single() as ContentBlock.Text).text).jsonObject
            assertTrue("${tool.name}: $body", result.isError)
            assertEquals("tool_error", body.getValue("error").jsonPrimitive.content)
            val message = body.getValue("message").jsonPrimitive.content
            assertTrue("${tool.name}: $message", "'$method'" in message && "qualifiedName" in message)
        }

        val candidates = ExplainSymbolTool().execute(project, buildJsonObject { put("symbol", method) })
        val body = Json.parseToJsonElement((candidates.content.single() as ContentBlock.Text).text).jsonObject
        val ambiguous = body.getValue("message").jsonPrimitive.content
        assertTrue(ambiguous, ambiguous.endsWith("Pass the qualifiedName of one candidate, or its file/line/column position."))
        val names = body.getValue("candidates").jsonArray.map { it.jsonObject.getValue("qualifiedName").jsonPrimitive.content }
        val expected = "$method(demo.Token<demo.Format>, int)"
        assertEquals(setOf(expected, "$method(int)"), names.toSet())

        val chosen = names.single { it == expected }
        val retry = ExplainSymbolTool().execute(project, buildJsonObject { put("symbol", chosen) })
        val explanation = Json.parseToJsonElement((retry.content.single() as ContentBlock.Text).text).jsonObject
        assertFalse(explanation.toString(), retry.isError)
        assertEquals(chosen, explanation.getValue("symbol").jsonObject.getValue("qualifiedName").jsonPrimitive.content)
    }
}
