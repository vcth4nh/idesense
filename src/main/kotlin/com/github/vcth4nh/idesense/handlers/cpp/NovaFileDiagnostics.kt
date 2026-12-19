package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.InvalidParamsException
import com.github.vcth4nh.idesense.tools.intelligence.ClosedFileDiagnosticsProvider
import com.intellij.clion.radler.core.inspections.RadInspection
import com.intellij.codeInsight.CodeSmellInfo
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.psi.PsiFile
import com.jetbrains.rd.util.lifetime.Lifetime
import com.jetbrains.rdclient.client.frontendProjectSession
import com.jetbrains.rdclient.requests.FrontendAsyncRequestExecutor
import com.jetbrains.rider.model.DaemonKind
import com.jetbrains.rider.model.IssueGroup
import com.jetbrains.rider.model.IssueSeverity
import com.jetbrains.rider.projectView.workspace.getId
import com.jetbrains.rider.projectView.workspace.getProjectModelEntities

/**
 * The visible-document inspection session of the backend, which CLionAnalysisToolset.get_file_problems
 * of CL-262.8665.321 also runs for a closed file (intellij.clion.mcp.nova.jar). CL-263.8311.200 has no
 * such jar: its RadAnalysisToolset.get_file_problems (intellij.clion.radler.mcp.jar) opens the file in
 * a preview tab and reads the editor highlights. Each Issue has one range, its main range.
 */
class NovaFileDiagnostics : ClosedFileDiagnosticsProvider {
    override val includeOpenFiles = true

    override suspend fun analyze(file: PsiFile, document: Document): List<CodeSmellInfo> {
        val project = file.project
        val id = readAction {
            WorkspaceModel.getInstance(project).getProjectModelEntities(file.virtualFile, project)
                .firstOrNull()?.getId(project)
        } ?: throw InvalidParamsException("CLion has no C/C++ project model entry for '${file.name}'. Diagnostics are unavailable for this file.")

        FrontendAsyncRequestExecutor.getInstance(project.frontendProjectSession.appSession).awaitSpeculativeRequests()
        val issues = Lifetime.using { lifetime ->
            RadInspection.runBackendSession(lifetime, project, id, IssueGroup.All, DaemonKind.VisibleDocument)
        }
        return issues.mapNotNull { issue ->
            val severity = when (issue.severity) {
                IssueSeverity.Error -> HighlightSeverity.ERROR
                IssueSeverity.Warning -> HighlightSeverity.WARNING
                IssueSeverity.Suggestion -> HighlightSeverity.WEAK_WARNING
                else -> return@mapNotNull null
            }
            CodeSmellInfo(document, issue.description, TextRange(issue.start, issue.end), severity)
        }
    }
}
