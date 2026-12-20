package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.handlers.DefinitionProvider
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.models.DefinitionResult
import com.github.vcth4nh.idesense.tools.models.DefinitionsResult
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * ide_find_definition on files on the disk (a source root below the project base path), so that
 * the tool can resolve a position by its path.
 */
class FindDefinitionOnDiskTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var sourceRoot: VirtualFile

    override fun setUp() {
        super.setUp()
        // ide_find_definition resolves a path through LocalFileSystem. The files of
        // myFixture.addFileToProject live in the in-memory temp:// file system, so it cannot find them.
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve("defdisk"))
        write(root, "pkg/Defs.kt", "package probe.def\n\ntypealias DefAlias = String\n")
        write(root, "pkg/Use.kt", "package probe.use\n\nimport probe.def.DefAlias\n\nval x: DefAlias = \"\"\n")
        sourceRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
        PsiTestUtil.addSourceRoot(module, sourceRoot)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    override fun tearDown() {
        try {
            PsiTestUtil.removeSourceRoot(module, sourceRoot)
            // The files are real files on the disk: the fixture does not remove them.
            val dir = Path.of(project.basePath!!).resolve("defdisk")
            if (Files.exists(dir)) Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun write(root: Path, name: String, text: String) {
        val path = root.resolve(name)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }

    /** The result of the tool at the last use of [needle] in [file] (a path below the source root). */
    private fun resultAt(file: String, needle: String): ToolCallResult = runBlocking {
        val lines = Files.readAllLines(Path.of(sourceRoot.path).resolve(file))
        val hit = lines.withIndex().last { it.value.contains(needle) }
        FindDefinitionTool().execute(project, buildJsonObject {
            put("file", "defdisk/$file")
            put("line", hit.index + 1)
            put("column", hit.value.lastIndexOf(needle) + 1)
        })
    }

    /** The definitions of the last use of [needle] in [file] (a path below the source root). */
    private fun definitionsAt(file: String, needle: String): List<DefinitionResult> {
        val result = resultAt(file, needle)
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("Find definition should succeed: $text", result.isError)
        return json.decodeFromString<DefinitionsResult>(text).definitions
    }

    /** The definition of the last use of [needle] in [file] (a path below the source root). */
    private fun definitionAt(file: String, needle: String): DefinitionResult = definitionsAt(file, needle).single()

    fun testBackendResolvesTheRequestedCaretOffset() {
        val source = sourceRoot.findFileByRelativePath("pkg/Use.kt")!!
        val language = PsiManager.getInstance(project).findFile(source)!!.language
        val expected = DefinitionResult("pkg/Defs.kt", 3, 11, "native", "TYPE_ALIAS", "typealias DefAlias = String")
        DefinitionProvider.EP.addExplicitExtension(language, DefinitionProvider { _, file, offset ->
            assertEquals(source, file)
            assertEquals(Files.readString(source.toNioPath()).lastIndexOf("DefAlias"), offset)
            listOf(expected)
        }, testRootDisposable)
        assertEquals(listOf(expected), definitionsAt("pkg/Use.kt", "DefAlias"))
    }

    // Several targets, for example the members that CLion lists for a C++ dependent name, give the list
    // with each target, in the order of the backend.
    fun testBackendGivesEachTargetInItsOrder() {
        val source = sourceRoot.findFileByRelativePath("pkg/Use.kt")!!
        val language = PsiManager.getInstance(project).findFile(source)!!.language
        val second = DefinitionResult("pkg/Defs.kt", 3, 11, "second", "TYPE_ALIAS", "typealias DefAlias = String", "probe.def.second")
        val first = DefinitionResult("pkg/Defs.kt", 1, 9, "first", "PACKAGE", "package probe.def", "probe.def.first")
        DefinitionProvider.EP.addExplicitExtension(language, DefinitionProvider { _, _, _ -> listOf(second, first) }, testRootDisposable)
        assertEquals(listOf(second, first), definitionsAt("pkg/Use.kt", "DefAlias"))
    }

    fun testBackendWithNoTargetGivesTheErrorOfBefore() {
        val source = sourceRoot.findFileByRelativePath("pkg/Use.kt")!!
        val language = PsiManager.getInstance(project).findFile(source)!!.language
        DefinitionProvider.EP.addExplicitExtension(language, DefinitionProvider { _, _, _ -> emptyList() }, testRootDisposable)
        val result = resultAt("pkg/Use.kt", "DefAlias")
        assertTrue(result.isError)
        assertEquals("Could not resolve symbol definition", result.structuredContent?.get("message")?.jsonPrimitive?.content)
    }

    fun testFindDefinitionGivesQualifiedNameForKotlinTypeAlias() {
        // #278: the IDE gives no qualified name for a Kotlin type alias; the tool gives package + name.
        val def = definitionAt("pkg/Use.kt", "DefAlias")
        assertEquals("TYPE_ALIAS", def.kind)
        assertEquals("probe.def.DefAlias", def.qualifiedName)
    }
}
