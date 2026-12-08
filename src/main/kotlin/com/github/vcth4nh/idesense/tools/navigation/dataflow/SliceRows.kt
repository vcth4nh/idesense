package com.github.vcth4nh.idesense.tools.navigation.dataflow

import com.github.vcth4nh.idesense.tools.models.DataFlowNode
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.slicer.SliceNode
import com.intellij.slicer.SliceUsage
import com.intellij.util.concurrency.annotations.RequiresReadLock

/** The rows of the Dataflow window of the IDE (the slicer tree) as result rows. */
internal object SliceRows {

    private const val THIN_SPACE = "\u2009"

    /**
     * The row text of the IDE without the line number. Chunk 0 of a row is the line number; the
     * Java and Kotlin rows put a space and a thin space after it (`FontUtil.spaceAndThinSpace`).
     */
    fun joinRowChunks(chunkTexts: List<String>): String =
        chunkTexts.drop(1).joinToString("").replace(THIN_SPACE, "").trim()

    /**
     * The row of [node], with no children and no marks. The caller runs `node.update()` first: the
     * row text is the cached presentation of the usage.
     *
     * A usage with no place in a text document (a compiled class with no source) gets line 0 and
     * column 0. The expression stops at the end of its first line.
     */
    @RequiresReadLock
    fun describe(project: Project, node: SliceNode): DataFlowNode {
        val usage = node.value
        val presentation = usage.presentation
        val place = place(project, usage)
        return DataFlowNode(
            file = place.file,
            line = place.line,
            column = place.column,
            text = joinRowChunks(presentation.text.map { it.text }),
            expression = expression(usage),
            remark = presentation.tooltipText?.takeIf { it.isNotBlank() },
        )
    }

    private class Place(val file: String, val line: Int, val column: Int)

    /** The host file of the usage, and the 1-based position of its navigation offset in the host document. */
    private fun place(project: Project, usage: SliceUsage): Place {
        val psiFile = usage.usageInfo.file
            ?: return Place(usage.file?.let { ProjectUtils.getToolFilePath(project, it) }.orEmpty(), 0, 0)
        val injection = InjectedLanguageManager.getInstance(project)
        val hostFile = injection.getTopLevelFile(psiFile)
        val path = hostFile.virtualFile?.let { ProjectUtils.getToolFilePath(project, it) } ?: hostFile.name
        val document = PsiDocumentManager.getInstance(project).getDocument(hostFile)
        val offset = usage.navigationOffset
        if (document == null || offset < 0) return Place(path, 0, 0)
        val hostOffset = injection.injectedToHost(psiFile, offset)
        val lineIndex = document.getLineNumber(hostOffset)
        return Place(path, lineIndex + 1, hostOffset - document.getLineStartOffset(lineIndex) + 1)
    }

    /**
     * The bold part of the row: the text of the usage range on the line of the row. The row shows
     * one line (`ChunkExtractor`), so a range over more lines is cut at the end of its first line.
     */
    private fun expression(usage: SliceUsage): String {
        val info = usage.usageInfo
        val element = info.element ?: return ""
        val text = info.rangeInElement?.substring(element.text) ?: element.text
        return text.substringBefore('\n')
    }
}
