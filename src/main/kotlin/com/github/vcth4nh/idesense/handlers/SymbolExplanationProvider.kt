package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager

/** Results collected before an optional daemon pass over the declaration. */
internal data class SymbolExplanation(
    val result: ExplainSymbolResult,
    val warnings: List<String> = emptyList(),
    val declarationFile: VirtualFile? = null,
    val declarationStartLine: Int? = null,
    val declarationEndLine: Int? = null,
)

/** A language whose symbols and Quick Documentation are resolved outside frontend PSI. */
internal interface SymbolExplanationProvider {
    suspend fun explain(project: Project, position: SemanticPosition): SymbolExplanation?

    companion object {
        val EP = LanguageExtension<SymbolExplanationProvider>("com.github.vcth4nh.idesense.symbolExplanationProvider")

        fun forPosition(project: Project, position: SemanticPosition): SymbolExplanationProvider? =
            PsiManager.getInstance(project).findFile(position.file)?.language?.let(EP::forLanguage)
    }
}
