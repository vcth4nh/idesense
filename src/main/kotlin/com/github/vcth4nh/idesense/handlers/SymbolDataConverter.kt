package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.util.ProjectUtils
import com.github.vcth4nh.idesense.util.QualifiedNameUtil
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope

/**
 * Converts an IDE [NavigationItem] (returned from [PopupFaithfulSymbolSearch]) into our
 * wire-format [SymbolData]. The file, the position and the scope check come from the navigation
 * element of the item, where the IDE goes. The name, the kind and the qualified name come from
 * the navigation element too, or from the item itself when the navigation element has no name
 * ([named]). Returns `null` when the item cannot be converted or is filtered out:
 *  - PsiElement cannot be extracted from the NavigationItem
 *  - The element's containing file is outside [scope]
 *  - The element's language doesn't match [languageFilter] (case-insensitive)
 *  - Neither the navigation element nor the item has an extractable name
 */
internal object SymbolDataConverter {

    fun convert(
        item: NavigationItem,
        project: Project,
        scope: GlobalSearchScope,
        languageFilter: Set<String>? = null
    ): SymbolData? {
        val element = elementOf(item) ?: return null
        val targetElement = element.navigationElement ?: element
        val language = getLanguageName(targetElement)

        // Apply language filter if specified (case-insensitive — the tool's `language`
        // parameter is user-facing and may be "kotlin", "Kotlin", "KOTLIN", etc.)
        if (languageFilter != null && languageFilter.none { it.equals(language, ignoreCase = true) }) {
            return null
        }

        val file = targetElement.containingFile?.virtualFile ?: return null
        if (!scope.contains(file)) return null
        val relativePath = ProjectUtils.getToolFilePath(project, file)

        val (namedElement, name) = named(element, targetElement) ?: return null

        val qualifiedName = QualifiedNameUtil.getQualifiedName(namedElement)

        val line = getLineNumber(project, targetElement) ?: 1
        val kind = determineKind(namedElement)

        return SymbolData(
            name = name,
            qualifiedName = qualifiedName,
            kind = kind,
            file = relativePath,
            line = line,
            column = getColumnNumber(project, targetElement) ?: 1,
        )
    }

    /** The name that [convert] gives for [item], with no other work. Null when it has none. */
    fun nameOf(item: NavigationItem): String? =
        elementOf(item)?.let { named(it, it.navigationElement ?: it)?.second }

    private fun elementOf(item: NavigationItem): PsiElement? = when (item) {
        is PsiElement -> item
        else -> {
            // Try to extract PsiElement from NavigationItem
            try {
                val method = item.javaClass.getMethod("getElement")
                method.invoke(item) as? PsiElement
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * The element that gives the name, the kind and the qualified name of [element], with its
     * name: the navigation element [target], or else [element] when [target] has no name. In
     * RustRover the navigation element of an item that a macro call makes is the token of its name
     * in the macro call, or the path of the macro when the macro writes the name itself
     * (`RsExpandedElementExtKt.findNavigationTargetIfMacroExpansion`), and neither has a name
     * (#188). Null when neither has a name. The class search and the position tools use the same
     * rule.
     */
    internal fun named(element: PsiElement, target: PsiElement): Pair<PsiElement, String>? {
        nameOf(target)?.let { return target to it }
        return nameOf(element)?.let { element to it }
    }

    private fun nameOf(targetElement: PsiElement): String? = when (targetElement) {
        is PsiNamedElement -> targetElement.name
        else -> {
            try {
                val method = targetElement.javaClass.getMethod("getName")
                method.invoke(targetElement) as? String
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun getLanguageName(element: PsiElement): String {
        return when (element.language.id) {
            "JAVA" -> "Java"
            "kotlin" -> "Kotlin"
            "Python" -> "Python"
            "JavaScript", "ECMAScript 6", "JSX Harmony" -> "JavaScript"
            "TypeScript", "TypeScript JSX" -> "TypeScript"
            "go" -> "Go"
            "PHP" -> "PHP"
            "Rust" -> "Rust"
            else -> element.language.displayName
        }
    }

    private fun getLineNumber(project: Project, element: PsiElement): Int? {
        val psiFile = element.containingFile ?: return null
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return null
        return document.getLineNumber(element.textOffset) + 1
    }

    private fun getColumnNumber(project: Project, element: PsiElement): Int? {
        val psiFile = element.containingFile ?: return null
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return null
        val lineNumber = document.getLineNumber(element.textOffset)
        return element.textOffset - document.getLineStartOffset(lineNumber) + 1
    }

    private fun determineKind(element: PsiElement): String {
        return LanguageServices.getKind(element)
    }

}
