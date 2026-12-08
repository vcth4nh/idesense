package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.server.transport.KtorMcpServer
import com.github.vcth4nh.idesense.tools.models.StructureNode
import com.github.vcth4nh.idesense.tools.navigation.structure.UniversalModifiers
import com.github.vcth4nh.idesense.util.TreeFormatter
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.smartTree.Group
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * ide_file_structure reads the structure tree of the IDE level by level, and it stops at a node
 * limit (#150, #177). The upper levels stay complete. The line of each node whose children the
 * limit cut ends with a mark.
 */
class FileStructureNodeLimitTest : BasePlatformTestCase() {

    // #177: the structure model of the IDE can give a tree with no end, a node whose children are a
    // copy of the root tree. The call returns a cut outline.
    fun testTreeWithNoEndGivesACutOutline() {
        val result = onTextFile(CopyTree(width = 3)) { args -> inRequest { FileStructureTool().execute(project, args) } }

        val json = Json.parseToJsonElement(text(result)).jsonObject
        assertEquals("truncated in: ${text(result)}", true, json["truncated"]?.jsonPrimitive?.boolean)
        val lines = json.getValue("structure").jsonPrimitive.content.lines()
        assertEquals(FileStructureTool.MAX_NODES, lines.size - 2)
        assertFalse("The top level is complete: ${lines[0]}", lines[0].endsWith(MARK))
        val nodes = lines.drop(2)
        val depths = nodes.map { (it.length - it.trimStart().length) / 2 }
        // Level order: each level above the last one is complete. Each node of the model has 3 children.
        assertEquals(levelCounts(width = 3, nodes = FileStructureTool.MAX_NODES), depths.groupingBy { it }.eachCount().toSortedMap().values.toList())
        // A node has the mark exactly when the outline shows fewer than its 3 children.
        for ((i, line) in nodes.withIndex()) {
            val shown = (i + 1 until nodes.size).asSequence()
                .takeWhile { depths[it] > depths[i] }
                .count { depths[it] == depths[i] + 1 }
            assertEquals("Line ${i + 3}: $line", shown < 3, line.endsWith(" $MARK"))
        }
    }

    // A cancel of the coroutine of the call reaches the walk: the walk checks for a cancel at each node.
    fun testCancelOfTheCallStopsTheWalk() {
        val started = CountDownLatch(1)
        val tree = CopyTree(width = 3) {
            started.countDown()
            Thread.sleep(30)
        }
        onTextFile(tree) { args ->
            val scope = CoroutineScope(Dispatchers.Default)
            try {
                val job = scope.launch { KtorMcpServer.runWithIdeModality { FileStructureTool().execute(project, args) } }
                assertTrue("The walk did not start", started.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                job.cancel()
                val stopped = runBlocking { withTimeoutOrNull(STOP_LIMIT_MS) { job.join() } } != null
                assertTrue("The walk did not stop in $STOP_LIMIT_MS ms after the cancel: ${tree.reads.get()} children calls", stopped)
            } finally {
                scope.cancel()
            }
        }
    }

    fun testCancelledIndicatorStopsTheWalk() {
        val indicator = EmptyProgressIndicator()
        val tree = CopyTree(width = 3, depth = 3) { indicator.cancel() }
        val file = myFixture.configureByText("tree.txt", "text\n")
        try {
            ProgressManager.getInstance().runProcess(
                Computable { outlineOf(file, FileStructureTool.MAX_NODES, tree.getStructureViewBuilder(file)) },
                indicator,
            )
            fail("The walk did not stop: ${tree.reads.get()} children calls")
        } catch (_: ProcessCanceledException) {
        }
        assertEquals("children calls", 1, tree.reads.get())
    }

    // Level order: the three classes are in the outline, and the limit cuts the members of the last ones.
    fun testSmallLimitKeepsTheUpperLevelsAndMarksEachCutNode() {
        val outline = outlineOf(myFixture.configureByText("Three.java", THREE_CLASSES), maxNodes = 8)

        assertEquals(
            """
            Three.java

            A (line 1)
              a1(): void (line 2)
              a2(): void (line 3)
              a3(): void (line 4)
              a4(): void (line 5)
            B (line 7) $MARK
              b1(): void (line 8)
            C (line 13) $MARK
            """.trimIndent(),
            outline.text,
        )
        assertTrue(outline.truncated)
    }

    fun testTreeOfExactlyTheLimitIsComplete() {
        val outline = outlineOf(myFixture.configureByText("Three.java", THREE_CLASSES), maxNodes = 15)

        assertEquals(THREE_CLASSES_OUTLINE, outline.text)
        assertFalse(outline.truncated)
    }

    fun testTreeOfTheLimitAndOneNodeIsCut() {
        val outline = outlineOf(myFixture.configureByText("Three.java", THREE_CLASSES), maxNodes = 14)

        val expected = THREE_CLASSES_OUTLINE
            .replace("C (line 13)", "C (line 13) $MARK")
            .replace("\n  c4(): void (line 17)", "")
        assertEquals(expected, outline.text)
        assertTrue(outline.truncated)
    }

    // Some structure elements (the Go variable) build their text from the AST, when the line has loaded it.
    // The old walk read the line before the text, and the outline keeps that order.
    fun testLineIsReadBeforeTheText() {
        val file = myFixture.configureByText("tree.txt", "text\n")
        val outline = outlineOf(file, maxNodes = 3, builder = builderOf(file, object : StructureViewTreeElement by Fixed("root") {
            override fun getChildren(): Array<TreeElement> = arrayOf(LineFirst(file))
        }))

        assertEquals("tree.txt\n\nx (line 1)", outline.text)
    }

    // A child with no name stays out of the outline, so the limit cuts no child of `A`: no mark.
    fun testChildWithNoNameAfterTheLimitGivesNoMark() {
        val file = myFixture.configureByText("tree.txt", "text\n")
        val root = Fixed("root", Fixed("A", Fixed("a1"), Fixed(" ", Fixed("x"))), Fixed("B"))
        val outline = outlineOf(file, maxNodes = 3, builder = builderOf(file, root))

        assertEquals("tree.txt\n\nA (line 1)\n  a1 (line 1)\nB (line 1)", outline.text)
        assertFalse(outline.truncated)
    }

    // The node of the file has the mark when the limit cuts the top level.
    fun testCutTopLevelMarksTheFileLine() {
        val file = myFixture.configureByText("tree.txt", "text\n")
        val outline = outlineOf(file, maxNodes = 3, builder = CopyTree(width = 5, depth = 1).getStructureViewBuilder(file))

        assertEquals("tree.txt $MARK\n\nn0 (line 1)\nn1 (line 1)\nn2 (line 1)", outline.text)
        assertTrue(outline.truncated)
    }

    // Below the limit the outline is the text of the walk before the limit, character for character.
    fun testOutlineBelowTheLimitIsTheTextOfTheWalkBeforeTheLimit() {
        val cases = listOf(
            Case("Rich.java", RICH_JAVA, setOf("inherited", "fields", "non_public", "lambdas", "anonymous_classes")),
            Case("Rich.kt", RICH_KOTLIN, setOf("inherited", "non_public", "properties")),
            Case("README.md", MARKDOWN, emptySet()),
        )
        for (case in cases) {
            val file = myFixture.configureByText(case.name, case.text)
            for ((show, sort) in listOf(null to null, case.show to null, null to "visibility")) {
                val label = "${case.name}, show=$show, sort=$sort"
                // As in a call of the tool: the Kotlin structure view does no analysis on the EDT.
                val (before, outline) = inReadAction {
                    val builder = LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(file)!!
                    val before = FileStructureTool().extractStructure(builder, file, project, show, sort) {
                        WalkBeforeTheLimit.text(it, project, file)
                    }!!
                    before to outlineOf(file, FileStructureTool.MAX_NODES, builder, show, sort)
                }

                assertTrue("$label: too few nodes for a test: $before", before.lines().size > 6)
                assertEquals(label, before, outline.text)
                assertFalse(label, outline.truncated)
                assertFalse(label, outline.text.contains(MARK))
            }
        }
    }

    /** Runs [block] in a read action on a pooled thread. */
    private fun <T> inReadAction(block: () -> T): T = PlatformTestUtil.waitForFuture(
        ApplicationManager.getApplication().executeOnPooledThread(Callable { ReadAction.compute<T, Throwable>(block) }),
        TIMEOUT_MS,
    )

    /**
     * The node count of each level of a level-order outline of [nodes] nodes, in a tree where each
     * node has [width] children: full levels, then the rest of the nodes.
     */
    private fun levelCounts(width: Int, nodes: Int): List<Int> {
        val counts = mutableListOf<Int>()
        var level = width
        while (counts.sum() + level <= nodes) {
            counts.add(level)
            level *= width
        }
        if (counts.sum() < nodes) counts.add(nodes - counts.sum())
        return counts
    }

    private class Case(val name: String, val text: String, val show: Set<String>)

    private class Cut(val text: String, val truncated: Boolean)

    private fun outlineOf(
        file: PsiFile,
        maxNodes: Int,
        builder: StructureViewBuilder = LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(file)!!,
        show: Set<String>? = null,
        sort: String? = null,
    ): Cut {
        val outline = FileStructureTool().extractStructure(builder, file, project, show, sort) {
            FileStructureTool.walk(it, project, file, maxNodes)
        }!!
        return Cut(TreeFormatter.format(outline.nodes, file.name, outline.topLevelCut), outline.truncated)
    }

    /**
     * Runs [block] with [factory] as the structure view of plain text, on a text file that is on the
     * disk: the tool finds its file through the local file system.
     */
    private fun <T> onTextFile(factory: PsiStructureViewFactory, block: (JsonObject) -> T): T {
        LanguageStructureViewBuilder.getInstance().addExplicitExtension(PlainTextLanguage.INSTANCE, factory, testRootDisposable)
        val path = Files.createDirectories(Path.of(project.basePath!!)).resolve("tree-${System.nanoTime()}.txt")
        try {
            Files.writeString(path, "text\n")
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            return block(buildJsonObject { put("file", path.fileName.toString()) })
        } finally {
            Files.deleteIfExists(path)
        }
    }

    /** Runs the call on a pooled thread, as a request of the server does. */
    private fun inRequest(block: suspend () -> ToolCallResult): ToolCallResult = PlatformTestUtil.waitForFuture(
        ApplicationManager.getApplication().executeOnPooledThread(Callable {
            runBlocking { KtorMcpServer.runWithIdeModality(block) }
        }),
        TIMEOUT_MS,
    )

    private fun text(result: ToolCallResult): String = (result.content.first() as ContentBlock.Text).text

    /**
     * A structure model in which each node has [width] children, new copies of the children of the
     * root, down to [depth] levels. With the default depth the tree has no end. Each node is a new
     * object, so the platform does not take a child for one of its ancestors
     * (`CachingChildrenTreeNode.addSubElement`). Each `getChildren` call runs [onRead].
     */
    private class CopyTree(
        private val width: Int,
        private val depth: Int = Int.MAX_VALUE,
        private val onRead: () -> Unit = {},
    ) : PsiStructureViewFactory {
        val reads = AtomicInteger()

        override fun getStructureViewBuilder(psiFile: PsiFile) = object : TreeBasedStructureViewBuilder() {
            override fun createStructureViewModel(editor: Editor?): StructureViewModel =
                StructureViewModelBase(psiFile, editor, Node("root", level = 0))
        }

        private inner class Node(private val name: String, private val level: Int) : StructureViewTreeElement {
            override fun getValue(): Any = this
            override fun getPresentation(): ItemPresentation = PresentationData(name, null, null, null)
            override fun getChildren(): Array<TreeElement> {
                reads.incrementAndGet()
                onRead()
                if (level >= depth) return emptyArray()
                return Array(width) { Node("n$it", level + 1) }
            }
            override fun navigate(requestFocus: Boolean) {}
            override fun canNavigate() = false
            override fun canNavigateToSource() = false
        }
    }

    /** A node of a fixed structure model. A blank [name] gives a node that the outline leaves out. */
    private class Fixed(private val name: String, private vararg val children: Fixed) : StructureViewTreeElement {
        override fun getValue(): Any = this
        override fun getPresentation(): ItemPresentation = PresentationData(name, null, null, null)
        override fun getChildren(): Array<TreeElement> = arrayOf(*children)
        override fun navigate(requestFocus: Boolean) {}
        override fun canNavigate() = false
        override fun canNavigateToSource() = false
    }

    /** A node whose text is "x: Type" until the text offset of its value was read, and "x" after it. */
    private class LineFirst(private val file: PsiFile) : StructureViewTreeElement {
        private var offsetRead = false
        private val element = object : FakePsiElement() {
            override fun getParent(): PsiElement = file
            override fun getContainingFile(): PsiFile = file
            override fun getTextOffset(): Int {
                offsetRead = true
                return 0
            }
        }
        override fun getValue(): Any = element
        override fun getPresentation(): ItemPresentation = object : ItemPresentation {
            override fun getPresentableText() = if (offsetRead) "x" else "x: Type"
            override fun getLocationString(): String? = null
            override fun getIcon(unused: Boolean): javax.swing.Icon? = null
        }
        override fun getChildren(): Array<TreeElement> = emptyArray()
        override fun navigate(requestFocus: Boolean) {}
        override fun canNavigate() = false
        override fun canNavigateToSource() = false
    }

    private fun builderOf(psiFile: PsiFile, root: StructureViewTreeElement) = object : TreeBasedStructureViewBuilder() {
        override fun createStructureViewModel(editor: Editor?): StructureViewModel = StructureViewModelBase(psiFile, editor, root)
    }

    /** The walk and the text of ide_file_structure before the node limit: depth first, with no limit. */
    private object WalkBeforeTheLimit {
        fun text(root: AbstractTreeNode<*>, project: Project, psiFile: PsiFile): String {
            val lines = mutableListOf(psiFile.name, "")
            children(root, project, psiFile).forEach { format(it, 0, lines) }
            return lines.joinToString("\n")
        }

        private fun children(node: AbstractTreeNode<*>, project: Project, psiFile: PsiFile): List<StructureNode> =
            node.children.mapNotNull { child(it, project, psiFile) }

        private fun child(node: AbstractTreeNode<*>, project: Project, psiFile: PsiFile): StructureNode? {
            val (rawValue, presentation, line) = when (val value = node.value) {
                is StructureViewTreeElement -> {
                    val l = (value.value as? PsiElement)?.let { FileStructureTool.lineOf(project, it, psiFile) } ?: 1
                    Triple<Any?, _, _>(value.value, value.presentation, l)
                }
                is Group -> Triple<Any?, _, _>(value, value.presentation, 1)
                else -> return null
            }
            val name = FileStructureTool.nodeName(presentation.presentableText, rawValue) ?: return null
            return StructureNode(
                name = name,
                modifiers = UniversalModifiers.extract(rawValue),
                signature = FileStructureTool.nodeSignature(presentation.locationString),
                line = line,
                children = children(node, project, psiFile),
            )
        }

        private fun format(node: StructureNode, indent: Int, output: MutableList<String>) {
            val parts = mutableListOf<String>()
            parts.addAll(node.modifiers)
            parts.add(node.name)
            node.signature?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            output.add("${"  ".repeat(indent)}${parts.joinToString(" ")} (line ${node.line})")
            node.children.forEach { format(it, indent + 1, output) }
        }
    }

    private companion object {
        const val MARK = TreeFormatter.CHILDREN_CUT_MARK
        const val TIMEOUT_MS = 30_000L
        const val STOP_LIMIT_MS = 10_000L

        /** Three classes of four methods each: 15 nodes. */
        val THREE_CLASSES = """
            class A {
                void a1() {}
                void a2() {}
                void a3() {}
                void a4() {}
            }
            class B {
                void b1() {}
                void b2() {}
                void b3() {}
                void b4() {}
            }
            class C {
                void c1() {}
                void c2() {}
                void c3() {}
                void c4() {}
            }
        """.trimIndent() + "\n"

        val THREE_CLASSES_OUTLINE = """
            Three.java

            A (line 1)
              a1(): void (line 2)
              a2(): void (line 3)
              a3(): void (line 4)
              a4(): void (line 5)
            B (line 7)
              b1(): void (line 8)
              b2(): void (line 9)
              b3(): void (line 10)
              b4(): void (line 11)
            C (line 13)
              c1(): void (line 14)
              c2(): void (line 15)
              c3(): void (line 16)
              c4(): void (line 17)
        """.trimIndent()

        val RICH_JAVA = """
            import java.util.List;
            import java.util.function.Supplier;

            public class Rich {
                public static final int LIMIT = 3;
                private final List<String> names;
                protected int count;

                static { System.out.println(); }

                public Rich(List<String> names) { this.names = names; }

                public int size() { return names.size(); }

                private void reset() {
                    count = 0;
                    Runnable r = () -> count++;
                    r.run();
                }

                protected Supplier<String> first() {
                    return new Supplier<String>() {
                        @Override public String get() { return names.get(0); }
                    };
                }

                public static class Nested extends Rich implements Comparable<Nested> {
                    Nested() { super(List.of()); }
                    @Override public int compareTo(Nested o) { return 0; }
                    enum Kind { ONE, TWO }
                }

                interface Visitor { void visit(Rich r); }
            }
        """.trimIndent() + "\n"

        val RICH_KOTLIN = """
            package demo

            interface Shape { fun area(): Double }

            open class Base(val id: Int) : Shape {
                override fun area() = 0.0
                protected open fun describe(): String = "base"
                private val secret = 1
                companion object {
                    const val ZERO = 0
                    fun make() = Base(0)
                }
            }

            class Circle(private val r: Double) : Base(1) {
                override fun area() = 3.14 * r * r
                override fun describe() = "circle"
                inner class Inner { fun f() = r }
                object Registry { val all = mutableListOf<Circle>() }
            }

            fun topLevel(x: Int): Int = x + 1
            val topValue = 2
            private fun hidden() {}
        """.trimIndent() + "\n"

        val MARKDOWN = """
            # Title

            Intro.

            ## Part one

            ### Detail

            Text.

            ## Part two

            #### Deep

            # Second title
        """.trimIndent() + "\n"
    }
}
