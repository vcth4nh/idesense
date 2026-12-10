package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.tools.navigation.structure.DeferredStructureProvider
import com.intellij.ide.structureView.ModelListener
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiElement
import com.jetbrains.rdclient.fileStructure.ProtocolFileStructureFakePsiElement
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class NovaFileStructure : DeferredStructureProvider {
    // CL-263.8311.200: DocumentKeyedProtocolStructureViewModel.requestStructure schedules a
    // request on the EDT. Both adopt (matching document ID) and showEmpty notify model listeners.
    // For a null editor, ProtocolStructureViewBuilder.createStructureViewModel gives
    // EmptyStructureViewModel in CL-262.8665.321, and in rd-client 263.7307.209 when the builder has
    // no file or the file has no virtual file. Its tree is empty for each file, so it is not read.
    override suspend fun <T> withModel(
        builder: TreeBasedStructureViewBuilder,
        read: suspend (StructureViewModel) -> T,
    ): T = withContext(Dispatchers.EDT) {
        val model = builder.createStructureViewModel(null)
        try {
            if (model.javaClass.name != "com.jetbrains.rdclient.fileStructure.DocumentKeyedProtocolStructureViewModel") {
                throw ToolAnalysisException(
                    "CLion gave no outline model for this file. A C/C++ file outline needs CLion 2026.3 or later."
                )
            }
            val ready = CompletableDeferred<Unit>()
            val listener = ModelListener { ready.complete(Unit) }
            model.addModelListener(listener)
            try {
                if (withTimeoutOrNull(30_000L) { ready.await() } == null) {
                    throw ToolAnalysisException("CLion did not return the C/C++ file outline within 30 seconds.")
                }
            } finally {
                model.removeModelListener(listener)
            }
            withContext(Dispatchers.Default) { read(model) }
        } finally {
            Disposer.dispose(model)
        }
    }

    // The fake PSI reports textOffset 0. Its declaration range identifies the name in the file.
    override fun navigationOffset(element: PsiElement): Int? =
        (element as? ProtocolFileStructureFakePsiElement)?.declarationRange?.startOffset
}
