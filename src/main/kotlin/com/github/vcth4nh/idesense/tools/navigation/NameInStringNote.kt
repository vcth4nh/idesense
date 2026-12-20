package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.rethrowIfCancellation
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.TextOccurenceProcessor
import com.intellij.psi.search.UsageSearchContext
import com.intellij.refactoring.util.TextOccurrencesUtilBase
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A string literal for the note: its place `path:line:column`, and the printed name of the declaration whose value it is, or null. */
internal class NameLiteralRef(val location: String, val holder: String?)

/**
 * The `notes` entry of ide_find_usages for a method or a function whose name is the whole text of a
 * string literal in the search scope (#425). Code can call such a method through the string, for
 * example by reflection or through a framework, and the reference search does not find these calls.
 * The IDE shows no such note: this is a deviation on purpose.
 */
internal object NameInStringNote {
    private val LOG = logger<NameInStringNote>()

    /** The note gives the place of at most this number of literals. */
    const val MAX_LISTED = 3

    /** The search stops at this number of literals. The note then gives the count as "at least". */
    const val COUNT_LIMIT = 20

    /**
     * The note for [target], or null when [target] is no method or function (a constructor is none),
     * or when no string literal in [scope] holds exactly its name. A literal whose value starts at a
     * position of [usageKeys] (`path:line:column`, the usages of the result) is a usage already, and it
     * does not count.
     *
     * The search is the string part of Rename with "Search in comments and strings"
     * (`TextOccurrencesUtilBase.processUsagesInStringsAndComments`, IU-263.7307.200): the occurrences of
     * the name in the files whose word index has the name in a string literal
     * ([PsiSearchHelper.processElementsWithWord] with [UsageSearchContext.IN_STRINGS]), at a token that
     * the parser definition of its language calls a string literal
     * ([TextOccurrencesUtilBase.isStringLiteralElement]). The literal is that token or its nearest
     * parent with an `ElementManipulator`, and its value is the value text of the manipulator
     * ([ElementManipulators.getValueText]). The search stops at [COUNT_LIMIT] literals. The note lists
     * the literals of a declaration first, then the literals of project files, as `path:line:column`;
     * a literal of another file gets `file name, library`, as in [BaseDeclarationsNote].
     */
    fun find(project: Project, target: PsiElement, scope: GlobalSearchScope, usageKeys: Set<String>): String? {
        if (!ClassLikePsi.isMethodLike(target) || LanguageServices.getKind(target) == "CONSTRUCTOR") return null
        val name = (target as? PsiNamedElement)?.name?.takeIf { it.isNotEmpty() } ?: return null
        val found = ConcurrentHashMap<String, Found>()
        val count = AtomicInteger()
        val processor = TextOccurenceProcessor { element, _ ->
            if (!TextOccurrencesUtilBase.isStringLiteralElement(element)) return@TextOccurenceProcessor true
            val literal = literalOf(element)
            if (ElementManipulators.getValueText(literal) != name) return@TextOccurenceProcessor true
            val psiFile = literal.containingFile ?: return@TextOccurenceProcessor true
            val file = psiFile.virtualFile ?: return@TextOccurenceProcessor true
            val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return@TextOccurenceProcessor true
            val path = ProjectUtils.getRelativePath(project, file)
            val start = literal.textRange.startOffset
            if (positionKey(path, document, start + ElementManipulators.getValueTextRange(literal).startOffset) in usageKeys) {
                return@TextOccurenceProcessor true
            }
            val key = positionKey(path, document, start)
            if (found.containsKey(key)) return@TextOccurenceProcessor true
            val n = count.incrementAndGet()
            if (n <= COUNT_LIMIT) {
                val inProject = ProjectUtils.isProjectFile(project, file)
                found[key] = Found(if (inProject) key else "${file.name}, library", inProject, path, start, holderOf(literal))
            }
            n < COUNT_LIMIT
        }
        try {
            PsiSearchHelper.getInstance(project)
                .processElementsWithWord(processor, scope, name, UsageSearchContext.IN_STRINGS, true, false)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            LOG.warn("The search of string literals with the name $name failed", e)
            return null
        }
        if (found.isEmpty()) return null
        val literals = found.values
            .sortedWith(compareBy<Found> { it.holder == null }.thenBy { !it.inProject }.thenBy { it.path }.thenBy { it.offset })
            .take(MAX_LISTED)
            .map { NameLiteralRef(it.location, it.holder?.let(FindUsagesTool::declarationName)) }
        return build(name, literals, minOf(count.get(), COUNT_LIMIT))
    }

    /**
     * The note for [name]. [count] string literals hold the name (at least [count] when it is
     * [COUNT_LIMIT]); the note lists the first [MAX_LISTED] of [literals].
     */
    fun build(name: String, literals: List<NameLiteralRef>, count: Int): String {
        val symbol = "'$name'"
        val listed = literals.take(MAX_LISTED)
        val items = listed.joinToString(", ") { if (it.holder == null) it.location else "${it.location} (the value of ${it.holder})" }
        val text = StringBuilder()
        when {
            count >= COUNT_LIMIT ->
                text.append("At least $COUNT_LIMIT string literals in the search scope hold exactly the name $symbol, among them $items. ")
            count > listed.size ->
                text.append("$count string literals in the search scope hold exactly the name $symbol, among them $items. ")
            count == 1 -> text.append("1 string literal in the search scope holds exactly the name $symbol: $items. ")
            else -> text.append("$count string literals in the search scope hold exactly the name $symbol: $items. ")
        }
        val string = if (count == 1) "this string" else "such a string"
        text.append("Code can call $symbol through $string (for example by reflection or through a framework), and such calls are not in the result. ")
        val holders = listed.mapNotNull { it.holder }.distinct()
        when {
            holders.size == 1 -> text.append("${ToolNames.FIND_USAGES} on ${holders[0]} shows where its string goes.")
            holders.isNotEmpty() -> text.append("${ToolNames.FIND_USAGES} on each of ${holders.joinToString(", ")} shows where its string goes.")
            count == 1 -> text.append("The code at this position shows where the string goes.")
            else -> text.append("The code at each position shows where the string goes.")
        }
        return text.toString()
    }

    private class Found(val location: String, val inProject: Boolean, val path: String, val offset: Int, val holder: PsiElement?)

    private fun positionKey(path: String, document: Document, offset: Int): String {
        val line = document.getLineNumber(offset)
        return "$path:${line + 1}:${offset - document.getLineStartOffset(line) + 1}"
    }

    /** The string literal of [token]: its nearest parent (or itself) that has an `ElementManipulator`, else [token]. */
    private fun literalOf(token: PsiElement): PsiElement =
        generateSequence(token) { it.parent }
            .takeWhile { it !is PsiFile }
            .firstOrNull { ElementManipulators.getManipulator(it) != null }
            ?: token

    /**
     * The named declaration whose value is [literal]: its parent, when that parent has a name and its
     * name is not [literal] (a constant, a field, an enum case, a variable). Else null.
     */
    private fun holderOf(literal: PsiElement): PsiElement? {
        val parent = literal.parent as? PsiNamedElement ?: return null
        if (parent is PsiFileSystemItem || parent.name.isNullOrEmpty() || parent.textOffset in literal.textRange) return null
        return parent
    }
}
