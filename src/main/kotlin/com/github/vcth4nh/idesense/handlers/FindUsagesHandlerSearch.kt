package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.constants.UsageDrop
import com.github.vcth4nh.idesense.constants.UsageMatch
import com.github.vcth4nh.idesense.handlers.go.GoFindUsages
import com.github.vcth4nh.idesense.handlers.javascript.JavaScriptFindUsages
import com.github.vcth4nh.idesense.handlers.markdown.MarkdownFindUsages
import com.intellij.find.findUsages.CustomUsageSearcher
import com.intellij.find.findUsages.FindUsagesHandler
import com.intellij.find.findUsages.FindUsagesHandlerFactory
import com.intellij.find.findUsages.FindUsagesHandlerFactory.OperationMode
import com.intellij.find.findUsages.FindUsagesOptions
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.search.EverythingGlobalScope
import com.intellij.psi.search.ProjectAndLibrariesScope
import com.intellij.psi.search.ProjectScopeImpl
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.usageView.UsageInfo
import com.intellij.usages.Usage
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.rules.PsiElementUsage
import com.intellij.util.Processor
import java.util.concurrent.ConcurrentHashMap

/**
 * One usage: the PSI element that holds it, the file offset where the usage text starts, and its
 * mark ([UsageMatch.BASE], [UsageMatch.OVERRIDE] or [UsageMatch.DYNAMIC]). A sure usage has no mark (null).
 * [anyFile] is true for a usage that the usage view of the IDE lists also when its file is outside
 * the scope of the search: the collector then lists it with no check of its file.
 */
internal class UsageHit(val element: PsiElement, val offset: Int, val match: String? = null, val anyFile: Boolean = false)

/**
 * The rules of [provider], the provider of the language of [anchor], for each usage: the drop
 * ([SuperMethodsProvider.droppedUsageKind]) and the mark ([SuperMethodsProvider.usageMark]).
 * Each dropped position (file and offset) adds 1 to [dropped] one time. The rules also keep the
 * reference elements that gave a usage ([isFirstUsageOf]). The search can call the processor
 * from more than one thread, thus the sets are concurrent and each change of [dropped] holds its
 * lock.
 */
internal class UsageRules(
    private val provider: SuperMethodsProvider?,
    private val anchor: PsiElement,
    private val dropped: MutableMap<String, Int>?,
) {
    private val droppedPositions = ConcurrentHashMap.newKeySet<Pair<Any, Int>>()
    private val usageElements = ConcurrentHashMap.newKeySet<PsiElement>()

    /** True for the first reference of [usageElement] in the search, false for each later reference of the same element. */
    fun isFirstUsageOf(usageElement: PsiElement): Boolean = usageElements.add(usageElement)

    /** Counts a usage of [kind] that has no position in a file: each such usage adds 1 to [dropped]. */
    fun dropWithoutPosition(kind: String) {
        if (dropped != null) synchronized(dropped) { dropped.merge(kind, 1, Int::plus) }
    }

    private companion object {
        val LOG = logger<UsageRules>()
    }

    /** True when the search leaves out the usage at [usageElement] and [offset]. A provider that throws gives false. */
    fun drops(usageElement: PsiElement, offset: Int): Boolean {
        val provider = provider ?: return false
        val kind = try {
            provider.droppedUsageKind(usageElement, anchor)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.debug("SuperMethodsProvider ${provider.javaClass.name} threw on droppedUsageKind", e)
            null
        } ?: return false
        val file: Any = usageElement.containingFile?.virtualFile ?: usageElement.containingFile ?: usageElement
        if (dropped != null && droppedPositions.add(file to offset)) synchronized(dropped) { dropped.merge(kind, 1, Int::plus) }
        return true
    }

    /** The mark of [reference], a usage that is no dynamic usage, in a pass with [passMark]. A provider that throws gives [passMark]. */
    fun mark(reference: PsiReference, passMark: String?): String? {
        val provider = provider ?: return passMark
        return try {
            provider.usageMark(reference, anchor, passMark)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.debug("SuperMethodsProvider ${provider.javaClass.name} threw on usageMark", e)
            passMark
        }
    }
}

