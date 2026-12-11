package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.github.vcth4nh.idesense.tools.models.SymbolCandidatesResult
import com.github.vcth4nh.idesense.tools.models.UsageLocation
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiManager

internal data class PositionUsages(
    val usages: List<UsageLocation>,
    val notes: List<String> = emptyList(),
    val ambiguity: SymbolCandidatesResult? = null,
)

/** A language engine that resolves a position and searches references outside the frontend PSI. */
internal interface PositionUsagesProvider {
    suspend fun find(project: Project, position: SemanticPosition, scope: BuiltInSearchScope): PositionUsages

    companion object {
        val EP = LanguageExtension<PositionUsagesProvider>("com.github.vcth4nh.idesense.positionUsagesProvider")

        fun forPosition(project: Project, position: SemanticPosition): PositionUsagesProvider? =
            PsiManager.getInstance(project).findFile(position.file)?.language?.let(EP::forLanguage)
    }
}
