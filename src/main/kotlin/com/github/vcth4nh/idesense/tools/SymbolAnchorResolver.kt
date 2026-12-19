package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.handlers.PopupFaithfulSymbolSearch
import com.github.vcth4nh.idesense.handlers.withPopupSearch
import com.github.vcth4nh.idesense.handlers.PopupSearchResult
import com.github.vcth4nh.idesense.handlers.SameNameSymbolOrder
import com.github.vcth4nh.idesense.handlers.SearchItemProvider
import com.github.vcth4nh.idesense.handlers.SymbolData
import com.github.vcth4nh.idesense.handlers.SymbolDataConverter
import com.github.vcth4nh.idesense.handlers.displayLanguageName
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
import com.github.vcth4nh.idesense.util.ClassResolver
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import java.lang.reflect.InvocationTargetException

/** Outcome of [SymbolAnchorResolver.resolve]. */
internal sealed interface SymbolResolution {
    data class Resolved(val element: PsiElement) : SymbolResolution
    data class SearchLocation(val symbol: String, val language: String, val position: SemanticPosition?) : SymbolResolution {
        val message = "This tool cannot analyze the $language declaration of '$symbol' from its search location."
    }

    /**
     * [candidates] holds the first matches. [totalMatches] is the number of all matches, or a
     * minimum when [searchWasCut] says that the search stopped at its limit.
     */
    data class Ambiguous(
        val candidates: List<SymbolMatch>,
        val totalMatches: Int = candidates.size,
        val searchWasCut: Boolean = false,
    ) : SymbolResolution {
        /** The match count for the message of a tool, for example "107 matches, the first 10 are listed". */
        val matchCount: String
            get() = when {
                searchWasCut -> "$totalMatches or more matches, the first ${candidates.size} are listed"
                totalMatches > candidates.size -> "$totalMatches matches, the first ${candidates.size} are listed"
                else -> "$totalMatches matches"
            }

        /**
         * The first qualified name of a candidate that selects no single candidate: two or more
         * candidates have it, or it is [symbol], the text that gave this list (#448). Null when the
         * name of each candidate selects it.
         */
        fun nameThatSelectsNoCandidate(symbol: String): String? {
            val names = candidates.mapNotNull { it.qualifiedName }
            return names.firstOrNull { name -> name == symbol || names.count { it == name } > 1 }
        }

        /** The message of a tool for this list, which the tool got for [symbol]. */
        fun message(symbol: String): String = ErrorMessages.ambiguousSymbol(symbol, matchCount, nameThatSelectsNoCandidate(symbol))
    }
    data object NotFound : SymbolResolution
}

/**
 * Resolves a symbol name to its declaration: exact qualified-name lookup first
 * (ClassResolver, so library FQNs work), then the Go to Symbol popup stack. From the popup it
 * takes each item whose name is the name in the query, wherever the popup ranks it
 * ([PopupFaithfulSymbolSearch.searchExactName], #131). An item with the case of the query wins
 * ([exactCaseFirst]).
 *
 * Shared by ide_explain_symbol (#41), the ide_type_hierarchy className shortcut (#59) and
 * the symbol anchor of ide_call_hierarchy / ide_find_usages (#40). Call inside a read action.
 *
 * Four provider quirks are corrected on the exact-name path:
 * - A file or directory hit (the Java provider's last fallback resolves paths) is not a symbol and
 *   falls through to the popup.
 * - A qualified method name without a parameter list that has same-name overloads returns the
 *   overloads as candidates instead of the provider's first element.
 * - The Java provider returns a field before it looks at the methods with the same name (#448). A
 *   name without a parameter list returns the field and these methods as candidates.
 * - A name with a parameter list never resolves to a field: the resolver runs the method branch
 *   of the provider without the field, so it selects a method or finds nothing (#448).
 */
internal object SymbolAnchorResolver {
    internal const val MAX_CANDIDATES = 10

    /** The popup search stops at this number of different items with the exact name. */
    internal const val MAX_EXACT_MATCHES = 200

    private data class Match(val element: PsiElement, val data: SymbolData)

