package com.github.vcth4nh.idesense.tools.navigation.dataflow

import com.github.vcth4nh.idesense.tools.models.DataFlowNode
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.slicer.SliceNode
import com.intellij.slicer.SliceUsage
import com.intellij.util.FontUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock

/** The rows of the Dataflow window of the IDE (the slicer tree) as result rows. */
internal object SliceRows {

    /**
     * The row text of the IDE without the line number. With [lineNumberFirst], chunk 0 is the line
     * number; else chunk 0 is the element text or the kind of the element, and it stays. The Java,
     * Kotlin and PHP rows put [separator] after chunk 0 (`FontUtil.spaceAndThinSpace`); it is dropped.
     */
    fun joinRowChunks(chunkTexts: List<String>, lineNumberFirst: Boolean, separator: String): String {
        val rest = chunkTexts.drop(1).let { if (it.firstOrNull() == separator) it.drop(1) else it }
        return (if (lineNumberFirst) rest else chunkTexts.take(1) + rest).joinToString("").trim()
    }

    /**
     * The row of [node], with no children and no marks. The caller runs `node.update()` first: the
     * row text is the cached presentation of the usage.
     *
     * A row with no position in a text document gets line 0 and column 0. The expression stops at
     * the end of its first line.
     */
    @RequiresReadLock
    fun describe(project: Project, node: SliceNode): DataFlowNode {
        val presentation = node.value.presentation
        val chunks = presentation.text.map { it.text }
        return position(project, node).copy(
            text = joinRowChunks(chunks, lineNumberFirst(project, node.value), FontUtil.spaceAndThinSpace()),
            remark = presentation.tooltipText?.takeIf { it.isNotBlank() },
        )
    }

    /** The row of [node] with its position and its expression, and no text: also for a row whose row text fails. */
    @RequiresReadLock
    fun position(project: Project, node: SliceNode): DataFlowNode {
        val usage = node.value
        val place = place(project, usage)
        return DataFlowNode(file = place.file, line = place.line, column = place.column, text = "", expression = expression(usage))
    }

    /**
     * Whether chunk 0 of the row text is the line number. `UsageInfo2UsageAdapter.computeText`
     * takes the chunks of `ChunkExtractor` (the line number first) only for a text file with a
     * document; for an element in a binary file it gives the kind and the name of the element, and
     * with no document the element text. `ChunkExtractor` gives no chunk with no navigation offset.
     */
    private fun lineNumberFirst(project: Project, usage: SliceUsage): Boolean {
        val psiFile = usage.usageInfo.file ?: return false
        if (usage.element != null && psiFile.fileType.isBinary) return false
        return PsiDocumentManager.getInstance(project).getDocument(psiFile) != null && usage.navigationOffset >= 0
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
