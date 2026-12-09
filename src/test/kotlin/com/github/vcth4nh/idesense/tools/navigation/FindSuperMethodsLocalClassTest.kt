package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.tools.models.SuperMethodsResult
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * #442: the walk of the super methods gave one key to the methods of two local classes with one
 * name, so a chain of local classes gave only its first super method.
 */
class FindSuperMethodsLocalClassTest : BasePlatformTestCase() {

    private lateinit var sourceRoot: VirtualFile

    override fun setUp() {
        super.setUp()
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve("local-src"))
        val file = root.resolve("probe/Outer.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, SOURCE)
        sourceRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
        PsiTestUtil.addSourceRoot(module, sourceRoot)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    override fun tearDown() {
        try {
            PsiTestUtil.removeSourceRoot(module, sourceRoot)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testAChainOfLocalClassesGivesEachSuperMethod() {
        val result = superMethods(line = 6, column = 46)
        assertEquals(listOf(5, 4), result.hierarchy.map { it.line })
    }

    fun testAChainOfNestedClassesGivesEachSuperMethod() {
        val result = superMethods(line = 10, column = 49)
        assertEquals(listOf("probe.Outer.N2#m", "probe.Outer.N1#m"), result.hierarchy.map { it.qualifiedName })
    }

    private fun superMethods(line: Int, column: Int): SuperMethodsResult {
        val args = buildJsonObject {
            put("file", "local-src/probe/Outer.java")
            put("line", line)
            put("column", column)
        }
        val result = runBlocking { FindSuperMethodsTool().execute(project, args) }
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return Json { ignoreUnknownKeys = true }.decodeFromString(text)
    }

    private companion object {
        val SOURCE = """
            package probe;
            public class Outer {
                void run() {
                    class L1 { void m() {} }
                    class L2 extends L1 { @Override void m() {} }
                    class L3 extends L2 { @Override void m() {} }
                }
                static class N1 { void m() {} }
                static class N2 extends N1 { @Override void m() {} }
                static class N3 extends N2 { @Override void m() {} }
            }
        """.trimIndent() + "\n"
    }
}