    /**
     * The result of [search] for the name in the case of the query. When no item has that case,
     * the result for the name in any case. So the field `handler` is not the type `Handler`
     * (#131), and a name of a language that ignores case is found: the PHP class `Shape` as
     * `shape`.
     */
    internal fun exactCaseFirst(search: (ignoreCase: Boolean) -> PopupSearchResult): PopupSearchResult =
        search(false).takeIf { it.candidates.isNotEmpty() } ?: search(true)

    /**
     * The platform matches the qualifier of the query as a pattern against the full name of an item,
     * and the exact-name filter compares only the name of an item with the text after the last
     * separator. So the query `a::plugin::Plugin` can also accept the item
     * `b::plugin_timings::Kind::Plugin` (#273). When the query has a qualifier and several items
     * stay, keep the items whose printed qualified name equals the query. When no item has that
     * name, keep the items whose printed name has the owner of the query ([ownerOf]): a Java
     * member prints as `demo.Greeter#greet` and a PHP member as `\Demo\Ticket::code`, so the query
     * `demo.Greeter.greet` or `\Demo\Ticket.code` equals no printed name (#447, #479). When no item
     * has that owner either (the path of a re-export), keep all items. The case counts: in Rust a
     * module and a type can differ only in case. For a PHP field name (`\Demo\Ticket::$code`, or
     * `Ticket::$code`), these rules run only on the items that print as a PHP field, also when one
     * item stays: the popup got the name with no `$` ([popupPattern]), so it also gives a method
     * or a constant with the name of the field (#483).
     */
    internal fun <T> keepExactQualifiedName(
        matches: List<T>,
        query: String,
        isQualifiedQuery: Boolean,
        qualifiedNameOf: (T) -> String?,
    ): List<T> {
        val items = if (PHP_FIELD_SEPARATOR !in query) matches
            else matches.filter { qualifiedNameOf(it)?.contains(PHP_FIELD_SEPARATOR) == true }
        if (!isQualifiedQuery || items.size < 2) return items
        val exact = items.filter { qualifiedNameOf(it) == query }
        if (exact.isNotEmpty()) return exact
        val owner = ownerOf(query).ifEmpty { return items }
        return items.filter { qualifiedNameOf(it)?.let(::ownerOf) == owner }.ifEmpty { items }
    }

    /**
     * The text before the member name, with `#` and `::` read as `.` and with no parameter list:
     * `demo.Greeter` for `demo.Greeter#greet(int)` and for `demo.Greeter.greet`, `\Demo\Ticket` for
     * `\Demo\Ticket::$code` and for `\Demo\Ticket.code`. Empty for a name with no `#`, no `::` and no
     * `.`. The popup has already compared the member name, and the printed name of a member can end
     * with another name: a Kotlin property prints as the name of its getter (`demo.KVerifier#getKey`).
     */
    private fun ownerOf(name: String): String =
        name.substringBefore('(').replace("::", ".").replace('#', '.').substringBeforeLast('.', "")

    /** The text between the class name and the field name in the printed name of a PHP field. */
    private const val PHP_FIELD_SEPARATOR = "::\$"

    /**
     * The pattern of the popup search for [symbol]. A PHP field prints as `\Demo\Ticket::$code`:
     * `PhpQualifiedNameProvider.getQualifiedName` gives the FQN of the field, `\Demo\Ticket.$code`,
     * with `::` for the `.`. Its reverse lookup (`qualifiedNameToElement`) and the popup take no `$`:
     * they know the field by its name with no `$`. So the popup gets `\Demo\Ticket::code`, and
     * [keepExactQualifiedName] keeps only the fields (#483). Another name stays as it is.
     */
    internal fun popupPattern(symbol: String): String = symbol.replace(PHP_FIELD_SEPARATOR, "::")

