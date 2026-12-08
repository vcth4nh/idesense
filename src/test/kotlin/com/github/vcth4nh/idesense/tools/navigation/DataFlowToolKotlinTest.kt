package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.DiskSourceRoots
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.DataFlowNode
import com.github.vcth4nh.idesense.tools.models.DataFlowResult
import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceProviders
import com.intellij.lang.Language
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Platform tests of `ide_data_flow` with Kotlin. The sources and the expected trees come from the
 * IDE's own test data at tag idea/263.7307.200, `plugins/kotlin/idea/tests/testData/slicer/`: the
 * `<caret>` marker gives the anchor, and each expected row is the line number and the bold part of
 * a row of the results file. A row of a `KotlinSliceDereferenceUsage` ("DEREFERENCE:" in the
 * results file) has the remark "Variable dereferenced"; a "DUPLICATE:" row has duplicate=true.
 *
 * Kotlin mode of the test IDE (IC 2025.1.3): K2. The provider of the language `kotlin` is the K2
 * class `org.jetbrains.kotlin.idea.k2.codeinsight.slicer.KotlinSliceProvider` (found on 2026-12-08,
 * see [testTheTestIdeRunsTheK2Provider]), so a case takes its `.k2.results.txt` file when it has one.
 */
class DataFlowToolKotlinTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var roots: DiskSourceRoots

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        roots = DiskSourceRoots(module)
        roots.add(SRC)
    }

    override fun tearDown() {
        try {
            roots.removeAll()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testTheTestIdeRunsTheK2Provider() {
        val provider = SliceProviders.forLanguage(Language.findLanguageByID("kotlin")!!)

        assertEquals("org.jetbrains.kotlin.idea.k2.codeinsight.slicer.KotlinSliceProvider", provider?.javaClass?.name)
    }

    // inflow/abstractFun.kt with inflow/abstractFun.results.txt (no .k2.results.txt for this case).
    fun testInflowAbstractFun() {
        val result = dataFlow(args(addFileWithCaret("$SRC/abstractFun.kt", ABSTRACT_FUN), "to_here"))

        assertEquals(
            """
            4 p: Int
            12 ${"\t"}1
            17 ${"\t"}2
            """.trimIndent(),
            render(result.root)
        )
    }

    // inflow/funWithReturnExpressions.kt with inflow/funWithReturnExpressions.results.txt (no
    // .k2.results.txt): with to_here, a function gives the values that it returns. The tool
    // description says so; a Java method gives the method row alone (DataFlowToolTest).
    fun testInflowFunctionGivesItsReturnedValues() {
        val result = dataFlow(args(addFileWithCaret("$SRC/funWithReturnExpressions.kt", FUN_WITH_RETURN_EXPRESSIONS), "to_here"))

        assertEquals(
            """
            3 fun foo(n: Int): Int
            4 ${"\t"}n
            3 ${"\t\t"}n: Int
            5 ${"\t"}-n
            """.trimIndent(),
            render(result.root)
        )
    }

    // outflow/simpleCallDereferences.kt (// WITH_DEREFERENCES) with the rows of
    // outflow/simpleCallDereferences.k2.results.txt; the line numbers and the bold parts of the
    // .results.txt file are the same.
    fun testOutflowSimpleCallDereferences() {
        val result = dataFlow(args(addFileWithCaret("$SRC/simpleCallDereferences.kt", SIMPLE_CALL_DEREFERENCES), "from_here"))

        assertEquals(
            """
            13 val x
            15 ${"\t"}DEREFERENCE: x
            16 ${"\t"}DEREFERENCE: x
            17 ${"\t"}x
            9 ${"\t\t"}A
            18 ${"\t"}x
            10 ${"\t\t"}A
            20 ${"\t"}x
            20 ${"\t\t"}val y: A?
            22 ${"\t\t\t"}DEREFERENCE: y
            23 ${"\t\t\t"}DEREFERENCE: y
            24 ${"\t\t\t"}y
            9 ${"\t\t\t\t"}DUPLICATE: A
            25 ${"\t\t\t"}y
            10 ${"\t\t\t\t"}DUPLICATE: A
            """.trimIndent(),
            render(result.root)
        )
        assertEquals(
            listOf(
                "2 rows have duplicate=true: another row with the same file, line and column holds the children " +
                    "(the first such row in breadth-first order, which can come later in the result)."
            ),
            result.notes
        )
    }

    fun testKotlinTakesNoValueFilter() {
        val anchor = addFileWithCaret("$SRC/abstractFun.kt", ABSTRACT_FUN)

        val result = runTool(args(anchor, "to_here") { put("filter", "null") })

        val text = (result.content.first() as ContentBlock.Text).text
        assertTrue(text, result.isError)
        assertEquals(
            "The data-flow analysis of Kotlin takes no value filter.",
            json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.content
        )
    }

    private fun runTool(args: JsonObject): ToolCallResult = runBlocking { DataFlowTool().execute(project, args) }

    private fun dataFlow(args: JsonObject): DataFlowResult {
        val result = runTool(args)
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return json.decodeFromString<DataFlowResult>(text)
    }

    /** One line for each row, in the layout of a results file: the line number, a tab for each level, the marks and the bold part. */
    private fun render(node: DataFlowNode, depth: Int = 0): String = buildString {
        append(node.line).append(' ').append("\t".repeat(depth))
        if (node.remark == "Variable dereferenced") append("DEREFERENCE: ")
        if (node.duplicate) append("DUPLICATE: ")
        append(node.expression)
        node.children?.forEach { append('\n').append(render(it, depth + 1)) }
    }

    /** Writes [text] to [path] without its `<caret>` marker; returns the position of the marker. */
    private fun addFileWithCaret(path: String, text: String): JsonObject {
        val offset = text.indexOf(CARET)
        val clean = text.replace(CARET, "")
        roots.write(path, clean)
        val line = clean.substring(0, offset).count { it == '\n' } + 1
        val column = offset - (clean.lastIndexOf('\n', offset - 1) + 1) + 1
        return buildJsonObject {
            put("file", path)
            put("line", line)
            put("column", column)
        }
    }

    private fun args(
        anchor: JsonObject,
        direction: String,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = buildJsonObject {
        anchor.forEach { (key, value) -> put(key, value) }
        put("direction", direction)
        extra()
    }

    private companion object {
        const val CARET = "<caret>"
        const val SRC = "dataflow-src"

        val ABSTRACT_FUN = """
            // FLOW: IN

            interface I {
                fun foo(<caret>p: Int)
            }

            class C : I {
                override fun foo(p: Int) {
                }

                fun f() {
                    foo(1)
                }
            }

            fun f(i: I) {
                i.foo(2)
            }
        """.trimIndent()

        val FUN_WITH_RETURN_EXPRESSIONS = """
            // FLOW: IN

            fun <caret>foo(n: Int): Int {
                if (n > 0) return n
                return -n
            }
        """.trimIndent()

        val SIMPLE_CALL_DEREFERENCES = """
            // FLOW: OUT
            // WITH_DEREFERENCES

            class A {
                fun foo() = 1
                val bar = 2
            }

            fun A.fooExt() = 1
            val A.barExt: Int get() = 2

            fun test() {
                val <caret>x = A()

                x.foo()
                x.bar
                x.fooExt()
                x.barExt

                val y: A? = x

                y?.foo()
                y?.bar
                y?.fooExt()
                y?.barExt
            }
        """.trimIndent()
    }
}
