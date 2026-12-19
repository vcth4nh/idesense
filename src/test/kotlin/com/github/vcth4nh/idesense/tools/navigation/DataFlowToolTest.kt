package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.DiskSourceRoots
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.DataFlowNode
import com.github.vcth4nh.idesense.tools.ToolRegistry
import com.github.vcth4nh.idesense.tools.models.DataFlowResult
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.slicer.SliceLanguageSupportProvider
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Platform tests of `ide_data_flow` with Java. The InterMethod source and its tree come from the
 * IDE's own test data at tag idea/263.7307.200, `java/java-tests/testData/codeInsight/slice/`
 * (see SliceTreeWalkerTest). The sources are on the disk, in the source root [SRC].
 */
class DataFlowToolTest : BasePlatformTestCase() {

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

    // In the test IDE (IC with the Java, Kotlin and Markdown plugins) two languages have a provider.
    fun testDescriptionNamesTheLanguagesOfThisIde() {
        val tool = DataFlowTool()

        assertEquals(listOf("Java", "Kotlin"), tool.sliceLanguages())
        assertTrue(tool.description, tool.description.contains("Languages with the analysis in this IDE: Java, Kotlin."))
    }

    fun testBackwardByPosition() {
        val result = dataFlow(args(addFileWithCaret("$SRC/WW.java", INTER_METHOD), "to_here"))

        assertEquals("to_here", result.direction)
        assertTrue(result.root.text, result.root.text.startsWith("return d;"))
        assertTrue(result.root.text, result.root.text.endsWith("in WW.x(String)"))
        assertEquals("d", result.root.expression)
        assertEquals(8, result.nodeCount)
        assertFalse(result.truncated)
        assertEquals(1, rows(result.root).count { it.duplicate })
        assertEquals(
            listOf(
                "1 row has duplicate=true: another row with the same file, line and column holds the children " +
                    "(the first such row in breadth-first order, which can come later in the result)."
            ),
            result.notes
        )
    }

    fun testForwardByPositionWithAndWithoutDereferences() {
        val anchor = addFileWithCaret("$SRC/Deref.java", DEREFERENCE)

        val withDereferences = rows(dataFlow(args(anchor, "from_here")).root)
        val dereference = withDereferences.singleOrNull { it.line == 7 }
        assertNotNull(withDereferences.joinToString("\n"), dereference)
        assertEquals("Variable dereferenced", dereference!!.remark)

        val without = rows(dataFlow(args(anchor, "from_here") { put("showDereferences", false) }).root)
        assertTrue(without.joinToString("\n"), without.none { it.line == 7 })
        assertTrue(without.joinToString("\n"), without.any { it.line == 8 })
    }

    fun testBySymbolField() {
        roots.write("$SRC/demo/Holder.java", HOLDER)

        val result = dataFlow(args(symbol("demo.Holder#value"), "to_here"))

        assertEquals(4, result.root.line)
        assertEquals(listOf(7, 11), result.root.children.orEmpty().map { it.line })
    }

    // From a method, the value is its return value: the rows are the places that the return value
    // reaches, first the call `name()`.
    fun testMethodSymbolMeansReturnValue() {
        roots.write("$SRC/demo/Named.java", NAMED)

        val result = dataFlow(args(symbol("demo.Named#name"), "from_here"))

        assertEquals(6, result.root.line)
        val call = result.root.children.orEmpty().first()
        assertEquals(11, call.line)
        assertEquals("name()", call.expression)
    }

    // The Java slicer of the IDE has no backward step for a method: SliceUtil.processUsagesFlownDownTo
    // (java/java-impl/src/com/intellij/slicer/SliceUtil.java at idea/263.7307.200, and the same file
    // of 2025.1) has a branch for a reference, a variable, a call, a conditional and an assignment,
    // and none for a PsiMethod. So the tree is the method row alone, as in the IDE.
    fun testJavaMethodBackwardGivesTheMethodRowAlone() {
        roots.write("$SRC/demo/Named.java", NAMED)

        val result = dataFlow(args(symbol("demo.Named#name"), "to_here"))

        assertEquals(6, result.root.line)
        assertNull(result.root.children)
        assertEquals(1, result.nodeCount)
    }

    fun testJavaKeywordPositionSelectsEnclosingMethod() {
        roots.write("$SRC/demo/Named.java", NAMED)

        // Line 7 is `        return n;`: column 9 is the `r` of `return`.
        val result = dataFlow(args(position("$SRC/demo/Named.java", 7, 9), "to_here"))

        assertEquals(6, result.root.line)
        assertTrue(result.root.text, result.root.text.startsWith("String name() {"))
    }