    fun resolve(project: Project, symbol: String): SymbolResolution {
        val scope = BuiltInSearchScopeResolver.resolveGlobalScope(project, BuiltInSearchScope.PROJECT_FILES)

        val exact = ClassResolver.findClassByName(project, symbol)
        if (exact != null && exact !is PsiFileSystemItem) {
            if ('(' in symbol && isMember(exact) && !ClassLikePsi.isMethodLike(exact)) {
                javaMethodByParameterList(project, symbol)?.let { return it }
            }
            sameNameDeclarations(exact, symbol, project, scope)?.let { return it }
            return declaration(exact, symbol)
        }

        return withPopupSearch(project) { disposable ->
            val popup = exactCaseFirst { ignoreCase ->
                PopupFaithfulSymbolSearch.searchExactName(project, popupPattern(symbol), scope, MAX_EXACT_MATCHES, ignoreCase, disposable)
            }
            val matches = popup.candidates
                .mapNotNull { candidate ->
                    val data = SymbolDataConverter.convert(candidate.item, project, scope) ?: return@mapNotNull null
                    val element = candidate.item as? PsiElement ?: extractPsiElement(candidate.item) ?: return@mapNotNull null
                    Match(element, data)
                }
                .distinctBy { it.data.searchKey() }
                .let { keepExactQualifiedName(it, symbol, popup.isQualifiedQuery) { match -> match.data.qualifiedName } }

            when (matches.size) {
                0 -> SymbolResolution.NotFound
                1 -> matches.single().let { declaration(it.element, symbol, it.data) }
                else -> ambiguous(matches, searchWasCut = popup.candidates.size >= MAX_EXACT_MATCHES)
            }
        }
    }

    private fun declaration(element: PsiElement, symbol: String, matched: SymbolMatch? = null): SymbolResolution {
        val provider = SearchItemProvider.forItem(element)
        if (provider?.shortName(element) != null) {
            val match = matched ?: provider.match(element)
            val source = element.containingFile
            val position = source.virtualFile?.let { SemanticPosition.from(it, match?.line, match?.column) }
            return SymbolResolution.SearchLocation(symbol, displayLanguageName(source.language.id, source.language.displayName), position)
        }
        return SymbolResolution.Resolved(element)
    }

    /**
     * The same-name method-like siblings of a qualified-name hit given without a parameter list:
     * the overloads of a method (`demo.Quirks#parse`), or the methods with the name of a field
     * (`demo.Verifier#key`, #448). The provider picked one of them silently, so report them all. A
     * pattern with a parameter list (`demo.Quirks#parse(java.lang.String)`) selects exactly. A symbol
     * that does not end with the name of the hit names another declaration: `demo.KVerifier#getKey`
     * names the getter of the Kotlin property `key`, which no function shares.
     */
    private fun sameNameDeclarations(hit: PsiElement, symbol: String, project: Project, scope: GlobalSearchScope): SymbolResolution? {
        if (symbol.contains('(') || !isMember(hit) || !endsWithNameOf(symbol, hit)) return null
        val siblings = methodLikeSiblings(hit)
        if (siblings.isEmpty()) return null
        val matches = (listOf(hit) + siblings).mapNotNull { element ->
            val item = element as? NavigationItem ?: return@mapNotNull null
            SymbolDataConverter.convert(item, project, scope)?.let { Match(element, it) }
        }
        return if (matches.size > 1) ambiguous(matches) else null
    }

    /**
     * A class is no member that shares its name with a method. The provider can also give a class
     * for a constructor name: the default constructor of a Kotlin class with no constructor in the
     * source leads to the class (`demo.KPlain#KPlain()`).
     */
    private fun isMember(hit: PsiElement): Boolean = !ClassLikePsi.isClassLike(hit)

    /** True when the last name in [symbol] is the name of [hit]. */
    private fun endsWithNameOf(symbol: String, hit: PsiElement): Boolean {
        val name = (hit as? PsiNamedElement)?.name ?: return false
        return symbol.endsWith(name) && symbol.getOrNull(symbol.length - name.length - 1)?.let(Character::isJavaIdentifierPart) != true
    }

    private fun methodLikeSiblings(hit: PsiElement): List<PsiElement> {
        val name = (hit as? PsiNamedElement)?.name ?: return emptyList()
        return hit.parent?.children.orEmpty().filter {
            it !== hit && it is PsiNamedElement && it.name == name && ClassLikePsi.isMethodLike(it)
        }
    }