/**
 * Routes find-usages through IntelliJ's [FindUsagesHandlerFactory] extension, which gives
 * the handler of the language plugin. This gives language-plugin parity:
 * Python skeleton ↔ typeshed, Java `.class` ↔ source, Kotlin light classes, etc.
 *
 * Plain [ReferencesSearch] only finds references to the exact target PSI element, missing
 * equivalent declarations. The per-language handler's `primaryElements` / `secondaryElements`
 * expands to the full equivalence class before searching.
 *
 * The search has up to three passes (#171). The direct pass searches the symbol. The base pass
 * searches each base declaration that the symbol overrides or implements
 * ([SuperMethodsProvider.findBaseDeclarations]), because a call through a base declaration can
 * run the symbol. After each base declaration, the base pass also searches the other declarations
 * that override or implement that base declaration ([basePassTargets]), as the answer "Yes" of
 * PhpStorm does. The override pass searches each declaration that overrides or implements the
 * symbol ([SuperMethodsProvider.findOverridingDeclarations]); the Go path has no override pass.
 * The result is the union of the passes. A usage of the base pass has the mark [UsageMatch.BASE],
 * a usage of the override pass the mark [UsageMatch.OVERRIDE]. A usage of which the reference does
 * not resolve has the mark [UsageMatch.DYNAMIC] ([isDynamicReference]). A usage with no mark is a
 * sure usage of the symbol.
 *
 * The provider of the language of the symbol can change the mark of a usage that is no dynamic
 * usage ([SuperMethodsProvider.usageMark]) and can leave out a usage
 * ([SuperMethodsProvider.droppedUsageKind]). A usage that is left out never goes to the caller;
 * the search counts it one time for each position (file and offset), and the tools give the count
 * in a note: no silent drop.
 *
 * Each target (the symbol and each base and overriding declaration) first goes to
 * [SuperMethodsProvider.findDirectReferences] of the provider of its language. When the provider
 * gives references, the search of that target takes them and uses no handler (#175): the Java and
 * Kotlin handlers send the search of a member to its base declarations, so they cannot search the
 * member itself. The PHP factory asks a question for a method with a base method (#182).
 *
 * The search of the handler takes one of two paths:
 * - Go: `processElementUsages`, the search of the IDE's Find Usages action. In GoLand only
 *   this path adds the usages of the interface methods that a method implements (#130) and
 *   the usages in comments (#132); the `findReferencesToHighlight` of the Go plugin has neither.
 * - All other languages: `findReferencesToHighlight`, the path of highlight usages. Their
 *   `processElementUsages` can assert EDT (see [processReferences]).
 */
internal object FindUsagesHandlerSearch {

    private val LOG = logger<FindUsagesHandlerSearch>()