    fun testLiteralBackwardHasNoTarget() {
        roots.write("$SRC/WW.java", INTER_METHOD.replace(CARET, ""))

        // Line 13 is `        x("zzz");`: column 11 is the opening quote.
        val message = errorMessage(args(position("$SRC/WW.java", 13, 11), "to_here"), "tool_error")

        assertTrue(message, message.startsWith("Cannot find a value to analyze at this position."))
    }

    // The name of a class is a named element, but JavaSliceProvider.getExpressionAtCaret takes no
    // element there: no PsiExpression, PsiVariable or PsiMethod is above it. An enum constant is a
    // PsiVariable. So the hint names the enum constants and not the column that failed.
    fun testHintNamesOnlyNamedElementsWithAValue() {
        roots.write("$SRC/demo/Color.java", COLOR)

        // Line 3 is `enum Color { RED, GREEN }`: column 6 is the `C` of `Color`.
        val message = errorMessage(args(position("$SRC/demo/Color.java", 3, 6), "to_here"), "tool_error")

        assertEquals(
            "Cannot find a value to analyze at this position. Give the position of an expression, a variable or a method " +
                "parameter. Named elements on line 3: 'RED' at column 14, 'GREEN' at column 19.",
            message
        )
    }

    // The package name resolves, but the provider takes no element in a package statement.
    fun testHintOfALineWithNoNamedElementWithAValue() {
        roots.write("$SRC/demo/Color.java", COLOR)

        // Line 1 is `package demo;`: column 9 is the `d` of `demo`.
        val message = errorMessage(args(position("$SRC/demo/Color.java", 1, 9), "to_here"), "tool_error")

        assertEquals(
            "Cannot find a value to analyze at this position. Give the position of an expression, a variable or a method " +
                "parameter. Line 1 has no named element with a value to analyze.",
            message
        )
    }

    fun testOffsetZeroHasNoTarget() {
        roots.write("$SRC/WW.java", INTER_METHOD.replace(CARET, ""))

        val message = errorMessage(args(position("$SRC/WW.java", 1, 1), "from_here"), "tool_error")

        assertTrue(message, message.startsWith("Cannot find a value to analyze at this position."))
    }

    fun testFilterNull() {
        val anchor = addFileWithCaret("$SRC/F.java", FILTER_SOURCE)

        val all = dataFlow(args(anchor, "to_here"))
        assertEquals(listOf(4, 5), all.root.children.orEmpty().map { it.line })

        val nullOnly = dataFlow(args(anchor, "to_here") { put("filter", "null") })
        assertEquals(listOf(4), nullOnly.root.children.orEmpty().map { it.line })

        errorMessage(args(anchor, "from_here") { put("filter", "null") }, "invalid_arguments")

        val message = errorMessage(args(anchor, "to_here") { put("filter", "1 +") }, "tool_error")
        assertTrue(message, message.startsWith("Invalid filter '1 +':"))
    }

    fun testScopeFileLimitsRows() {
        val anchor = addFileWithCaret("$SRC/demo/Target.java", TARGET)
        roots.write("$SRC/demo/Other.java", OTHER)

        val project = rows(dataFlow(args(anchor, "to_here")).root)
        assertTrue(project.joinToString("\n"), project.any { it.file.endsWith("Other.java") })

        val module = rows(dataFlow(args(anchor, "to_here") { put("scope", "module") }).root)
        assertEquals(project, module)

        val file = rows(dataFlow(args(anchor, "to_here") { put("scope", "file") }).root)
        assertTrue(file.joinToString("\n"), file.all { it.file.endsWith("Target.java") })
        assertTrue(file.joinToString("\n"), file.size > 1)
    }

    fun testIncludeTestsFalseDropsTestRows() {
        val anchor = addFileWithCaret("$SRC/demo/Target.java", TARGET)
        roots.add(TEST_SRC, isTest = true)
        roots.write("$TEST_SRC/demo/TargetTest.java", TARGET_TEST)

        val withTests = rows(dataFlow(args(anchor, "to_here")).root)
        assertTrue(withTests.joinToString("\n"), withTests.any { it.file.endsWith("TargetTest.java") })

        val withoutTests = rows(dataFlow(args(anchor, "to_here") { put("includeTests", false) }).root)
        assertTrue(withoutTests.joinToString("\n"), withoutTests.none { it.file.endsWith("TargetTest.java") })
        assertTrue(withoutTests.joinToString("\n"), withoutTests.size > 1)
    }

