package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking

// A position or a file that the request cannot use is a reason to retry, not a plugin bug.
class NovaBackendTest : BasePlatformTestCase() {
    fun testPositionAfterTheEndOfTheFileGivesToolError() {
        val file = myFixture.addFileToProject("short.cpp", "int x;\n").virtualFile
        assertToolError("The source position has changed.", file, offset = 100)
    }

    fun testFileWithNoTextGivesToolError() {
        val folder = myFixture.tempDirFixture.findOrCreateDir("folder")
        assertToolError("Could not read the text of folder.", folder, offset = 0)
    }

    private fun assertToolError(expected: String, file: VirtualFile, offset: Int) {
        val error = runCatching { runBlocking { NovaBackend.request(project, "definition", file, offset) } }.exceptionOrNull()
        assertTrue("Expected ToolAnalysisException, got $error", error is ToolAnalysisException)
        assertEquals(expected, error!!.message)
    }
}
