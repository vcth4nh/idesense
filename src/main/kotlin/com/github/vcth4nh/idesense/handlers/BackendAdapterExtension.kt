package com.github.vcth4nh.idesense.handlers

import com.intellij.lang.Language
import com.intellij.lang.LanguageExtension
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.application.ApplicationInfo

/**
 * The first IDE baseline in which the Nova adapters run: CLion 2026.2. The adapters (module
 * `idesense.clion.nova`) call the CLion Nova API of the build that the plugin compiles against,
 * CL-262.8665.321, and they are tested on CL-262.8665.321 and CL-263.8311.200 only. An older
 * CLion can lack a class member that they call.
 */
internal const val FIRST_NOVA_BASELINE = 262

/** The package of the Nova adapters (`idesense.clion.nova.xml`). */
internal const val NOVA_ADAPTER_PACKAGE = "com.github.vcth4nh.idesense.handlers.cpp."

/** True when the Nova adapters run in an IDE whose baseline version is [baselineVersion]. */
internal fun novaAdaptersRunIn(baselineVersion: Int): Boolean = baselineVersion >= FIRST_NOVA_BASELINE

private val novaAdaptersRun: Boolean by lazy { novaAdaptersRunIn(ApplicationInfo.getInstance().build.baselineVersion) }

/**
 * The extension point of a backend adapter: the engine of a language whose declarations are not in
 * the frontend PSI (C/C++ in CLion Nova). Below [FIRST_NOVA_BASELINE] a lookup gives no Nova
 * adapter, so the tool takes the path of a language with no adapter. The check reads the class name
 * of each registration, so no class of a Nova adapter loads. An adapter that code registers
 * (`addExplicitExtension`, as the tests do) is no Nova adapter and stays in use.
 */
internal class BackendAdapterExtension<T : Any>(name: String) : LanguageExtension<T>(name) {
    override fun forLanguage(language: Language): T? = if (hidesNovaAdapter(language)) null else super.forLanguage(language)

    /** True below [FIRST_NOVA_BASELINE] when a Nova adapter is registered for [language] or for a base language of it. */
    private fun hidesNovaAdapter(language: Language): Boolean {
        if (novaAdaptersRun) return false
        val ids = generateSequence(language) { it.baseLanguage }.mapTo(HashSet()) { it.id }
        return extensions.any { registration ->
            registration.key in ids &&
                (registration as? LanguageExtensionPoint<*>)?.implementationClass.orEmpty().startsWith(NOVA_ADAPTER_PACKAGE)
        }
    }
}