    /**
     * Finds the usages of [element], of its base declarations and of its overriding declarations,
     * and gives each one to [processor] as a [UsageHit] with its mark. The base pass also searches
     * the other overriding declarations of each base declaration, with the mark [UsageMatch.BASE]
     * ([basePassTargets]); they go to neither [baseDeclarations] nor [overridingDeclarations], and
     * a provider that throws on them gives no extra target. The base declarations go to
     * [baseDeclarations] and the base declarations that the provider leaves out on purpose
     * ([SuperMethodsProvider.skippedBaseDeclarations]) go to [skippedBases] before the search
     * starts. The overriding declarations go to [overridingDeclarations] before the direct pass,
     * only when the override pass runs (not on the Go path). When the processor returns false, the
     * whole search stops: no later target and no later pass runs.
     *
     * Before the processor, each usage goes to [SuperMethodsProvider.droppedUsageKind] of the
     * provider of the language of [element]. When it gives a kind, the processor does not get the
     * usage, and [dropped] gets 1 more for that kind when the position (file and offset) is new.
     * [dropped] gets the kinds in the order in which they first occur when it keeps the insertion
     * order. The drop does not depend on [dropped]: with null, the search also leaves the usage out.
     * A reference that is no dynamic usage gets the mark of [SuperMethodsProvider.usageMark].
     * A hook that throws changes nothing: no drop, the mark of the pass, no overriding
     * declaration, no skipped base. A cancellation leaves the search.
     *
     * For [element] and for each base and overriding declaration, the search first asks the provider of the
     * language of that target for [SuperMethodsProvider.findDirectReferences]. When the result is
     * not null, the search gives these references to [processor] and asks no factory for a handler
     * of that target: no `primaryElements`, no `secondaryElements`, no `findReferencesToHighlight`
     * and no warning. When the result is null, the search of that target takes the handler, as
     * below. A provider that throws gives null; a cancellation leaves the search.
     *
     * The handler of the direct pass comes in the mode of the IDE's Find Usages action without
     * its dialog ([OperationMode.USAGES_WITH_DEFAULT_OPTIONS], the mode of
     * `FindUsagesManager.findUsages` when `showDialog` is false) when [element] has no base
     * declaration. For a member with a base declaration, that mode asks the question "find the
     * usages of the base member?" in some languages: a dialog, which asserts EDT (#130, #171).
     * Thus the direct pass then uses [OperationMode.HIGHLIGHT_USAGES], which asks no question, and
     * the base pass gives the usages of the answer "Yes". The base pass and the override pass ask
     * for the handler of each declaration in [OperationMode.USAGES_WITH_DEFAULT_OPTIONS] first,
     * then in [OperationMode.HIGHLIGHT_USAGES]. Each handler does per-language expansion via
     * `getPrimaryElements`/`getSecondaryElements` first.
     *
     * - Go handler (`com.goide.usages.GoFindUsagesHandler`, see [GoFindUsages.isGoHandler]):
     *   `processElementUsages` with a clone of the options of the handler in the mode
     *   [OperationMode.USAGES_WITH_DEFAULT_OPTIONS], as the Find Usages action of GoLand runs it
     *   (#130, #132). The routing looks at the handler of the direct pass first: the Go factory
     *   gives a Go handler in each mode (`GoFindUsagesHandlerFactory.createFindUsagesHandlerInner`,
     *   `plugins/go-plugin/lib/intellij.go.impl.jar`, build 262.8665). Thus a factory of another
     *   language is never asked for a member with a base declaration in the mode that can ask the
     *   question. `GoFindUsagesHandler` returns one options object per project, which its Find
     *   Usages dialog also reads, so only the clones get [scope] and no text occurrences. When
     *   [element] has a base declaration and the options have the field `findBaseMethods`, the
     *   search has two passes, whatever the value of the field is in the options of the handler:
     *   the direct pass with `findBaseMethods` false, then the base pass with `findBaseMethods`
     *   true. `GoMethodFindUsagesHandler.processElementUsages` then gives the references to the
     *   interface methods first and the references to the method after them; the caller keeps
     *   the first hit at a location, so a usage of the direct pass keeps no mark.
     *   Else one pass runs with the options as they are. The mark of a hit is
     *   [UsageMatch.DYNAMIC] when `UsageInfo.isDynamicUsage` is true, or when the hit is a symbol
     *   name in a code span of a Markdown file ([MarkdownFindUsages.isDynamicUsage]). The offset
     *   of a hit is `UsageInfo.navigationOffset`, so a usage in a comment points at the word.
     * - Any other handler: `findReferencesToHighlight` — it's the code path the IDE's
     *   Ctrl+click-on-declaration and highlight-usages actions use. It hands the expanded
     *   set to [ReferencesSearch] with language-appropriate `createSearchParameters`.
     *   `processElementUsages` runs additional machinery (text occurrences, progress UI,
     *   language-specific helpers) that asserts EDT inside `JavaFindUsagesHelper` on IntelliJ
     *   2025.1. The offset of a hit is the start of the range of the reference in its element
     *   ([usageOffset]), as `UsageInfo.navigationOffset` gives it, so a method call points at the
     *   method name and not at the receiver (#307). A reference element gives at most one hit in
     *   the search, from its reference to the targets with the lowest start ([lowestReference]).
     *   A later reference of the same element gives no hit, no mark and no drop count.
     *
     * When no factory claims a target, or when no mode gives a handler, the search of that
     * target is a plain [ReferencesSearch].
     *
     * After the search of each element of a handler (each expanded target; [element] or a base
     * declaration itself on the path of [SuperMethodsProvider.findDirectReferences]), the search
     * gives the usages of the custom usage searchers for that element ([processCustomUsages]), as
     * the Find Usages action of the IDE does. This holds for [element] and for each base
     * declaration, not for an overriding declaration and not for the other overriding
     * declarations of a base declaration: the IDE runs these searchers only for the primary and
     * secondary elements of its handler. A target with no handler gets no custom usages.
     *
     * When the factory or a handler stage throws and is swallowed (see the catches below),
     * a human-readable message is added to [warnings] so callers can surface the
     * partial coverage instead of returning a silently smaller result (#81).
     */
    fun processReferences(
        project: Project,
        element: PsiElement,
        scope: SearchScope,
        processor: Processor<UsageHit>,
        warnings: MutableCollection<String>? = null,
        baseDeclarations: MutableCollection<PsiElement>? = null,
        overridingDeclarations: MutableCollection<PsiElement>? = null,
        skippedBases: MutableCollection<PsiElement>? = null,
        dropped: MutableMap<String, Int>? = null,
    ) {
        val provider = SuperMethodsProvider.EP.forLanguage(element.language)
        val bases = declarationsOf(provider, element, "findBaseDeclarations") { it.findBaseDeclarations(element) }
        baseDeclarations?.addAll(bases)
        skippedBases?.addAll(declarationsOf(provider, element, "skippedBaseDeclarations") { it.skippedBaseDeclarations(element) })
        val rules = UsageRules(provider, element, dropped)

        val directReferences = directReferencesOf(element, scope)
        val directPass: () -> Boolean = if (directReferences != null) {
            { processDirectReferences(project, element, directReferences, scope, null, true, rules, processor, warnings) }
        } else {
            val directModes =
                if (bases.isEmpty()) listOf(OperationMode.USAGES_WITH_DEFAULT_OPTIONS) else listOf(OperationMode.HIGHLIGHT_USAGES)
            val direct = createHandler(project, element, directModes)
            val directHandler = direct.handler
            if (directHandler != null && GoFindUsages.isGoHandler(directHandler)) {
                val goHandler = if (bases.isEmpty()) directHandler
                else createHandler(project, element, listOf(OperationMode.USAGES_WITH_DEFAULT_OPTIONS)).handler
                if (goHandler != null && GoFindUsages.isGoHandler(goHandler)) {
                    searchGo(goHandler, element, bases.isNotEmpty(), scope, rules, processor, warnings)
                    return
                }
            }
            { searchTarget(element, direct, scope, null, true, rules, processor, warnings) }
        }

        val overrides = declarationsOf(provider, element, "findOverridingDeclarations") { it.findOverridingDeclarations(element) }
        overridingDeclarations?.addAll(overrides)

        if (!directPass()) return
        val baseTargets = basePassTargets(element, bases, overrides) { base ->
            declarationsOf(SuperMethodsProvider.EP.forLanguage(base.language), base, "findOverridingDeclarations") {
                it.findOverridingDeclarations(base)
            }
        }
        for (target in baseTargets) {
            if (!searchDeclaration(project, target, scope, UsageMatch.BASE, target in bases, rules, processor, warnings)) return
        }
        for (override in overrides) {
            if (!searchDeclaration(project, override, scope, UsageMatch.OVERRIDE, false, rules, processor, warnings)) return
        }
    }

