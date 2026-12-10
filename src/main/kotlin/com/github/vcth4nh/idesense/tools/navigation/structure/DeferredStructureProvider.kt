package com.github.vcth4nh.idesense.tools.navigation.structure

import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.lang.LanguageExtension
import com.intellij.psi.PsiElement

/** A file-addressed structure model whose root is populated after the builder returns. */
internal interface DeferredStructureProvider {
    suspend fun <T> withModel(builder: TreeBasedStructureViewBuilder, read: suspend (StructureViewModel) -> T): T

    fun navigationOffset(element: PsiElement): Int?

    companion object {
        val EP = LanguageExtension<DeferredStructureProvider>("com.github.vcth4nh.idesense.deferredStructureProvider")
    }
}
