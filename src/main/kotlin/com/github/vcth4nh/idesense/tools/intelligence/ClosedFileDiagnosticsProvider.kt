package com.github.vcth4nh.idesense.tools.intelligence

import com.intellij.codeInsight.CodeSmellInfo
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiFile

/** Diagnostics from a language backend whose highlights are absent from the platform batch pass. */
fun interface ClosedFileDiagnosticsProvider {
    suspend fun analyze(file: PsiFile, document: Document): List<CodeSmellInfo>

    companion object {
        val EP = LanguageExtension<ClosedFileDiagnosticsProvider>("com.github.vcth4nh.idesense.closedFileDiagnosticsProvider")
    }
}
