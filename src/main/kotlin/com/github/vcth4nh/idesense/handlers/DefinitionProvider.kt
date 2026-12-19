package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.tools.models.DefinitionResult
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/** A language whose Go to Declaration action resolves the position outside frontend PSI. */
internal fun interface DefinitionProvider {
    suspend fun find(project: Project, file: VirtualFile, offset: Int): List<DefinitionResult>

    companion object {
        val EP = BackendAdapterExtension<DefinitionProvider>("com.github.vcth4nh.idesense.definitionProvider")
    }
}
