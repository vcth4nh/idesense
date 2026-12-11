package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/** A source position that a backend language engine can resolve without opening an editor. */
internal data class SemanticPosition(val file: VirtualFile, val offset: Int) {
    companion object {
        fun from(project: Project, anchor: SymbolAnchor.ByPosition): SemanticPosition? {
            val file = PsiUtils.resolveNavigableVirtualFile(project, anchor.file) ?: return null
            return from(file, anchor.line, anchor.column)
        }

        fun from(file: VirtualFile, line: Int?, column: Int?): SemanticPosition? {
            if (line == null || line < 1 || column == null || column < 1) return null
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return null
            if (line > document.lineCount) return null
            val start = document.getLineStartOffset(line - 1)
            val end = document.getLineEndOffset(line - 1)
            if (column - 1 > end - start) return null
            return SemanticPosition(file, start + column - 1)
        }
    }
}
