package com.github.vcth4nh.idesense.handlers

import com.intellij.psi.PsiElement

/**
 * Maps an IntelliJ Language ID (e.g. `"JAVA"`, `"kotlin"`, `"go"`) to the display name
 * used in our wire format and tool responses (e.g. `"Java"`, `"Kotlin"`, `"Go"`).
 * Unknown IDs are returned as-is.
 *
 * Shared with FileStructureTool so file_structure responses don't expose lowercase
 * "kotlin" while every other tool reports "Kotlin".
 */
internal fun displayLanguageName(languageId: String, fallback: String = languageId): String {
    return when (languageId) {
        "C++" -> "C/C++"
        "JAVA" -> "Java"
        "kotlin" -> "Kotlin"
        "Python" -> "Python"
        "JavaScript", "ECMAScript 6", "JSX Harmony" -> "JavaScript"
        "TypeScript", "TypeScript JSX" -> "TypeScript"
        "go" -> "Go"
        "PHP" -> "PHP"
        "Rust" -> "Rust"
        else -> fallback
    }
}

/** A backend popup item inherits Language.ANY and belongs to the language of its source file. */
internal fun matchesSearchLanguage(element: PsiElement, filter: String): Boolean {
    val language = if (SearchItemProvider.forItem(element) != null) element.containingFile.language else element.language
    return displayLanguageName(language.id, language.displayName).equals(filter, ignoreCase = true) ||
        (language.id == "C++" && language.id.equals(filter, ignoreCase = true))
}
