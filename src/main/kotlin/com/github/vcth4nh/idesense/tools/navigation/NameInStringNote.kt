package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.rethrowIfCancellation
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.lang.Language
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.refactoring.util.TextOccurrencesUtilBase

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
     * The search examines at most this number of files. When it stops here, the note gives the count
     * as "at least", and with no literal found there is no note.
     */
    const val FILE_LIMIT = 100

    /**
     * The note for [target], or null when [target] is no method or function (a Java or a Kotlin
     * constructor is none), or when the search finds no string literal that holds exactly its name. A
     * literal whose value starts at a position of [usageKeys] (`path:line:column`, the usages of the
     * result) is a usage already, and it does not count.
     *
     * The candidates are the files in [scope] whose word index has the name in a string literal
     * ([PsiSearchHelper.processCandidateFilesForText] with [UsageSearchContext.IN_STRINGS]: the files
     * of `PsiSearchHelper.processElementsWithWord`, from the index only), and whose language is a
     * dialect of the root language of [target] (see [isOfLanguage]). They go in a fixed order: the
     * files of the project before the other files, each part by the path that the note prints. The
     * search examines them one after the other, at most [FILE_LIMIT] files, and it stops at
     * [COUNT_LIMIT] literals. In a file, a literal is an occurrence of the name at a token that the
     * parser definition of its language calls a string literal
     * ([TextOccurrencesUtilBase.isStringLiteralElement], as for Rename with "Search in comments and
     * strings": `TextOccurrencesUtilBase.processUsagesInStringsAndComments`, IU-263.7307.200), or the
     * nearest parent of that token with an `ElementManipulator`. Its value is the value text of the
     * manipulator ([ElementManipulators.getValueText]). The note lists the first literals in this order,
     * as `path:line:column`; a literal of another file gets `file name, library`, as in
     * [BaseDeclarationsNote].
     */
    fun find(project: Project, target: PsiElement, scope: GlobalSearchScope, usageKeys: Set<String>): String? {
        if (!ClassLikePsi.isMethodLike(target) || ClassLikePsi.isKotlinConstructor(target) ||
            LanguageServices.getKind(target) == "CONSTRUCTOR"
        ) return null
        val name = (target as? PsiNamedElement)?.name?.takeIf { it.isNotEmpty() } ?: return null
        val language = rootOf(target.language)
        val found = mutableListOf<NameLiteralRef>()
        try {
            val candidates = mutableListOf<Candidate>()
            PsiSearchHelper.getInstance(project).processCandidateFilesForText(scope, UsageSearchContext.IN_STRINGS, true, name) { file ->
                if (isOfLanguage(file, language)) {
                    val path = ProjectUtils.getRelativePath(project, file)
                    val inProject = ProjectUtils.isProjectFile(project, file)
                    candidates += Candidate(file, path, inProject, if (inProject) path else file.name)
                }
                true
            }
            candidates.sortWith(compareBy<Candidate> { !it.inProject }.thenBy { it.printed }.thenBy { it.file.path })
            var examined = 0
            for (candidate in candidates) {
                if (examined == FILE_LIMIT || found.size == COUNT_LIMIT) break
                ProgressManager.checkCanceled()
                examined++
                val psiFile = PsiManager.getInstance(project).findFile(candidate.file) ?: continue
                val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: continue
                for (literal in literalsIn(psiFile, name)) {
                    val start = literal.textRange.startOffset
                    val valueStart = start + ElementManipulators.getValueTextRange(literal).startOffset
                    if (positionKey(candidate.path, document, valueStart) in usageKeys) continue
                    val location = if (candidate.inProject) positionKey(candidate.path, document, start) else "${candidate.printed}, library"
                    found += NameLiteralRef(location, holderOf(literal)?.let(FindUsagesTool::declarationName))
                    if (found.size == COUNT_LIMIT) break
                }
            }
            if (found.isEmpty()) return null
            return build(name, found, found.size, complete = examined == candidates.size && found.size < COUNT_LIMIT)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            LOG.warn("The search of string literals with the name $name failed", e)
            return null
        }
    }

    /**
     * The note for [name]. [count] string literals hold the name, or at least [count] when the search
     * was not [complete]; the note lists the first [MAX_LISTED] of [literals].
     */
    fun build(name: String, literals: List<NameLiteralRef>, count: Int, complete: Boolean): String {
        val symbol = "'$name'"
        val listed = literals.take(MAX_LISTED)
        val items = listed.joinToString(", ") { if (it.holder == null) it.location else "${it.location} (the value of ${it.holder})" }
        val text = StringBuilder()
        if (!complete) text.append("At least ")
        text.append(if (count == 1) "1 string literal in the search scope holds" else "$count string literals in the search scope hold")
        text.append(" exactly the name $symbol")
        text.append(if (count > listed.size) ", among them $items. " else ": $items. ")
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

    /**
     * A file to examine. [path] is the path of the usages of the result; [printed] is the path that
     * the note prints: [path] for a file of the project, else the file name.
     */
    private class Candidate(val file: VirtualFile, val path: String, val inProject: Boolean, val printed: String)

    /** The root of the base languages of [language] (`Language.getBaseLanguage`): JavaScript for TypeScript. */
    private fun rootOf(language: Language): Language =
        generateSequence(language) { it.baseLanguage }.last()

    /**
     * True when the language of the file type of [file] is a kind of [root] (`Language.isKindOf`):
     * [root] itself or one of its dialects. Thus a dialect and its base language count as one language,
     * and two dialects of one base too (TypeScript and ECMAScript 6 are dialects of JavaScript).
     */
    private fun isOfLanguage(file: VirtualFile, root: Language): Boolean =
        (file.fileType as? LanguageFileType)?.language?.isKindOf(root) == true

    /**
     * The string literals in [psiFile] whose value is exactly [name], in the order of the file: for each
     * occurrence of [name] in the text, the first token from the leaf up that is a string literal, and
     * its literal ([literalOf]).
     */
    private fun literalsIn(psiFile: PsiFile, name: String): List<PsiElement> {
        val text = psiFile.viewProvider.contents
        val literals = LinkedHashMap<Int, PsiElement>()
        var offset = text.indexOf(name)
        while (offset >= 0) {
            val token = generateSequence(psiFile.findElementAt(offset)) { it.parent }
                .takeWhile { it !is PsiFile }
                .firstOrNull { TextOccurrencesUtilBase.isStringLiteralElement(it) }
            if (token != null) {
                val literal = literalOf(token)
                if (ElementManipulators.getValueText(literal) == name) literals.putIfAbsent(literal.textRange.startOffset, literal)
            }
            offset = text.indexOf(name, offset + name.length)
        }
        return literals.values.toList()
    }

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