    /**
     * The targets of the base pass of the search of [element], in the order of the search: each
     * base declaration of [bases], then each declaration of [overridesOf] for that base declaration
     * (its overriding declarations, from the provider of its language). A declaration that is
     * [element], a base declaration, a declaration of [overrides] (the override pass searches it) or
     * a target of an earlier step is no new target. The sequence asks [overridesOf] for a base
     * declaration only after the search of that base declaration.
     *
     * This is the search of the answer "Yes" for PHP: `PhpFindUsagesHandler.processElementUsages`
     * searches each base method and each method of `checkImplementedMethods`, the methods that
     * override it (`plugins/php-impl/lib/php.jar`, build 262.8665). A provider with no overriding
     * declarations gives the base declarations only.
     */
    internal fun basePassTargets(
        element: PsiElement,
        bases: List<PsiElement>,
        overrides: List<PsiElement>,
        overridesOf: (PsiElement) -> List<PsiElement>,
    ): Sequence<PsiElement> = sequence {
        val searched = HashSet<PsiElement>()
        searched.add(element)
        searched.addAll(bases)
        searched.addAll(overrides)
        for (base in bases) {
            yield(base)
            for (other in overridesOf(base)) {
                if (searched.add(other)) yield(other)
            }
        }
    }

    /**
     * Searches [target], a base declaration or an overriding declaration of the symbol, with the
     * mark [passMark]: the direct references of the provider of its language first, else its
     * handler. The custom usage searchers run only when [customUsages] is true. False when the
     * processor stopped the search.
     */
    private fun searchDeclaration(
        project: Project,
        target: PsiElement,
        scope: SearchScope,
        passMark: String,
        customUsages: Boolean,
        rules: UsageRules,
        processor: Processor<UsageHit>,
        warnings: MutableCollection<String>?,
    ): Boolean {
        ProgressManager.checkCanceled()
        val references = directReferencesOf(target, scope)
        if (references != null) {
            return processDirectReferences(project, target, references, scope, passMark, customUsages, rules, processor, warnings)
        }
        val choice = createHandler(
            project, target, listOf(OperationMode.USAGES_WITH_DEFAULT_OPTIONS, OperationMode.HIGHLIGHT_USAGES)
        )
        return searchTarget(target, choice, scope, passMark, customUsages, rules, processor, warnings)
    }

