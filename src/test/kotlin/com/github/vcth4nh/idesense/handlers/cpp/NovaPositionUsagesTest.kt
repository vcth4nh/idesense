package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class NovaPositionUsagesTest : BasePlatformTestCase() {
    fun testScopeAndUnlocatedHitsDoNotConsumeTheSummaryLimit() {
        // The light project is shared between test classes, and its base folder can be gone.
        val root = Files.createTempDirectory("usage-test")
        val inside = Files.writeString(root.resolve("Target.txt"), "target\none\ntwo\n")
        val outside = Files.createTempFile("usage-outside", ".txt")
        val fs = LocalFileSystem.getInstance()
        val sourceRoot = fs.refreshAndFindFileByNioFile(root)!!
        val file = fs.refreshAndFindFileByNioFile(inside)!!
        val excluded = fs.refreshAndFindFileByNioFile(outside)!!
        PsiTestUtil.addSourceRoot(module, sourceRoot)
        try {
            val hits = buildJsonArray {
                fun addHit(path: String, line: Int, unlocated: Int = 0) = add(buildJsonObject {
                    put("path", path)
                    put("line", line)
                    put("column", if (line == 0) 0 else 1)
                    if (unlocated > 0) put("unlocated", unlocated) else put("usageType", "REFERENCE")
                })
                addHit(excluded.path, 0, 5)
                addHit("", 0, 2)
                addHit(file.path, 0, 1)
                addHit(file.path, 2)
                addHit(file.path, 3)
            }
            val raw = buildJsonObject {
                put("symbol", "target")
                put("usages", hits)
                put("bases", buildJsonArray {})
                put("overrides", buildJsonArray {})
            }
            val result = runBlocking {
                NovaPositionUsages.complete(project, SemanticPosition(file, 0), BuiltInSearchScope.PROJECT_FILES, raw, limit = 1)
            }
            assertEquals(listOf(2), result.usages.map { it.line })
            assertEquals(listOf(
                "CLion found 1 additional occurrence in this scope without a navigable source position.",
                "CLion found 2 additional occurrences whose source file and search scope could not be verified.",
            ), result.notes)
        } finally {
            PsiTestUtil.removeSourceRoot(module, sourceRoot)
            Files.deleteIfExists(inside)
            Files.deleteIfExists(root)
            Files.deleteIfExists(outside)
        }
    }

    // A change of the project during the search is a reason to retry, not a plugin bug.
    fun testStaleStampGivesToolError() {
        val file = myFixture.addFileToProject("Target.txt", "target\n").virtualFile
        val raw = buildJsonObject {
            put("symbol", "target")
            put("usages", buildJsonArray {})
            put("bases", buildJsonArray {})
            put("overrides", buildJsonArray {})
        }
        val stale = PsiModificationTracker.getInstance(project).modificationCount - 1
        val error = runCatching {
            runBlocking {
                NovaPositionUsages.complete(project, SemanticPosition(file, 0), BuiltInSearchScope.PROJECT_FILES, raw, stamp = stale)
            }
        }.exceptionOrNull()
        assertTrue("Expected ToolAnalysisException, got $error", error is ToolAnalysisException)
        assertEquals("The project changed during Find Usages. Run the search again.", error!!.message)
    }
}
