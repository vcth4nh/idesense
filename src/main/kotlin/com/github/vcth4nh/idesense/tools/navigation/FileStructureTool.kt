package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.handlers.displayLanguageName
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.models.FileStructureResult
import com.github.vcth4nh.idesense.tools.models.StructureNode
import com.github.vcth4nh.idesense.tools.navigation.structure.DeferredStructureProvider
import com.github.vcth4nh.idesense.tools.navigation.structure.UniversalModifiers
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.TreeFormatter
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.structureView.newStructureView.TreeActionsOwner
import com.intellij.ide.structureView.newStructureView.TreeModelWrapper
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.smartTree.Group
import com.intellij.ide.util.treeView.smartTree.ProvidingTreeModel
import com.intellij.ide.util.treeView.smartTree.SmartTreeStructure
import com.intellij.ide.util.treeView.smartTree.Sorter
import com.intellij.ide.util.treeView.smartTree.TreeAction
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reports the hierarchical structure of a file, mirroring the IDE's Structure view.
 *
 * Drives the IDE's own structure-view machinery (`LanguageStructureViewBuilder` →
 * `TreeModelWrapper` + `SmartTreeStructure`), so filters, node providers, and groupers
 * registered by each language plugin are honored. The optional `show` parameter selects
 * which named categories are visible. With no `show`, the set of `DEFAULTS` for the language
 * applies; for lambdas that set follows the default state of the Structure tool window (#341).
 */
class FileStructureTool : AbstractMcpTool() {

    override val name = "ide_file_structure"

    override val readOnly = true

    override val description = """
        Get the hierarchical outline of a source file, mirroring the IDE's Structure tool window.
        Use over ide_read_file when you need a quick structural overview (classes, methods, fields)
        without reading all the code; use ide_read_file when you need the actual source text.

        Returns: an indented tree with element names, optional signatures, line numbers, and
        visibility modifiers — driven by the IDE's own StructureViewBuilder for the file's language.

        Supports per-language category filters (show) and visibility sort; see property descriptions
        for per-language filter names.

        Gotchas: the languages are Java, Kotlin, Python, JS/TS, Go, PHP, Rust and C/C++ (CLion 2026.3). Other file types
        return an error if the IDE has no structure view for them. The tree holds at most $MAX_NODES
        nodes, read level by level: the upper levels are complete, and the limit cuts the deepest
        levels first. When the limit cuts the tree, the result has truncated=true, and each node
        whose children the limit cut ends its line with ${TreeFormatter.CHILDREN_CUT_MARK} (the first
        line, the file name, when the limit cuts the top level). Then read the file at the line of
        a marked node, or, for a language that has show categories, pass a show list with fewer
        categories.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .file(description = "Path to file relative to project root (e.g., 'src/main/java/com/example/MyClass.java'). REQUIRED.")
        .stringArrayProperty(
            "show",
            "Optional list of filter category names to show. Omit to use language defaults. Pass an " +
                "explicit array to override (anything not listed is hidden). Per-language values " +
                "(* = on by default): python: fields*, inherited; java: anonymous_classes, fields*, " +
                "inherited, lambdas, non_public*; kotlin: inherited, non_public*, properties*; " +
                "javascript/typescript: fields*, inherited, inherited_from_object*; " +
                "php: anonymous_classes, inherited, lambdas, constants*, includes*, private_members*, " +
                "properties*, protected_members*; go: package_structure*, private_members*; " +
                "rust: macro_expanded*.",
        )
        .enumProperty(
            "sort",
            "Optional sort order. Default: declaration order. 'visibility' groups public/exported " +
                "members before non-public. No-op for Python and JS/TS. 'alphabetical' sorts C/C++ declarations by name.",
            listOf("visibility", "alphabetical"),
        )
        .build()

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val file = arguments["file"]?.jsonPrimitive?.content
            ?: return createErrorResult("Missing required parameter: file")

        val showOverride: Set<String>? = (arguments["show"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
        val sortOrder: String? = arguments["sort"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        // In dumb mode a structure view gives a reduced text or throws: the Java view leaves out the
        // types and the initializers, and the Rust view throws IndexNotReadyException (#174).
        requireSmartMode(project)

        val request = suspendingReadAction {
            val psiFile = getPsiFile(project, file)
                ?: return@suspendingReadAction Completed(createErrorResult(fileNotFoundMessage(project, file)))
            val builder = LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(psiFile)
                ?: return@suspendingReadAction Completed(createErrorResult(
                    "No structure view available for language '${psiFile.language.id}'."
                ))
            val provider = DeferredStructureProvider.EP.forLanguage(psiFile.language)
            if (provider != null && builder is TreeBasedStructureViewBuilder) {
                Deferred(psiFile, psiFile.modificationStamp, builder, provider)
            } else {
                val outline = extractStructure(builder, psiFile, project, showOverride, sortOrder) {
                    walk(it, project, psiFile, MAX_NODES)
                }
                Completed(formatOutline(file, psiFile, outline))
            }
        }
        return when (request) {
            is Completed -> request.result
            is Deferred -> request.provider.withModel(request.builder) { model ->
                suspendingReadAction {
                    val psiFile = request.file
                    if (!psiFile.isValid || psiFile.modificationStamp != request.stamp || getPsiFile(project, file) != psiFile) {
                        return@suspendingReadAction createErrorResult("'$file' changed while its outline was loading. Retry the request.")
                    }
                    val outline = readModel(model, psiFile, project, showOverride, sortOrder) {
                        walk(it, project, psiFile, MAX_NODES, request.provider)
                    }
                    formatOutline(file, psiFile, outline)
                }
            }
        }
    }

    private sealed interface StructureRequest
    private class Completed(val result: ToolCallResult) : StructureRequest
    private class Deferred(
        val file: PsiFile, val stamp: Long, val builder: TreeBasedStructureViewBuilder, val provider: DeferredStructureProvider,
    ) : StructureRequest

    private fun formatOutline(file: String, psiFile: PsiFile, outline: Outline?): ToolCallResult {
        val language = displayLanguageName(psiFile.language.id)
        if (outline == null || outline.nodes.isEmpty()) {
            return createSuccessResult(
                "File is empty or has no parseable structure.\n\n" +
                    "File: ${psiFile.name}\n" +
                    "Language: ${if (psiFile.language.id == "C++") language else psiFile.language.id}"
            )
        }
        return createJsonResult(FileStructureResult(
            file = file,
            language = language,
            structure = TreeFormatter.format(outline.nodes, psiFile.name, outline.topLevelCut),
            truncated = outline.truncated,
        ))
    }

    /**
     * Builds the structure tree of [psiFile] with the filters, node providers and sorters that
     * [showOverride] and [sortOrder] select, and gives its root to [walkRoot]. Null when the tree
     * has no root.
     */
    internal fun <T> extractStructure(
        builder: com.intellij.ide.structureView.StructureViewBuilder,
        psiFile: PsiFile,
        project: Project,
        showOverride: Set<String>?,
        sortOrder: String?,
        walkRoot: (AbstractTreeNode<*>) -> T,
    ): T? {
        if (builder !is TreeBasedStructureViewBuilder) {
            // Fallback: full StructureView (rare). No filter support here.
            val view = builder.createStructureView(/* fileEditor = */ null, project)
            try {
                return walkRoot(SmartTreeStructure(project, view.treeModel).rootElement as AbstractTreeNode<*>)
            } finally {
                Disposer.dispose(view)
            }
        }

        val model = builder.createStructureViewModel(/* editor = */ null)
        try {
            return readModel(model, psiFile, project, showOverride, sortOrder, walkRoot)
        } finally {
            Disposer.dispose(model)
        }
    }

    private fun <T> readModel(
        model: StructureViewModel,
        psiFile: PsiFile,
        project: Project,
        showOverride: Set<String>?,
        sortOrder: String?,
        walkRoot: (AbstractTreeNode<*>) -> T,
    ): T? {
        // Canonicalize JS/TS dialect ids ("ECMAScript 6", "JSX Harmony", "TypeScript JSX")
        // through `displayLanguageName` so the MATCHERS / DEFAULTS lookup hits a single key.
        val canonicalKey = displayLanguageName(psiFile.language.id).lowercase()

        val effectiveShow = showOverride ?: DEFAULTS[canonicalKey] ?: emptySet()
        val activeIdeNames = computeActiveIdeNames(model, canonicalKey, effectiveShow, sortOrder)
        val owner = ShowBasedActionsOwner(activeIdeNames)
        val wrappedModel = TreeModelWrapper(model, owner)
        val structure = SmartTreeStructure(project, wrappedModel)
        val root = structure.rootElement as? AbstractTreeNode<*> ?: return null
        return walkRoot(root)
    }

    /**
     * Decide which IDE action names should report `isActionActive == true` to `TreeModelWrapper`.
     *
     * `TreeModelWrapper.getFilters()` returns filters whose name is "active" — those are the
     * filters that get APPLIED. `Filter.isVisible(elem) == false` then HIDES that element. So:
     *
     * - For a hide-style filter (i.e. `Filter` with `isReverted() == true`, the standard
     *   convention for "Show X" toggles): the filter is APPLIED → category HIDDEN. Our `show`
     *   list names the categories the user wants VISIBLE, so we mark the filter active iff
     *   the category is *not* in `show` (active = applied = hidden).
     *
     * - For node providers and groupers (and the rare non-reverted filter): being "active"
     *   means the action runs and ADDS / TRANSFORMS nodes. Listing in `show` should activate.
     *
     * - For sorters: hidden sorters (`isVisible() == false`) always apply silently. Visible
     *   sorters apply only when active. The `sort` argument names a single visible sorter to
     *   activate; we match it by pattern across `model.sorters`.
     */
    private fun computeActiveIdeNames(
        model: StructureViewModel,
        languageId: String,
        show: Set<String>,
        sort: String?,
    ): Set<String> {
        val active = mutableSetOf<String>()
        val matchers = MATCHERS[languageId]
        if (matchers != null) {
            val allActions: Sequence<TreeAction> = sequence {
                yieldAll(model.filters.asSequence())
                (model as? ProvidingTreeModel)?.nodeProviders?.let { yieldAll(it) }
                yieldAll(model.groupers.asSequence())
            }
            for (action in allActions) {
                val ideName = action.name
                val matched = matchers.firstOrNull { matcher ->
                    matcher.patterns.any { ideName.contains(it, ignoreCase = true) }
                } ?: continue
                val isHideFilter = action is com.intellij.ide.util.treeView.smartTree.Filter && action.isReverted()
                val shouldBeActive = if (isHideFilter) {
                    matched.normalized !in show
                } else {
                    matched.normalized in show
                }
                if (shouldBeActive) active.add(ideName)
            }
        }
        if (sort == "alphabetical" && languageId == "c/c++") {
            active.add(Sorter.ALPHA_SORTER.name)
        } else if (sort != null) {
            val patterns = SORTER_PATTERNS[sort]
            if (patterns != null) {
                for (sorter in model.sorters) {
                    val ideName = sorter.name
                    if (patterns.any { ideName.contains(it, ignoreCase = true) }) {
                        active.add(ideName)
                    }
                }
            }
        }
        return active
    }

    private data class FilterCategoryMatcher(val normalized: String, val patterns: List<String>)

    /**
     * `TreeActionsOwner` reports a `TreeAction` as "user-active" when its underlying
     * IDE-side action name is in our derived active-set. The `TreeModelWrapper.isActive`
     * convention then translates this to the right toolbar-style state for filters
     * (with `isReverted=true`), node providers, and groupers — reproducing what the
     * IDE does when the user toggles the corresponding button.
     */
    private class ShowBasedActionsOwner(
        private val activeIdeNames: Set<String>,
    ) : TreeActionsOwner {
        override fun isActionActive(name: String): Boolean = name in activeIdeNames
        override fun setActionActive(name: String, state: Boolean) { /* no-op */ }
    }

    /** The kept part of a structure tree: the [nodes] of the top level, and where the limit cut it. */
    internal class Outline(val nodes: List<StructureNode>, val topLevelCut: Boolean, val truncated: Boolean)

    companion object {
        private const val MAX_NAME_LENGTH = 80
        private val WHITE_SPACE = Regex("\\s+")

        /**
         * The most nodes of an outline. A large file has an outline of thousands of nodes (#150), and
         * a structure model can give a node whose children are a copy of the root tree, so the tree
         * can have no end (#177).
         */
        internal const val MAX_NODES = 1000

        /**
         * Reads the tree below [root] in level order: the children of the root, then their children,
         * and so on, until the outline has [maxNodes] nodes. So the upper levels are complete, and the
         * limit cuts the deepest levels first. Each kept node keeps its children in the order of the
         * model. Each kept node gets one `children` call: after the limit, the call only tells if
         * the node has a child that the outline would keep, and the node then gets the mark
         * [StructureNode.childrenCut]. No recursion: a tree can have no end (#177). The walk checks
         * for a cancel before each `children` call and for each node that it reads.
         */
        internal fun walk(
            root: AbstractTreeNode<*>, project: Project, psiFile: PsiFile, maxNodes: Int,
            provider: DeferredStructureProvider? = null,
        ): Outline {
            val top = Kept(root, node = null)
            val kept = mutableListOf<Kept>()
            val queue = ArrayDeque<Kept>().apply { add(top) }
            while (queue.isNotEmpty()) {
                val parent = queue.removeFirst()
                ProgressManager.checkCanceled()
                for (child in parent.treeNode.children) {
                    val shown = shownOf(child, project, psiFile, provider) ?: continue
                    if (kept.size >= maxNodes) {
                        parent.childrenCut = true
                        break
                    }
                    val k = Kept(child, nodeOf(shown))
                    parent.children.add(k)
                    kept.add(k)
                    queue.addLast(k)
                }
            }
            // A node comes after its parent in `kept`, so in the reverse order each node is built after its children.
            for (k in kept.asReversed()) {
                k.built = k.node!!.copy(children = k.children.map { it.built!! }, childrenCut = k.childrenCut)
            }
            return Outline(
                nodes = top.children.map { it.built!! },
                topLevelCut = top.childrenCut,
                truncated = top.childrenCut || kept.any { it.childrenCut },
            )
        }

        /** A node of the walk: its tree node, its text (no text for the root), and its kept children. */
        private class Kept(val treeNode: AbstractTreeNode<*>, val node: StructureNode?) {
            val children = mutableListOf<Kept>()
            var childrenCut = false
            var built: StructureNode? = null
        }

        /** What the outline shows of a node: its value, presentation, name and line. */
        private class Shown(val value: Any?, val presentation: ItemPresentation, val name: String, val line: Int)

        /** What the outline shows of [treeNode], or null for a node that the outline leaves out. */
        private fun shownOf(
            treeNode: AbstractTreeNode<*>, project: Project, psiFile: PsiFile, provider: DeferredStructureProvider?,
        ): Shown? {
            ProgressManager.checkCanceled()
            val (value, presentation, element) = when (val v = treeNode.value) {
                is StructureViewTreeElement -> Triple(v.value, v.presentation, v.value as? PsiElement)
                is Group -> Triple<Any?, ItemPresentation, PsiElement?>(v, v.presentation, null)
                else -> return null
            }
            // The line comes before the text: the text of some structure elements depends on whether the AST of the file is loaded, and the old walk read the line first.
            val line = element?.let { lineOf(project, it, psiFile, provider) } ?: 1
            val name = nodeName(presentation.presentableText, value) ?: return null
            return Shown(value, presentation, name, line)
        }

        /** The text of a kept node, with no children. */
        private fun nodeOf(shown: Shown) = StructureNode(
            name = shown.name,
            modifiers = UniversalModifiers.extract(shown.value),
            signature = nodeSignature(shown.presentation.locationString),
            line = shown.line,
        )

        private val jsObjectLiteralClass: Class<*>? by lazy {
            try { Class.forName("com.intellij.lang.javascript.psi.JSObjectLiteralExpression") } catch (_: ClassNotFoundException) { null }
        }

        /**
         * The name of a node: one line. The JavaScript structure view gives the source text of an
         * element that has no name, for example a spread element over several lines (#199). A name
         * that had a line break is cut at [MAX_NAME_LENGTH] characters; another name stays complete,
         * so a long function signature stays whole. The JavaScript structure view gives no text to
         * an object literal that is not the right side of an assignment, for example an object in
         * an array; the node keeps its children under the name `{}` (#198). Another node with no
         * text stays out of the outline.
         */
        internal fun nodeName(presentableText: String?, element: Any?): String? {
            val text = presentableText?.takeIf { it.isNotBlank() }
                ?: return "{}".takeIf { jsObjectLiteralClass?.isInstance(element) == true }
            return oneLine(text)
        }

        /**
         * The signature of a node: the location text of the IDE, as one line. White space at the
         * two ends goes away, and then the rule of a name applies (#335): each run of white space
         * becomes one space, as the Structure window shows the text in one row, and a text that had
         * a line break is cut at [MAX_NAME_LENGTH] characters. In WebStorm the location text of an
         * OpenAPI node is its description, which can have many lines. A blank text gives no
         * signature.
         */
        internal fun nodeSignature(locationString: String?): String? =
            locationString?.takeIf { it.isNotBlank() }?.let { oneLine(it.trim()) }

        /**
         * [text] as one line: each run of white space becomes one space. A text that had a line
         * break and is longer than [MAX_NAME_LENGTH] is cut after [MAX_NAME_LENGTH] - 1 characters,
         * with no half of a surrogate pair, and ends with `…`. Another text stays complete.
         */
        private fun oneLine(text: String): String {
            val line = text.replace(WHITE_SPACE, " ")
            val cut = ('\n' in text || '\r' in text) && line.length > MAX_NAME_LENGTH
            return if (cut) line.take(MAX_NAME_LENGTH - 1).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it } + "…" else line
        }

        /**
         * The line of the navigation element of [psi], where the Structure window goes. The node
         * `default` of a JavaScript `export default { ... }` object has a fake element with the
         * text offset 0, and its navigation element is the first member of the object (#197).
         * When the navigation element is not in [psiFile], for example the source of a compiled
         * class, the line is the line of [psi] itself.
         */
        internal fun lineOf(
            project: Project, psi: PsiElement, psiFile: PsiFile, provider: DeferredStructureProvider? = null,
        ): Int {
            val target = psi.navigationElement.takeIf { it.containingFile?.viewProvider == psiFile.viewProvider } ?: psi
            val containingFile = target.containingFile ?: return 1
            val document = PsiDocumentManager.getInstance(project).getDocument(containingFile) ?: return 1
            val offset = provider?.navigationOffset(target) ?: target.textOffset
            if (offset < 0 || offset > document.textLength) return 1
            return document.getLineNumber(offset) + 1
        }

        // Keys are `psiFile.language.id.lowercase()` — language IDs vary in case across plugins
        // (`JAVA`, `Python`, `kotlin`, `JavaScript`, `PHP`, `go`, `Rust`) so we normalize on lookup.
        // Match-pattern lists are ordered: more-specific first (e.g., `inherited_from_object`
        // before `inherited`) since the first match wins.
        private val MATCHERS: Map<String, List<FilterCategoryMatcher>> = mapOf(
            "python" to listOf(
                FilterCategoryMatcher("fields", listOf("FIELD")),
                FilterCategoryMatcher("inherited", listOf("INHERITED")),
            ),
            "java" to listOf(
                FilterCategoryMatcher("non_public", listOf("NON_PUBLIC", "non.public")),
                FilterCategoryMatcher("anonymous_classes", listOf("ANONYMOUS")),
                FilterCategoryMatcher("lambdas", listOf("LAMBDA")),
                FilterCategoryMatcher("fields", listOf("FIELD")),
                FilterCategoryMatcher("inherited", listOf("INHERITED")),
            ),
            "kotlin" to listOf(
                FilterCategoryMatcher("non_public", listOf("NON_PUBLIC", "non.public")),
                FilterCategoryMatcher("properties", listOf("PROPERTIES", "PROPERT")),
                FilterCategoryMatcher("inherited", listOf("INHERITED")),
            ),
            "javascript" to listOf(
                FilterCategoryMatcher("inherited_from_object", listOf("OBJECT")),
                FilterCategoryMatcher("fields", listOf("FIELD")),
                FilterCategoryMatcher("inherited", listOf("INHERITED")),
            ),
            "typescript" to listOf(
                FilterCategoryMatcher("inherited_from_object", listOf("OBJECT")),
                FilterCategoryMatcher("fields", listOf("FIELD")),
                FilterCategoryMatcher("inherited", listOf("INHERITED")),
            ),
            "php" to listOf(
                FilterCategoryMatcher("anonymous_classes", listOf("ANONYMOUS")),
                FilterCategoryMatcher("private_members", listOf("PRIVATE")),
                FilterCategoryMatcher("protected_members", listOf("PROTECTED")),
                FilterCategoryMatcher("constants", listOf("CONSTANT")),
                FilterCategoryMatcher("includes", listOf("INCLUDE")),
                FilterCategoryMatcher("lambdas", listOf("LAMBDA")),
                FilterCategoryMatcher("properties", listOf("PROPERTIES", "PROPERT")),
                FilterCategoryMatcher("inherited", listOf("INHERITED")),
            ),
            "go" to listOf(
                FilterCategoryMatcher("package_structure", listOf("PACKAGE")),
                FilterCategoryMatcher("private_members", listOf("PRIVATE")),
            ),
            "rust" to listOf(
                FilterCategoryMatcher("macro_expanded", listOf("MACRO_EXPANDED")),
            ),
        )

        // Sorter name patterns indexed by user-facing key. Patterns match across all
        // languages because the IDE settled on a small handful of conventional ids:
        //   Java/PHP  → VISIBILITY_SORTER
        //   Kotlin    → KOTLIN_VISIBILITY_SORTER
        //   Go        → EXPORTABILITY_SORTER (Go's flavor of "visibility")
        //   Rust      → STRUCTURE_VIEW_VISIBILITY_SORTER
        // Python and JS/TS don't ship a visibility sorter, so 'visibility' is a no-op there.
        private val SORTER_PATTERNS: Map<String, List<String>> = mapOf(
            "visibility" to listOf("VISIBILITY", "EXPORTABILITY"),
        )

        private val DEFAULTS: Map<String, Set<String>> = mapOf(
            "python" to setOf("fields"),
            "java" to setOf("non_public", "fields"),
            "kotlin" to setOf("non_public", "properties"),
            "javascript" to setOf("fields", "inherited_from_object"),
            "typescript" to setOf("fields", "inherited_from_object"),
            "php" to setOf(
                "constants", "includes", "private_members", "properties", "protected_members"
            ),
            "go" to setOf("package_structure", "private_members"),
            // The Structure tool window of RustRover shows the items that macro calls make: it does
            // not apply its reverted filter `RsMacroExpandedFilter` by default (#190).
            "rust" to setOf("macro_expanded"),
        )
    }
}