    /**
     * Language hook for the DYNAMIC mark: true when the usage of [reference] is a dynamic usage.
     * [targets] are the elements that the handler searches.
     *
     * The rule of the platform: `UsageInfo(PsiReference)` sets `myDynamicUsage` to
     * `multiResolve(false).length == 0` for a [PsiPolyVariantReference], else to
     * `resolve() == null` (`com.intellij.usageView.UsageInfo`, `lib/intellij.platform.core.jar`,
     * build 262.8665). `NonCodeUsageGroupingRule` puts a usage with `isDynamicUsage()` into the
     * group "Dynamic usages" (`lib/intellij.platform.usageView.impl.jar`).
     *
     * The rule of WebStorm for a reference in a JavaScript dialect file
     * ([JavaScriptFindUsages.isDynamicUsage]) also gives true. The rule of the Markdown plugin for
     * a symbol name in a code span of a Markdown file ([MarkdownFindUsages.isDynamicUsage]) also
     * gives true. The search asks the JavaScript check first, then the Markdown check, then the
     * platform rule. The two checks stop at once for other files, and the platform rule resolves
     * the reference. An exception gives false.
     */
    internal fun isDynamicReference(reference: PsiReference, targets: Collection<PsiElement>): Boolean =
        try {
            JavaScriptFindUsages.isDynamicUsage(reference, targets) == true ||
                MarkdownFindUsages.isDynamicUsage(reference.element) ||
                if (reference is PsiPolyVariantReference) reference.multiResolve(false).isEmpty()
                else reference.resolve() == null
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (_: Throwable) {
            false
        }

    /**
     * The declarations that [find] gives for [element] from [provider], the provider of its
     * language (the base, skipped base or overriding declarations, named by [hook]): not [element]
     * itself, only valid elements, each one time, in the order of the provider. Empty when no
     * provider is registered or when the provider throws.
     */
    private fun declarationsOf(
        provider: SuperMethodsProvider?,
        element: PsiElement,
        hook: String,
        find: (SuperMethodsProvider) -> List<PsiElement>,
    ): List<PsiElement> {
        if (provider == null) return emptyList()
        val found = try {
            find(provider)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.debug("SuperMethodsProvider ${provider.javaClass.name} threw on $hook", e)
            return emptyList()
        }
        return found.filter { it != element && it.isValid }.distinct()
    }

    /**
     * The references to [target] itself from [SuperMethodsProvider.findDirectReferences] of the
     * provider of the language of [target]. Null when no provider is registered, when the provider
     * gives null or when it throws: the search of [target] then takes the find-usages handler.
     */
    private fun directReferencesOf(target: PsiElement, scope: SearchScope): Collection<PsiReference>? {
        val provider = SuperMethodsProvider.EP.forLanguage(target.language) ?: return null
        return try {
            provider.findDirectReferences(target, scope)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.debug("SuperMethodsProvider ${provider.javaClass.name} threw on findDirectReferences", e)
            null
        }
    }

    /**
     * Gives each reference of [references], the direct references of [target], to [processor] with
     * the mark [UsageMatch.DYNAMIC] or the mark of [rules] for [passMark]. Then, when
     * [customUsages] is true, the usages of the custom usage searchers for [target]. Their options
     * come from the handler of [target] in the mode [OperationMode.HIGHLIGHT_USAGES], which asks no
     * question. For a method, the Java and PHP factories give in this mode the handler that the
     * Find Usages action gets for a method with no base method: `new JavaFindUsagesHandler(element,
     * factory)` in each mode, `new PhpFindUsagesHandler(element, factory)` (build 263.7307). No
     * handler gives no custom usages; when the factory throws, [warnings] names it. False when the
     * processor stopped the search.
     */
    private fun processDirectReferences(
        project: Project,
        target: PsiElement,
        references: Collection<PsiReference>,
        scope: SearchScope,
        passMark: String?,
        customUsages: Boolean,
        rules: UsageRules,
        processor: Processor<UsageHit>,
        warnings: MutableCollection<String>?,
    ): Boolean {
        val targets = listOf(target)
        for (ref in references) {
            if (!processReference(ref, targets, passMark, rules, processor)) return false
        }
        if (!customUsages) return true
        val choice = createHandler(project, target, listOf(OperationMode.HIGHLIGHT_USAGES))
        val handler = choice.handler
        if (handler == null) {
            val failure = choice.failure
            if (failure != null && choice.factory != null) {
                LOG.warn("FindUsagesHandlerFactory ${choice.factory.javaClass.name} threw while creating handler", failure)
                if (warnings != null) {
                    val message = "Find-usages handler factory ${warningClassName(choice.factory.javaClass)} threw while creating the handler; " +
                        "skipped the custom usage searchers — usages may be incomplete."
                    if (message !in warnings) warnings.add(message)
                }
            }
            return true
        }
        val options = customSearchOptions(handler, scope, warnings) ?: return true
        return processCustomUsages(target, options, passMark, rules, processor, warnings)
    }

    /**
     * The handler for one target: [handler] is null when no factory claims the target or when no
     * mode gives a handler. [failure] is the first exception of a mode, null when no mode threw.
     */
    private class HandlerChoice(
        val factory: FindUsagesHandlerFactory?,
        val handler: FindUsagesHandler?,
        val failure: Throwable?,
    )

    /**
     * Asks the first factory that can find the usages of [target] for a handler in each mode of
     * [modes], in turn. The first handler that is not null and not [FindUsagesHandler.NULL_HANDLER]
     * wins. A mode that throws is skipped.
     */
    private fun createHandler(project: Project, target: PsiElement, modes: List<OperationMode>): HandlerChoice {
        val factory = FindUsagesHandlerFactory.EP_NAME.getExtensions(project)
            .firstOrNull { safeCanFindUsages(it, target) } ?: return HandlerChoice(null, null, null)
        var failure: Throwable? = null
        for (mode in modes) {
            val handler = try {
                factory.createFindUsagesHandler(target, mode)
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: LinkageError) {
                throw e
            } catch (e: Throwable) {
                LOG.debug("FindUsagesHandlerFactory ${factory.javaClass.name} threw while creating handler in mode $mode", e)
                if (failure == null) failure = e
                null
            }
            if (handler != null && handler !== FindUsagesHandler.NULL_HANDLER) return HandlerChoice(factory, handler, failure)
        }
        return HandlerChoice(factory, null, failure)
    }

    /**
     * Searches [target] with the handler of [choice] (the path of the languages other than Go)
     * and gives each hit the mark [UsageMatch.DYNAMIC] or the mark of [rules] for [passMark].
     * When [customUsages] is true and a handler is available, the usages of the custom usage
     * searchers for each expanded target follow the references of that target. False when the
     * processor stopped the search.
     */
    private fun searchTarget(
        target: PsiElement,
        choice: HandlerChoice,
        scope: SearchScope,
        passMark: String?,
        customUsages: Boolean,
        rules: UsageRules,
        processor: Processor<UsageHit>,
        warnings: MutableCollection<String>?,
    ): Boolean {
        val handler = choice.handler
        if (handler == null) {
            val failure = choice.failure
            if (failure != null && choice.factory != null) {
                LOG.warn("FindUsagesHandlerFactory ${choice.factory.javaClass.name} threw while creating handler", failure)
                if (warnings != null) {
                    val message = "Find-usages handler factory ${warningClassName(choice.factory.javaClass)} threw while creating the handler; " +
                        "searched the references to the anchor element only — usages may be incomplete."
                    if (message !in warnings) warnings.add(message)
                }
            }
            val targets = listOf(target)
            return ReferencesSearch.search(target, scope).forEach(Processor { ref ->
                processReference(ref, targets, passMark, rules, processor)
            })
        }

        val targets = expandedTargets(handler, target, warnings)
        val customOptions = if (customUsages) customSearchOptions(handler, scope, warnings) else null
        for (expandedTarget in targets) {
            ProgressManager.checkCanceled()
            if (!expandedTarget.isValid) continue
            val refs = try {
                handler.findReferencesToHighlight(expandedTarget, scope)
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: LinkageError) {
                throw e
            } catch (e: Throwable) {
                LOG.warn("FindUsagesHandler ${handler.javaClass.name} threw on findReferencesToHighlight", e)
                addStageWarning(warnings, handler, "findReferencesToHighlight", "skipped a search target")
                emptyList()
            }
            for (ref in refs) {
                if (!processReference(ref, targets, passMark, rules, processor)) return false
            }
            if (customOptions != null && !processCustomUsages(expandedTarget, customOptions, passMark, rules, processor, warnings)) {
                return false
            }
        }
        return true
    }

    private fun processReference(
        ref: PsiReference,
        targets: Collection<PsiElement>,
        passMark: String?,
        rules: UsageRules,
        processor: Processor<UsageHit>,
    ): Boolean {
        val refElement = ref.element
        if (!refElement.isValid) return true
        if (!rules.isFirstUsageOf(refElement)) return true
        val usageRef = lowestReference(ref, targets)
        val offset = usageOffset(usageRef)
        if (rules.drops(refElement, offset)) return true
        val match = if (isDynamicReference(usageRef, targets)) UsageMatch.DYNAMIC else rules.mark(usageRef, passMark)
        return processor.process(UsageHit(refElement, offset, match))
    }

    /**
     * The reference that gives the usage of the element of [reference]: of [reference] and the other
     * references of the same element to one of [targets], the one with the lowest start. One element
     * gives one usage ([UsageRules.isFirstUsageOf]), and this choice does not depend on the order in
     * which the search gives the references. A JSX element has a reference at the open tag name and
     * one at the close tag name; Find Usages of WebStorm shows the element one time and goes to the
     * open tag name. Only an element with more than one reference asks [targets]
     * (`PsiReference.isReferenceTo`), and only for a reference that starts before [reference]. An
     * exception gives [reference].
     */
    internal fun lowestReference(reference: PsiReference, targets: Collection<PsiElement>): PsiReference =
        try {
            val references = reference.element.references
            if (references.size < 2) reference
            else {
                val start = reference.rangeInElement.startOffset
                references.filter { other -> other.rangeInElement.startOffset < start && targets.any { other.isReferenceTo(it) } }
                    .minByOrNull { it.rangeInElement.startOffset } ?: reference
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (_: Throwable) {
            reference
        }

    /**
     * The file offset of the usage of [reference]: the start of its range in its element, the offset
     * that Find Usages goes to. `UsageInfo(PsiReference)` stores `getRangeInElement()`, and
     * `UsageInfo.getNavigationOffset()` gives the start of that range in the file
     * (`com.intellij.usageView.UsageInfo`, `lib/util-8.jar`, build IC-251.26927.53). The element
     * can be more than the name: for a PHP method call it is the whole call with its receiver, for
     * a Java method reference `Counter::next` it starts at `Counter` (#307). This function makes no
     * `UsageInfo`, which would resolve the reference again and make smart pointers. An element with
     * no text range (`LightElement.getTextRange` gives null) gives its `textOffset`.
     */
    internal fun usageOffset(reference: PsiReference): Int {
        val element = reference.element
        val range = element.textRange ?: return element.textOffset
        return range.startOffset + reference.rangeInElement.startOffset
    }

    /**
     * The Go path: `processElementUsages` of [handler] on each expanded target, in one pass or in
     * two passes (see [processReferences]). The drop of [rules] applies to `UsageInfo.element`.
     */
    private fun searchGo(
        handler: FindUsagesHandler,
        element: PsiElement,
        hasBases: Boolean,
        scope: SearchScope,
        rules: UsageRules,
        processor: Processor<UsageHit>,
        warnings: MutableCollection<String>?,
    ) {
        val targets = expandedTargets(handler, element, warnings)
        // Never mutate the options object of the handler: GoLand shares it with its dialog.
        val handlerOptions = handler.findUsagesOptions
        fun passOptions(findBaseMethods: Boolean?): FindUsagesOptions = handlerOptions.clone().also {
            it.searchScope = scope
            it.isSearchForTextOccurrences = false
            if (findBaseMethods != null) GoFindUsages.setFindBaseMethods(it, findBaseMethods)
        }
        val options = passOptions(null)
        // setFindBaseMethods is false when the options have no field findBaseMethods: the options stay as they are.
        val passes: List<Pair<FindUsagesOptions, String?>> =
            if (hasBases && GoFindUsages.setFindBaseMethods(options, false)) listOf(options to null, passOptions(true) to UsageMatch.BASE)
            else listOf(options to null)

        for ((passOptions, passMark) in passes) {
            for (target in targets) {
                ProgressManager.checkCanceled()
                if (!target.isValid) continue
                // The caller's processor runs inside processElementUsages. Its exception goes to
                // the caller, as on the highlight path; only an exception of the handler is a stage warning.
                var callerFailure: Throwable? = null
                val completed = try {
                    handler.processElementUsages(target, Processor<UsageInfo> { info ->
                        val usageElement = info.element
                        val offset = info.navigationOffset
                        if (usageElement == null || !usageElement.isValid || offset < 0) true
                        else try {
                            if (rules.drops(usageElement, offset)) true
                            else {
                                val dynamic = info.isDynamicUsage || MarkdownFindUsages.isDynamicUsage(usageElement)
                                val match = if (dynamic) UsageMatch.DYNAMIC else passMark
                                processor.process(UsageHit(usageElement, offset, match))
                            }
                        } catch (e: Throwable) {
                            callerFailure = e
                            throw e
                        }
                    }, passOptions)
                } catch (e: ProcessCanceledException) {
                    throw e
                } catch (e: LinkageError) {
                    throw e
                } catch (e: Throwable) {
                    callerFailure?.let { throw it }
                    LOG.warn("FindUsagesHandler ${handler.javaClass.name} threw on processElementUsages", e)
                    addStageWarning(warnings, handler, "processElementUsages", "skipped a search target")
                    true
                }
                if (!completed) return
                if (!processCustomUsages(target, passOptions, passMark, rules, processor, warnings)) return
            }
        }
    }

    /**
     * The options of the custom usage searchers for the elements of [handler]: a clone of the
     * options of the handler with [scope] and with no text occurrences, as on the Go path. Null
     * when the handler throws; [warnings] then names it.
     */
    private fun customSearchOptions(
        handler: FindUsagesHandler,
        scope: SearchScope,
        warnings: MutableCollection<String>?,
    ): FindUsagesOptions? =
        try {
            // Never mutate the options object of the handler: a factory can share it with its dialog.
            handler.findUsagesOptions.clone().also {
                it.searchScope = scope
                it.isSearchForTextOccurrences = false
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.warn("FindUsagesHandler ${handler.javaClass.name} threw on findUsagesOptions", e)
            addStageWarning(warnings, handler, "findUsagesOptions", "skipped the custom usage searchers")
            null
        }

    /**
     * Gives the usages of each [CustomUsageSearcher] for [target] to [processor]. The Find Usages
     * action runs each searcher for each primary and secondary element of the handler, after the
     * search of the handler for that element, with the options of the search, and gives each
     * usage to the usage view; it removes no usage that the handler also gave
     * (`FindUsagesManager.createUsageSearcher`, `lib/intellij.platform.lang.impl.jar`, build
     * 263.7307). The caller keeps the first hit at a location, so a usage at the location of an
     * earlier hit gives no new row.
     *
     * The location of a usage is the element of a [PsiElementUsage] and [Usage.getNavigationOffset];
     * a [UsageInfo2UsageAdapter] takes it from its [UsageInfo]. A usage with no valid element in a
     * file, or with no offset in that file, adds 1 to [UsageDrop.CUSTOM_NO_POSITION] in [rules]. A
     * usage of which the [UsageInfo] is a dynamic usage has the mark [UsageMatch.DYNAMIC], each
     * other usage [passMark]. The drop of [rules] applies as on the Go path. For a scope of the
     * classes that `UsageViewManagerImpl.isInScope` accepts with no check of the file (lines 371-393,
     * build 263.7307), each hit has [UsageHit.anyFile]: the usage view lists a [PsiElementUsage]
     * with an element whatever its file is.
     *
     * A searcher that throws adds a warning, and the next searcher runs, as in the IDE; a
     * cancellation leaves the search, and an exception of [processor] goes to the caller. False
     * when the processor stopped the search: later usages of the searcher then go to no processor.
     */
    private fun processCustomUsages(
        target: PsiElement,
        options: FindUsagesOptions,
        passMark: String?,
        rules: UsageRules,
        processor: Processor<UsageHit>,
        warnings: MutableCollection<String>?,
    ): Boolean {
        val anyFile = options.searchScope.let { it is ProjectScopeImpl || it is ProjectAndLibrariesScope || it is EverythingGlobalScope }
        for (searcher in CustomUsageSearcher.EP_NAME.extensionList) {
            ProgressManager.checkCanceled()
            var stopped = false
            var callerFailure: Throwable? = null
            try {
                searcher.processElementUsages(target, Processor<Usage> { usage ->
                    if (stopped) return@Processor false
                    val hit = customUsageHit(usage, passMark, anyFile, rules) ?: return@Processor true
                    val more = try {
                        processor.process(hit)
                    } catch (e: Throwable) {
                        callerFailure = e
                        throw e
                    }
                    if (!more) stopped = true
                    more
                }, options)
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: LinkageError) {
                throw e
            } catch (e: Throwable) {
                callerFailure?.let { throw it }
                LOG.warn("CustomUsageSearcher ${searcher.javaClass.name} threw", e)
                if (warnings != null) {
                    val message = "Custom usage searcher ${warningClassName(searcher.javaClass)} threw " +
                        "${warningClassName(e.javaClass)}; its remaining usages were skipped — usages may be incomplete."
                    if (message !in warnings) warnings.add(message)
                }
            }
            if (stopped) return false
        }
        return true
    }

    /**
     * The hit of [usage], a usage of a custom usage searcher (see [processCustomUsages]). Null
     * when [rules] drops the usage, and when the usage has no position: then [rules] counts it.
     */
    private fun customUsageHit(usage: Usage, passMark: String?, anyFile: Boolean, rules: UsageRules): UsageHit? {
        val element = (usage as? PsiElementUsage)?.element?.takeIf { it.isValid }
        val offset = usage.navigationOffset
        val file = element?.containingFile
        if (element == null || file == null || file.virtualFile == null || offset !in 0..file.textLength) {
            rules.dropWithoutPosition(UsageDrop.CUSTOM_NO_POSITION)
            return null
        }
        if (rules.drops(element, offset)) return null
        val dynamic = (usage as? UsageInfo2UsageAdapter)?.usageInfo?.isDynamicUsage == true
        return UsageHit(element, offset, if (dynamic) UsageMatch.DYNAMIC else passMark, anyFile)
    }

    /**
     * The targets of [handler]: its primary and secondary elements, each one time. When a stage
     * throws, [warnings] gets a message and the search uses [anchor] for the primary elements or
     * no secondary element.
     */
    private fun expandedTargets(
        handler: FindUsagesHandler,
        anchor: PsiElement,
        warnings: MutableCollection<String>?,
    ): List<PsiElement> {
        // `getPrimaryElements`/`getSecondaryElements` can show modal UI on some handlers
        // (e.g. JavaFindUsagesHandler for PsiMethod triggers SuperMethodWarningUtil dialogs,
        // PsiParameter triggers ProgressManager.runProcessWithProgressSynchronously).
        // Both assert EDT. Fall back to the original element when expansion fails.
        val primary = try {
            handler.primaryElements.toList()
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.warn("FindUsagesHandler ${handler.javaClass.name} threw on primaryElements", e)
            addStageWarning(warnings, handler, "primaryElements", "searched the anchor element only")
            listOf(anchor)
        }
        val secondary = try {
            handler.secondaryElements.toList()
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (e: Throwable) {
            LOG.warn("FindUsagesHandler ${handler.javaClass.name} threw on secondaryElements", e)
            addStageWarning(warnings, handler, "secondaryElements", "secondary targets skipped")
            emptyList()
        }
        return (primary + secondary).distinct()
    }

    private fun addStageWarning(
        warnings: MutableCollection<String>?,
        handler: FindUsagesHandler,
        stage: String,
        consequence: String
    ) {
        if (warnings == null) return
        val message =
            "Find-usages handler ${warningClassName(handler.javaClass)} threw on $stage; $consequence — usages may be incomplete."
        if (message !in warnings) warnings.add(message)
    }

    /**
     * The name of [type] in a warning: its simple name. An anonymous class has an empty simple
     * name, so it gives its name without the package, for example `PyFindUsagesHandlerFactory$1`
     * (#206).
     */
    internal fun warningClassName(type: Class<*>): String =
        type.simpleName.ifEmpty { type.name.substringAfterLast('.') }

    private fun safeCanFindUsages(factory: FindUsagesHandlerFactory, element: PsiElement): Boolean =
        try {
            factory.canFindUsages(element)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            throw e
        } catch (_: Throwable) {
            false
        }
}
