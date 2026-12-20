package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.rethrowIfCancellation
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.lang.Language
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.refactoring.util.TextOccurrencesUtilBase
import java.io.IOException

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
     * The search parses at most this number of files; a file that fails the text check
     * ([hasDelimitedName]) is not parsed, and it does not count. When the search stops here, the note
     * gives the count as "at least", and with no literal found there is no note.
     */
    const val FILE_LIMIT = 100

    /**
     * The characters that stand directly before and after the value of a string literal in the
     * languages of the plugin: the quote, the apostrophe and the backtick. A raw or a triple-quoted
     * string (`r#"name"#`, `"""name"""`) also has one of them next to its value. A literal whose
     * value has no such neighbor (a PHP heredoc or nowdoc, a Java text block) does not pass the check,
     * and it does not count.
     */
    private const val DELIMITERS = "\"'`"

    /** The ids of the JavaScript and the HTML language. The plugin has no dependency on their plugins. */
    private const val JAVASCRIPT = "JavaScript"
    private const val HTML = "HTML"

    /**
     * The note for [target], or null when [target] is no method or function (a Java or a Kotlin
     * constructor is none), or when the search finds no string literal that holds exactly its name. A
     * literal on a line that the result holds as a usage does not count: the line where its value
     * starts is the `path:line` of a key of [usageKeys] (`path:line:column`, the usages of the result).
     * A usage at the start of the value is one case; a row that a plugin adds at another column of
     * the line, for example at the start of a call, is another.
     *
     * The candidates are the files in [scope] whose word index has the name in a string literal
     * ([PsiSearchHelper.processCandidateFilesForText] with [UsageSearchContext.IN_STRINGS]: the files
     * of `PsiSearchHelper.processElementsWithWord`, from the index only), and whose language can hold
     * a literal of the root language of [target] (see [isCandidateLanguage]). They go in a fixed
     * order: the files of the project before the other files, each part by the path that the note
     * prints. The
     * search takes them one after the other. It reads the text of a file with no parse (the document
     * when the IDE has one, else the text of the file: [VfsUtilCore.loadText]), and it parses the
     * file only when the text has the name between two [DELIMITERS] ([hasDelimitedName]). It stops
     * after [FILE_LIMIT] parsed files or at [COUNT_LIMIT] literals. In a file, a literal is such an
     * occurrence of the name at a token that the parser definition of its language calls a string
     * literal
     * ([TextOccurrencesUtilBase.isStringLiteralElement], as for Rename with "Search in comments and
     * strings": `TextOccurrencesUtilBase.processUsagesInStringsAndComments`, IU-263.7307.200), or the
     * nearest parent of that token with an `ElementManipulator`, when the language of the token is a
     * kind of the root language of [target]. Its value is the value text of the
     * manipulator ([ElementManipulators.getValueText]). The note lists the literals that are the value
     * of a named declaration first, then the others, each part in the fixed order, as
     * `path:line:column`; a literal of another file gets `file name (library)`, with no path,
     * as the base declarations of [BaseDeclarationsNote].
     */
    fun find(project: Project, target: PsiElement, scope: GlobalSearchScope, usageKeys: Set<String>): String? {
        if (!ClassLikePsi.isMethodLike(target) || ClassLikePsi.isKotlinConstructor(target) ||
            LanguageServices.getKind(target) == "CONSTRUCTOR"
        ) return null
        val name = (target as? PsiNamedElement)?.name?.takeIf { it.isNotEmpty() } ?: return null
        val language = rootOf(target.language)
        val usageLines = usageKeys.mapTo(HashSet()) { it.substringBeforeLast(':') }
        val found = mutableListOf<NameLiteralRef>()
        try {
            val candidates = mutableListOf<Candidate>()
            PsiSearchHelper.getInstance(project).processCandidateFilesForText(scope, UsageSearchContext.IN_STRINGS, true, name) { file ->
                if (isCandidate(file, language)) {
                    val path = ProjectUtils.getRelativePath(project, file)
                    val inProject = ProjectUtils.isProjectFile(project, file)
                    candidates += Candidate(file, path, inProject, if (inProject) path else file.name)
                }
                true
            }
            candidates.sortWith(compareBy<Candidate> { !it.inProject }.thenBy { it.printed }.thenBy { it.file.path })
            var next = 0
            var parsed = 0
            while (next < candidates.size && parsed < FILE_LIMIT && found.size < COUNT_LIMIT) {
                ProgressManager.checkCanceled()
                val candidate = candidates[next++]
                if (!hasDelimitedName(textOf(candidate.file) ?: continue, name)) continue
                parsed++
                val psiFile = PsiManager.getInstance(project).findFile(candidate.file) ?: continue
                val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: continue
                for (literal in literalsIn(psiFile, name, language)) {
                    val start = literal.textRange.startOffset
                    val valueStart = start + ElementManipulators.getValueTextRange(literal).startOffset
                    if ("${candidate.path}:${document.getLineNumber(valueStart) + 1}" in usageLines) continue
                    val location = if (candidate.inProject) positionKey(candidate.path, document, start) else "${candidate.printed} (library)"
                    found += NameLiteralRef(location, holderOf(literal)?.let(FindUsagesTool::declarationName))
                    if (found.size == COUNT_LIMIT) break
                }
            }
            if (found.isEmpty()) return null
            val complete = next == candidates.size && found.size < COUNT_LIMIT
            return build(name, found.sortedBy { it.holder == null }, found.size, complete)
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
            count == 1 -> text.append("The code at this place shows where the string goes.")
            else -> text.append("The code at each place shows where the string goes.")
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

    /** True when [file] can hold a literal of [root]: see [isCandidateLanguage]. */
    private fun isCandidate(file: VirtualFile, root: Language): Boolean {
        val language = (file.fileType as? LanguageFileType)?.language ?: return false
        return isCandidateLanguage(languageIds(language), root.id)
    }

    /** The id of [language], then the ids of its base languages (`Language.getBaseLanguage`). */
    internal fun languageIds(language: Language): List<String> = generateSequence(language) { it.baseLanguage }.map { it.id }.toList()

    /**
     * True when a file whose language has the ids [fileLanguageIds] ([languageIds]) can hold a literal
     * of the root language [rootId]: its language is a kind of the root (`Language.isKindOf`), so a
     * dialect and its base language count as one language, and two dialects of one base too
     * (TypeScript and ECMAScript 6 are dialects of JavaScript). For a JavaScript root, a file whose
     * language is a kind of HTML counts too (HTML, Vue): its script code is JavaScript in the tree of
     * the file. For each other root, no HTML file is a candidate.
     */
    internal fun isCandidateLanguage(fileLanguageIds: List<String>, rootId: String): Boolean =
        rootId in fileLanguageIds || rootId == JAVASCRIPT && HTML in fileLanguageIds

    /** The text of [file] with no parse: its document when the IDE has one, else the text of the file; null when it cannot be read. */
    private fun textOf(file: VirtualFile): String? =
        FileDocumentManager.getInstance().getCachedDocument(file)?.text
            ?: try {
                VfsUtilCore.loadText(file)
            } catch (_: IOException) {
                null
            }

    /** True when [text] has [name] with one of the [DELIMITERS] directly before it and one directly after it. */
    fun hasDelimitedName(text: CharSequence, name: String): Boolean = delimitedOffsets(text, name).any()

    /** The offsets of the occurrences of [name] in [text] that pass the text check, in the order of the text. */
    private fun delimitedOffsets(text: CharSequence, name: String): Sequence<Int> =
        generateSequence(text.indexOf(name).takeIf { it >= 0 }) { text.indexOf(name, it + name.length).takeIf { next -> next >= 0 } }
            .filter { it > 0 && it + name.length < text.length && text[it - 1] in DELIMITERS && text[it + name.length] in DELIMITERS }

    /**
     * The string literals of the language [root] in [psiFile] whose value is exactly [name], in the
     * order of the file: for each occurrence of [name] that passes the text check, the first token from
     * the leaf up that is a string literal, and its literal ([literalOf]). The language of the token is
     * the language that [TextOccurrencesUtilBase.isStringLiteralElement] takes (`PsiElement.getLanguage`);
     * it must be a kind of [root]. Thus the script code of an HTML or a Vue file counts for a
     * JavaScript method, and no other literal of such a file.
     */
    private fun literalsIn(psiFile: PsiFile, name: String, root: Language): List<PsiElement> {
        val literals = LinkedHashMap<Int, PsiElement>()
        for (offset in delimitedOffsets(psiFile.viewProvider.contents.toString(), name)) {
            val token = generateSequence(psiFile.findElementAt(offset)) { it.parent }
                .takeWhile { it !is PsiFile }
                .firstOrNull { TextOccurrencesUtilBase.isStringLiteralElement(it) }
            if (token != null && token.language.isKindOf(root)) {
                val literal = literalOf(token)
                if (ElementManipulators.getValueText(literal) == name) literals.putIfAbsent(literal.textRange.startOffset, literal)
            }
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
     * The named declaration whose value is [literal]: its parent, when that parent is a declaration
     * with a name identifier of its own (a constant, a field, an enum case, a variable, a property) and
     * its name is not [literal]. Else null. A named element with no name identifier is no declaration,
     * for example a Python keyword argument (`name="delete"`, `PyKeywordArgument`):
     * [FindUsagesTool.declarationName] would give it the name of an enclosing declaration, because
     * `QualifiedNameUtil.getQualifiedName` walks up the parents of such an element. A property of a
     * JavaScript object literal (`{align: "start"}`) is no declaration either: the code reads it
     * through the object, and ide_find_usages on its name gives no usage.
     */
    internal fun holderOf(literal: PsiElement): PsiElement? {
        val parent = literal.parent as? PsiNameIdentifierOwner ?: return null
        if (parent.nameIdentifier == null || parent is PsiFileSystemItem || parent.name.isNullOrEmpty() ||
            parent.textOffset in literal.textRange || jsObjectLiteralClass?.isInstance(parent.parent) == true
        ) return null
        return parent
    }

    private val jsObjectLiteralClass: Class<*>? by lazy {
        try { Class.forName("com.intellij.lang.javascript.psi.JSObjectLiteralExpression") } catch (_: ClassNotFoundException) { null }
    }
}
