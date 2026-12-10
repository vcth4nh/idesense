package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.intellij.lang.Language
import com.intellij.lang.LanguageExtension
import com.intellij.psi.PsiElement

/** Search results supplied by a language backend as navigation items with no language of their own. */
internal interface SearchItemProvider {
    fun shortName(item: PsiElement): String?
    fun match(item: PsiElement): SymbolMatch?

    companion object {
        val EP = LanguageExtension<SearchItemProvider>("com.github.vcth4nh.idesense.searchItemProvider")

        fun forItem(item: PsiElement): SearchItemProvider? {
            if (item.language != Language.ANY) return null
            return item.containingFile?.language?.let(EP::forLanguage)
        }
    }
}
