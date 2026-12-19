package com.github.vcth4nh.idesense.tools.navigation.structure

import com.github.vcth4nh.idesense.handlers.BackendAdapterExtension
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.psi.PsiElement

/** A file-addressed structure model whose root is populated after the builder returns. */
internal interface DeferredStructureProvider {
    suspend fun <T> withModel(builder: TreeBasedStructureViewBuilder, read: suspend (StructureViewModel) -> T): T

    fun navigationOffset(element: PsiElement): Int?

    companion object {
        val EP = BackendAdapterExtension<DeferredStructureProvider>("com.github.vcth4nh.idesense.deferredStructureProvider")
    }
}
