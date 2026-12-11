package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.TypeElement
import com.github.vcth4nh.idesense.tools.models.TypeHierarchyResult
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyTreeWalker
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The supertypes tree of ide_type_hierarchy gives each occurrence of a type its own supertypes, as
 * the Supertypes Hierarchy view of the IDE does (#451). A type that is already on its own path from
 * the root gets no supertypes, and the tree holds at most the node limit below the root. The
 * subtypes walk does not change: it expands each type one time.
 */
class TypeHierarchySharedSupertypeTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("demo/Shared.java", """
            package demo;
            interface SharedRoot {}
            interface SharedBase extends SharedRoot {}
            interface SharedLeft extends SharedBase {}
            interface SharedRight extends SharedBase {}
            class SharedBoth implements SharedLeft, SharedRight {}
            class SharedSub extends SharedBoth {}
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    // The Supertypes Hierarchy view of IntelliJ IDEA 2026.3 shows SharedRoot below each SharedBase.
    fun testEachOccurrenceOfASharedSupertypeHasItsOwnSupertypes() {
        val call = call("demo.SharedBoth", "supertypes")

        assertEquals(
            call.text,
            listOf("Object", "SharedLeft/SharedBase/SharedRoot", "SharedRight/SharedBase/SharedRoot"),
            call.result.supertypes.flatMap(::paths),
        )
        assertEquals(call.text, false, call.truncated)
    }

    fun testKotlinSharedSupertypeHasItsOwnSupertypesInEachBranch() {
        myFixture.addFileToProject("kdemo/Shared.kt", """
            package kdemo
            interface KSharedRoot
            interface KSharedBase : KSharedRoot
            interface KSharedLeft : KSharedBase
            interface KSharedRight : KSharedBase
            class KSharedBoth : KSharedLeft, KSharedRight
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val call = call("kdemo.KSharedBoth", "supertypes")
        val paths = call.result.supertypes.flatMap(::paths)

        assertTrue(call.text, "KSharedLeft/KSharedBase/KSharedRoot" in paths)
        assertTrue(call.text, "KSharedRight/KSharedBase/KSharedRoot" in paths)
    }

    // The IDE tree shows SharedBoth with its child SharedSub below SharedLeft and again below
    // SharedRight. The subtypes walk expands each type one time, so SharedSub is in the list one time.
    // The second SharedBoth is a node with no children, and the flat list holds it too. The order of
    // the branches changes from run to run, so the names are sorted.
    fun testSubtypesWalkExpandsASharedSubtypeOneTime() {
        val call = call("demo.SharedRoot", "subtypes")

        assertEquals(
            call.text,
            listOf("SharedBase", "SharedBoth", "SharedBoth", "SharedLeft", "SharedRight", "SharedSub"),
            call.result.subtypes.map(::nameOf).sorted(),
        )
    }

    // Code with an error can have a cycle of types. The Java supertypes tree of the platform gives the
    // cycle to the walk, and the walk stops at the first repeat on the path.
    fun testCycleOfTypesStopsAtTheFirstRepeat() {
        myFixture.addFileToProject("demo/Cycle.java", """
            package demo;
            interface CycleA extends CycleB {}
            interface CycleB extends CycleA {}
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val call = call("demo.CycleA", "supertypes")

        assertEquals(call.text, listOf("CycleB/CycleA"), call.result.supertypes.flatMap(::paths))
        assertEquals(call.text, false, call.truncated)
    }

    // Each level has two interfaces that both extend the two interfaces of the level above, so the
    // expanded tree doubles at each level: 1 + 2 + 4 + ... + 256 = 511 nodes below the root.
    fun testNodeLimitCutsTheSupertypesTree() {
        val levels = 8
        val source = buildString {
            appendLine("package demo;")
            appendLine("interface Lattice0a {}")
            appendLine("interface Lattice0b {}")
            for (level in 1 until levels) {
                for (side in listOf("a", "b")) {
                    appendLine("interface Lattice$level$side extends Lattice${level - 1}a, Lattice${level - 1}b {}")
                }
            }
            appendLine("class LatticeTop implements Lattice${levels - 1}a, Lattice${levels - 1}b {}")
        }
        myFixture.addFileToProject("demo/Lattice.java", source)
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val call = call("demo.LatticeTop", "supertypes")

        assertEquals(call.text, true, call.truncated)
        assertEquals(call.text, HierarchyTreeWalker.MAX_NODES, call.result.supertypes.sumOf(::countNodes))
    }

    private class Call(val text: String, val result: TypeHierarchyResult, val truncated: Boolean?)

    private fun call(className: String, direction: String): Call = runBlocking {
        val result = TypeHierarchyTool().execute(project, buildJsonObject {
            put("className", className)
            put("direction", direction)
            put("maxDepth", 20)
        })
        val text = (result.content.single() as ContentBlock.Text).text
        assertFalse(text, result.isError)
        val truncated = json.parseToJsonElement(text).jsonObject["truncated"]?.jsonPrimitive?.boolean
        Call(text, json.decodeFromString<TypeHierarchyResult>(text), truncated)
    }

    private fun nameOf(node: TypeElement): String = node.qualifiedName?.substringAfterLast('.') ?: node.name

    /** Each path from [node] to a node with no supertypes. */
    private fun paths(node: TypeElement): List<String> {
        val name = nameOf(node)
        val supertypes = node.supertypes ?: return listOf(name)
        return supertypes.flatMap(::paths).map { "$name/$it" }
    }

    private fun countNodes(node: TypeElement): Int = 1 + (node.supertypes?.sumOf(::countNodes) ?: 0)
}