    /**
     * A name with a parameter list names a method, but the Java provider returns a field with the
     * member name before it looks at the methods (#448). This runs the method branch of
     * `JavaQualifiedNameProvider.qualifiedNameToElement` without the field: the class of the text
     * before the `#` (`JavaPsiFacade.findClass` in all scope), then the first method of
     * `findMethodsByName(member, false)` whose parameter list equals the text from the `(`. The
     * result is the navigation element of the method, as [ClassResolver.findClassByName] gives it:
     * the record component for the accessor of a record, the Kotlin function for a method of a
     * light class. No such method gives `NotFound`. Null when the lookup cannot run: no `#` before
     * the `(`, no Java PSI, or no class with that name.
     */
    private fun javaMethodByParameterList(project: Project, symbol: String): SymbolResolution? {
        val hash = symbol.indexOf('#')
        val open = symbol.indexOf('(', hash)
        if (hash < 0 || open < 0) return null
        val facade = javaPsiFacadeClass ?: return null
        val psiClass = psiClassClass ?: return null
        return reflectively {
            val instance = facade.getMethod("getInstance", Project::class.java).invoke(null, project)
            val owner = facade.getMethod("findClass", String::class.java, GlobalSearchScope::class.java)
                .invoke(instance, symbol.substring(0, hash), GlobalSearchScope.allScope(project)) ?: return null
            val methods = psiClass.getMethod("findMethodsByName", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(owner, symbol.substring(hash + 1, open), false) as Array<*>
            val parameterList = symbol.substring(open)
            val method = methods.filterIsInstance<PsiElement>().firstOrNull { javaParameterList(it) == parameterList }
            method?.let { SymbolResolution.Resolved(it.navigationElement) } ?: SymbolResolution.NotFound
        }
    }

    private val javaPsiFacadeClass: Class<*>? by lazy { loadClass("com.intellij.psi.JavaPsiFacade") }
    private val psiClassClass: Class<*>? by lazy { loadClass("com.intellij.psi.PsiClass") }
    private val psiMethodClass: Class<*>? by lazy { loadClass("com.intellij.psi.PsiMethod") }
    private val psiParameterListClass: Class<*>? by lazy { loadClass("com.intellij.psi.PsiParameterList") }
    private val psiVariableClass: Class<*>? by lazy { loadClass("com.intellij.psi.PsiVariable") }
    private val psiTypeClass: Class<*>? by lazy { loadClass("com.intellij.psi.PsiType") }

    private fun loadClass(name: String): Class<*>? = runCatching { Class.forName(name) }.getOrNull()

    /**
     * The parameter list of a Java method as `JavaQualifiedNameProvider` writes it: the canonical
     * texts of the parameter types, joined by a comma and a space, in parentheses. Null for an
     * element that is no Java method. Reflection, because the Java plugin is optional.
     */
    private fun javaParameterList(element: PsiElement): String? {
        val method = psiMethodClass?.takeIf { it.isInstance(element) } ?: return null
        val parameterList = psiParameterListClass ?: return null
        val variable = psiVariableClass ?: return null
        val type = psiTypeClass ?: return null
        return reflectively {
            val parameters = parameterList.getMethod("getParameters").invoke(method.getMethod("getParameterList").invoke(element)) as Array<*>
            parameters.joinToString(", ", "(", ")") { parameter ->
                type.getMethod("getCanonicalText").invoke(variable.getMethod("getType").invoke(parameter)) as String
            }
        }
    }

    /** The result of a reflective [call], or null when the call fails. A cancellation still ends the read action. */
    private inline fun <T> reflectively(call: () -> T): T? = try {
        call()
    } catch (e: InvocationTargetException) {
        (e.cause as? ProcessCanceledException)?.let { throw it }
        null
    } catch (_: ReflectiveOperationException) {
        null
    }

    private fun ambiguous(matches: List<Match>, searchWasCut: Boolean = false): SymbolResolution.Ambiguous =
        SymbolResolution.Ambiguous(
            candidates = SameNameSymbolOrder.sort(matches) { it.data }.take(MAX_CANDIDATES).map { it.data },
            totalMatches = matches.size,
            searchWasCut = searchWasCut,
        )

    private fun extractPsiElement(item: NavigationItem): PsiElement? = try {
        item.javaClass.getMethod("getElement").invoke(item) as? PsiElement
    } catch (_: Exception) {
        null
    }
}
