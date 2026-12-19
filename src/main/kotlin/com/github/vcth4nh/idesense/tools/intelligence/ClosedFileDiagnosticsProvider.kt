package com.github.vcth4nh.idesense.tools.intelligence

import com.github.vcth4nh.idesense.handlers.BackendAdapterExtension
import com.intellij.codeInsight.CodeSmellInfo
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiFile

/** Diagnostics from a language backend whose highlights are absent from the platform batch pass. */
fun interface ClosedFileDiagnosticsProvider {
    /** Some language engines also report problems outside the editor's HighlightInfo collection. */
    val includeOpenFiles: Boolean get() = false

    suspend fun analyze(file: PsiFile, document: Document): List<CodeSmellInfo>

    companion object {
        val EP: LanguageExtension<ClosedFileDiagnosticsProvider> = BackendAdapterExtension("com.github.vcth4nh.idesense.closedFileDiagnosticsProvider")
    }
}
