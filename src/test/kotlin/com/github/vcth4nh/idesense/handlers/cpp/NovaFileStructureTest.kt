package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking

class NovaFileStructureTest : BasePlatformTestCase() {
    // CL-262.8665.321 gives EmptyStructureViewModel for a null editor: its tree is empty for each file.
    fun testModelThatIsNotFileSpecificGivesToolErrorAndIsDisposed() {
        val model = mockk<StructureViewModel>(relaxed = true)
        val builder = object : TreeBasedStructureViewBuilder() {
            override fun createStructureViewModel(editor: Editor?): StructureViewModel = model
        }
        var read = false
        // withModel switches to the EDT: run it on a pooled thread and dispatch the events of the EDT.
        val future = ApplicationManager.getApplication().executeOnPooledThread<Result<String>> {
            runCatching { runBlocking { NovaFileStructure().withModel(builder) { read = true; "outline" } } }
        }
        PlatformTestUtil.waitWithEventsDispatching("withModel did not end", { future.isDone }, 30)
        val outcome = future.get()
        val error = outcome.exceptionOrNull()
        assertTrue("Expected ToolAnalysisException, got ${outcome.getOrNull() ?: error}", error is ToolAnalysisException)
        assertEquals(
            "CLion gave no outline model for this file. A C/C++ file outline needs CLion 2026.3 or later.",
            error!!.message,
        )
        assertFalse("The model was read", read)
        verify { model.dispose() }
    }
}