    fun testNoProviderLanguageError() {
        roots.write("$SRC/README.md", "# Title\n\nSome text here.\n")

        val message = errorMessage(args(position("$SRC/README.md", 3, 2), "to_here"), "tool_error")

        val prefix = "No data-flow analysis for Markdown in this IDE. The IDE has it for: "
        assertTrue(message, message.startsWith(prefix))
        assertTrue(message, "Java" in message.removePrefix(prefix).removeSuffix(".").split(", "))
    }

    fun testSymbolOfAClassHasNoTarget() {
        roots.write("$SRC/demo/Holder.java", HOLDER)

        val message = errorMessage(args(symbol("demo.Holder"), "to_here"), "tool_error")

        assertEquals("Cannot find a value to analyze for symbol 'demo.Holder'.", message)
    }

    fun testUnknownSymbol() {
        val message = errorMessage(args(symbol("demo.Missing#nothing"), "to_here"), "tool_error")

        assertTrue(message, message.startsWith("Symbol not found in project files: 'demo.Missing#nothing'."))
    }

    fun testTruncationNotes() {
        val depth = dataFlow(args(addFileWithCaret("$SRC/WW.java", INTER_METHOD), "to_here") { put("maxDepth", 2) })
        assertTrue(depth.truncated)
        assertEquals(
            "2 rows have truncated=true: the children are not computed, or only some of them are in the result " +
                "(2 at maxDepth=2). For a row at maxDepth, raise maxDepth or omit it.",
            depth.notes?.single()
        )

        val budget = dataFlow(args(addFileWithCaret("$SRC/Calls.java", FIVE_CALLS), "to_here") { put("maxNodes", 3) })
        assertEquals(3, budget.nodeCount)
        assertEquals(
            "3 rows have truncated=true: the children are not computed, or only some of them are in the result " +
                "(3 after the limit maxNodes=3). For a row after the limit maxNodes, raise maxNodes " +
                "(at most ${DataFlowTool.MAX_NODES_LIMIT}) or call the tool at the file, line and column of the row.",
            budget.notes?.single()
        )
    }

    // The IDE hides both actions when no language has a provider (SliceBackwardAction and
    // SliceForwardAction: LanguageSlicing.hasAnyProviders(), platform/lang-impl/src/com/intellij/slicer/
    // at idea/263.7307.200). The plugin then does not list the tool.
    fun testToolIsListedOnlyWhenALanguageHasTheAnalysis() {
        assertNotNull(ToolRegistry().also { it.registerBuiltInTools() }.getTool(ToolNames.DATA_FLOW))

        ExtensionTestUtil.maskExtensions(
            ExtensionPointName<LanguageExtensionPoint<SliceLanguageSupportProvider>>("com.intellij.lang.sliceProvider"),
            emptyList(),
            testRootDisposable
        )

        assertNull(ToolRegistry().also { it.registerBuiltInTools() }.getTool(ToolNames.DATA_FLOW))
    }

