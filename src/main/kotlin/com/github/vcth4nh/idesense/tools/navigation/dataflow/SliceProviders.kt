package com.github.vcth4nh.idesense.tools.navigation.dataflow

import com.intellij.lang.Language
import com.intellij.lang.LanguageExtension
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.slicer.SliceLanguageSupportProvider

/**
 * The providers of the IDE's data-flow analysis (the slicer), one for each language, from the
 * extension point `com.intellij.lang.sliceProvider`. The platform lookup `LanguageSlicing` reads
 * the same extension point; it is internal API in 2026.3 (not in 2025.1).
 */
internal object SliceProviders {

    private val EP_NAME = ExtensionPointName<LanguageExtensionPoint<SliceLanguageSupportProvider>>("com.intellij.lang.sliceProvider")

    private val PROVIDERS = LanguageExtension<SliceLanguageSupportProvider>(EP_NAME)

    /** The provider of [language] or of a base language of it, as `LanguageSlicing.getProvider`. */
    fun forLanguage(language: Language): SliceLanguageSupportProvider? = PROVIDERS.forLanguage(language)

    /**
     * The display names of the languages that have a provider in this IDE, sorted. With no
     * application (a unit test reads a tool description) there is no extension point: no names.
     */
    fun languageNames(): List<String> {
        if (ApplicationManager.getApplication() == null) return emptyList()
        return EP_NAME.extensionList
            .mapNotNull { Language.findLanguageByID(it.language)?.displayName }
            .distinct()
            .sorted()
    }
}