    // A file below the project base path but in no content root has no module.
    fun testScopeModuleOfAnElementWithNoModule() {
        val folder = Path.of(project.basePath!!, NO_MODULE)
        try {
            roots.write("$NO_MODULE/WW.java", INTER_METHOD.replace(CARET, ""))
            val anchor = position("$NO_MODULE/WW.java", 17, 16)

            val message = errorMessage(args(anchor, "to_here") { put("scope", "module") }, "tool_error")

            assertEquals("The element has no module; use scope 'project' or 'file'.", message)
        } finally {
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder)?.let { VfsTestUtil.deleteFile(it) }
        }
    }

    // A position on whitespace in a method body: TargetElementUtilBase.adjustOffset keeps the offset
    // (no identifier before it), and JavaSliceProvider.getExpressionAtCaret takes the nearest
    // PsiExpression, PsiVariable or PsiMethod above the leaf: here the enclosing method
    // (platform/analysis-impl/src/com/intellij/codeInsight/TargetElementUtilBase.java and
    // java/java-impl/src/com/intellij/slicer/JavaSliceProvider.java at idea/263.7307.200).
    fun testJavaWhitespacePositionInAMethodBodySelectsTheEnclosingMethod() {
        roots.write("$SRC/demo/Named.java", NAMED)

        // Line 7 is `        return n;`: column 1 is the indent before `return`.
        val result = dataFlow(args(position("$SRC/demo/Named.java", 7, 1), "to_here"))

        assertEquals(6, result.root.line)
        assertTrue(result.root.text, result.root.text.startsWith("String name() {"))
    }

    // A position on a comment in a method body: the leaf is the PsiComment, and the same rule of
    // JavaSliceProvider.getExpressionAtCaret takes the enclosing method.
    fun testJavaCommentPositionInAMethodBodySelectsTheEnclosingMethod() {
        roots.write("$SRC/demo/Commented.java", COMMENTED)

        // Line 5 is `        // the length of s`: column 12 is the `t` of `the`.
        val result = dataFlow(args(position("$SRC/demo/Commented.java", 5, 12), "to_here"))

        assertEquals(4, result.root.line)
        assertTrue(result.root.text, result.root.text.startsWith("int size(String s) {"))
    }

    fun testArgumentErrors() {
        val anchor = addFileWithCaret("$SRC/WW.java", INTER_METHOD)

        errorMessage(args(anchor, "to_here") { put("maxNodes", 0) }, "invalid_arguments")
        errorMessage(args(anchor, "to_here") { put("maxNodes", DataFlowTool.MAX_NODES_LIMIT + 1) }, "invalid_arguments")
        errorMessage(args(anchor, "to_here") { put("maxDepth", 0) }, "invalid_arguments")
        errorMessage(args(anchor, "to_here") { put("showDereferences", true) }, "invalid_arguments")
        errorMessage(args(anchor, "to_here") { put("symbol", "WW#x") }, "invalid_arguments")
        errorMessage(args(anchor, "to_here") { put("scope", "everything") }, "invalid_scope")
    }

    private fun runTool(args: JsonObject): ToolCallResult = runBlocking { DataFlowTool().execute(project, args) }

    private fun dataFlow(args: JsonObject): DataFlowResult {
        val result = runTool(args)
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return json.decodeFromString<DataFlowResult>(text)
    }

    /** The message of the error of the call; the error code must be [code]. */
    private fun errorMessage(args: JsonObject, code: String): String {
        val result = runTool(args)
        val text = (result.content.first() as ContentBlock.Text).text
        assertTrue("The call must fail: $text", result.isError)
        val body = json.parseToJsonElement(text).jsonObject
        assertEquals(text, code, body["error"]?.jsonPrimitive?.content)
        return body["message"]!!.jsonPrimitive.content
    }

    /** Writes [text] to [path] without its `<caret>` marker; returns the position of the marker. */
    private fun addFileWithCaret(path: String, text: String): JsonObject {
        val offset = text.indexOf(CARET)
        val clean = text.replace(CARET, "")
        roots.write(path, clean)
        val line = clean.substring(0, offset).count { it == '\n' } + 1
        val column = offset - (clean.lastIndexOf('\n', offset - 1) + 1) + 1
        return position(path, line, column)
    }

    private fun position(file: String, line: Int, column: Int) = buildJsonObject {
        put("file", file)
        put("line", line)
        put("column", column)
    }

    private fun symbol(name: String) = buildJsonObject { put("symbol", name) }

    private fun args(
        anchor: JsonObject,
        direction: String,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = buildJsonObject {
        anchor.forEach { (key, value) -> put(key, value) }
        put("direction", direction)
        extra()
    }

    private fun rows(node: DataFlowNode): List<DataFlowNode> = listOf(node.copy(children = null)) + node.children.orEmpty().flatMap(::rows)

    private companion object {
        const val CARET = "<caret>"
        const val SRC = "dataflow-src"
        const val TEST_SRC = "dataflow-test"
        const val NO_MODULE = "dataflow-no-module"

        val INTER_METHOD = """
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

        val DEREFERENCE = """
            class Deref {
                void use(String v) {
                }

                void f() {
                    String <caret>s = "x";
                    s.length();
                    use(s);
                }
            }
        """.trimIndent()

        val HOLDER = """
            package demo;

            public class Holder {
                String value;

                void a() {
                    value = "a";
                }

                void b(String s) {
                    value = s;
                }
            }
        """.trimIndent()

        val NAMED = """
            package demo;

            public class Named {
                private String n = "x";

                String name() {
                    return n;
                }

                String greet() {
                    String g = name();
                    return g;
                }
            }
        """.trimIndent()

        val COMMENTED = """
            package demo;

            public class Commented {
                int size(String s) {
                    // the length of s
                    return s.length();
                }
            }
        """.trimIndent()

        val COLOR = """
            package demo;

            enum Color { RED, GREEN }
        """.trimIndent()

        val FILTER_SOURCE = """
            class F {
                String pick(boolean b) {
                    String x;
                    if (b) x = null;
                    else x = "a";
                    return <caret>x;
                }
            }
        """.trimIndent()

        val TARGET = """
            package demo;

            public class Target {
                static int take(int <caret>a) { return a; }

                static int local() { return take(1); }
            }
        """.trimIndent()

        val OTHER = """
            package demo;

            class Other {
                int call() { return Target.take(2); }
            }
        """.trimIndent()

        val TARGET_TEST = """
            package demo;

            class TargetTest {
                int check() { return Target.take(3); }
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
