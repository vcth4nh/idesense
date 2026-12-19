package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.SymbolAnchorResolver
import com.github.vcth4nh.idesense.tools.SymbolResolution
import com.github.vcth4nh.idesense.tools.models.SymbolCandidatesResult
import com.github.vcth4nh.idesense.tools.models.TypeElement
import com.github.vcth4nh.idesense.tools.models.TypeHierarchyResult
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyKind
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyScope
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyTreeWalker
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.NoHierarchyTargetException
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.ide.hierarchy.HierarchyNodeDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tool for retrieving type hierarchies across multiple languages.
 *
 * Supports: Java, Kotlin, Python, JavaScript, TypeScript, Go, PHP, Rust
 *
 * Delegates to the IDE's LanguageTypeHierarchy extension point via [HierarchyTreeWalker].
 */
class TypeHierarchyTool : AbstractMcpTool() {

    override val name = "ide_type_hierarchy"

    override val readOnly = true

    override val description = """
        Get a depth-limited inheritance hierarchy for a class or interface (up to maxDepth, default $DEFAULT_DEPTH / max $MAX_DEPTH) — supertypes, subtypes, or both. Use
        when you need the tree of ancestors or descendants; prefer ide_find_super_methods for a
        single element's direct super (cheaper), or ide_find_implementations for a flat list of
        implementors.

        Returns: root class info, recursive supertypes chain, and flat subtypes list — per direction.
        "both" unions the two walks rather than producing the IDE's combined tree view. A supertype
        that two branches share has its own supertypes in each branch. The supertypes tree holds at
        most ${HierarchyTreeWalker.MAX_NODES} nodes below the root. Only this node limit sets truncated=true. If it cuts
        the tree, the nodes after that point show no supertypes, even if they have some. Then lower
        maxDepth. The subtypes list holds each subtype one time and has no node limit.

        Gotchas: requires smart mode. Languages: Java, Kotlin, Python, JS/TS, Go, PHP, Rust. Kotlin K2:
        direction=both/supertypes requires EDT context; may show empty for some Kotlin classes.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .stringProperty("className", "Class name or qualified name (e.g., 'MyClass', 'com.example.MyClass', 'App\\\\Models\\\\User'). RECOMMENDED when you know the name; an ambiguous name returns a candidates list. Mutually exclusive with file/line/column.")
        .file(required = false, description = "Path to file relative to project root (e.g., 'src/main/java/com/example/MyClass.java'). Use with line and column.")
        .intProperty("line", "1-based line number where the class is defined. Required if using file parameter.")
        .intProperty("column", "1-based column number. Required if using file parameter.")
        .hierarchyScopeProperty(
            "Hierarchy scope. Default: all. (production = production sources only — empty in projects without production roots, same as the IDE.)",
            HierarchyScope.wireValues(HierarchyScope.TYPE_HIERARCHY_SCOPES)
        )
        .enumProperty(
            ParamNames.DIRECTION,
            "Which direction to traverse: 'supertypes' (ancestors), 'subtypes' (descendants), or 'both'. Default: both. 'both' returns the union of the supertypes and subtypes walks, not the IDE's single merged Type Hierarchy tree.",
            listOf("supertypes", "subtypes", "both")
        )
        .intProperty("maxDepth", "How many levels deep to traverse the hierarchy (default: $DEFAULT_DEPTH, max: $MAX_DEPTH).")
        .build()

    companion object {
        private const val DEFAULT_DEPTH = 5
        private const val MAX_DEPTH = 20
        private const val DIRECTION_SUPERTYPES = "supertypes"
        private const val DIRECTION_SUBTYPES = "subtypes"
        private const val DIRECTION_BOTH = "both"
        private const val NO_CLASS_AT_POSITION = "No class found at the specified file/line/column position."
    }

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        requireSmartMode(project)

        val className = arguments["className"]?.jsonPrimitive?.content
        val file = arguments["file"]?.jsonPrimitive?.content
        val direction = arguments[ParamNames.DIRECTION]?.jsonPrimitive?.content ?: DIRECTION_BOTH
        val maxDepth = (arguments["maxDepth"]?.jsonPrimitive?.int ?: DEFAULT_DEPTH).coerceIn(1, MAX_DEPTH)
        val scope = try {
            HierarchyScope.parse(arguments)
        } catch (_: IllegalArgumentException) {
            return createInvalidScopeError(arguments[ParamNames.SCOPE], HierarchyScope.wireValues(HierarchyScope.TYPE_HIERARCHY_SCOPES))
        }

        val includeSupertypes = direction != DIRECTION_SUBTYPES
        val includeSubtypes = direction != DIRECTION_SUPERTYPES

        return suspendingReadAction {
            ProgressManager.checkCanceled()

            val element = if (className != null) {
                when (val resolution = SymbolAnchorResolver.resolve(project, className)) {
                    is SymbolResolution.Resolved -> resolution.element.takeIf { ClassLikePsi.isClassLike(it) }
                        ?: return@suspendingReadAction createErrorResult(
                            "'$className' is not a class-like declaration. Pass a class, interface, enum, struct or trait name, or a file/line/column position."
                        )
                    is SymbolResolution.Ambiguous -> return@suspendingReadAction createJsonResult(
                        SymbolCandidatesResult(
                            candidates = resolution.candidates,
                            message = resolution.message(className),
                        )
                    )
                    is SymbolResolution.SearchLocation -> return@suspendingReadAction createErrorResult(ErrorMessages.noLanguageSupport(name, resolution.language))
                    SymbolResolution.NotFound -> return@suspendingReadAction createErrorResult(
                        "Class '$className' not found in project '${project.name}'. Verify the fully qualified name is correct and the class is part of this project."
                    )
                }
            } else {
                resolveTargetElement(project, arguments) ?: return@suspendingReadAction createErrorResult(
                    when {
                        file == null -> "Provide either 'className' (e.g., 'com.example.MyClass') or 'file' + 'line' + 'column'."
                        // The lookup of findPsiElement finds no file (#354).
                        resolveFile(project, file, refresh = false) == null -> fileNotFoundMessage(project, file)
                        else -> NO_CLASS_AT_POSITION
                    }
                )
            }
            noLanguageSupportMessage(element.containingFile)?.let { return@suspendingReadAction createErrorResult(it) }

            ProgressManager.checkCanceled()

            // Walk only the requested direction(s). `both` (default) preserves the original
            // behavior: supertypes recurse up to maxDepth, subtypes are flattened.
            val superResult = if (includeSupertypes) {
                HierarchyTreeWalker
                    .walk(project, element, HierarchyKind.SUPERTYPES, scope, maxDepth, HierarchyTreeWalker.MAX_NODES)
                    .getOrElse {
                        return@suspendingReadAction createErrorResult(walkError(it, className, "Failed to build supertype hierarchy"))
                    }
            } else null

            // The subtypes walk has no node limit (#281). It expands a type again only when more levels are
            // left than at each earlier expansion of the type (HierarchyTreeWalker.buildTree, #469).
            val subResult = if (includeSubtypes) {
                HierarchyTreeWalker
                    .walk(project, element, HierarchyKind.SUBTYPES, scope, maxDepth)
                    .getOrElse {
                        superResult?.close()
                        return@suspendingReadAction createErrorResult(walkError(it, className, "Failed to build subtype hierarchy"))
                    }
            } else null

            // Each result owns a per-call browser; release both once the trees are converted (GH #26).
            try {
                val supertypes = superResult?.let { sr ->
                    sr.root.cachedChildren
                        ?.filterIsInstance<HierarchyNodeDescriptor>().orEmpty()
                        .mapNotNull {
                            convertDescriptorToTypeElement(it, sr.resolver, recurseSupertypes = true, remainingDepth = maxDepth)
                        }
                } ?: emptyList()

                val subtypes = mutableListOf<TypeElement>()
                if (subResult != null) {
                    val resolver = subResult.resolver
                    // The list has no parent links, so it holds each type one time, at its first node (#467).
                    // The key is the PSI element of the node, as in the walk. The children of a later node stay:
                    // the walk expands that node when more levels are left there than at each earlier node (#469).
                    val listed = mutableSetOf<PsiElement>()
                    fun collectSubtypes(desc: HierarchyNodeDescriptor) {
                        val psi = desc.psiElement
                        if (psi == null || listed.add(psi)) {
                            convertDescriptorToTypeElement(desc, resolver, recurseSupertypes = false, remainingDepth = 0)
                                ?.let { subtypes.add(it) }
                        }
                        desc.cachedChildren
                            ?.filterIsInstance<HierarchyNodeDescriptor>()
                            ?.forEach { collectSubtypes(it) }
                    }
                    subResult.root.cachedChildren
                        ?.filterIsInstance<HierarchyNodeDescriptor>()
                        ?.forEach { collectSubtypes(it) }
                }

                // Root descriptor comes from whichever walk ran (at least one always does).
                val rootDescriptor = (superResult ?: subResult)!!.root
                val rootElement = ClassLikePsi.walkUpToClassLike(element) ?: element
                val rootTypeElement = buildRootTypeElement(rootDescriptor, rootElement)
                    ?: return@suspendingReadAction createErrorResult("Could not extract class info from element")

                createJsonResult(TypeHierarchyResult(
                    element = rootTypeElement,
                    supertypes = supertypes,
                    subtypes = subtypes,
                    truncated = superResult?.truncated ?: false
                ))
            } finally {
                superResult?.close()
                subResult?.close()
            }
        }
    }

    /**
     * The error text of a failed walk. A position where the provider gives no class, for example on a
     * `package` or `import` line, gets the "no class" text: the IDE builds no hierarchy there (#443).
     */
    private fun walkError(failure: Throwable, className: String?, default: String): String = when {
        failure !is NoHierarchyTargetException -> failure.message ?: default
        className == null -> NO_CLASS_AT_POSITION
        else -> "No type hierarchy for '$className': the type hierarchy of this language does not accept this declaration."
    }

    private fun resolveTargetElement(project: Project, arguments: JsonObject): PsiElement? {
        // file/line/column (works for all languages); className is resolved in doExecute
        val file = arguments["file"]?.jsonPrimitive?.content ?: return null
        val line = arguments["line"]?.jsonPrimitive?.int ?: return null
        val column = arguments["column"]?.jsonPrimitive?.int ?: return null

        return findPsiElement(project, file, line, column)
    }

    /**
     * Converts a [HierarchyNodeDescriptor] to a wire-format [TypeElement]. When [recurseSupertypes]
     * is true, recursively walks the descriptor's cached children into the [TypeElement.supertypes]
     * field (used for the supertypes branch). When false, [TypeElement.supertypes] is left null
     * (used for the flat subtypes list).
     */
    private fun convertDescriptorToTypeElement(
        descriptor: HierarchyNodeDescriptor,
        resolver: com.github.vcth4nh.idesense.tools.navigation.hierarchy.LogicalElementResolver,
        recurseSupertypes: Boolean,
        remainingDepth: Int
    ): TypeElement? {
        val psi = resolver.resolve(descriptor) ?: return null
        val virtualFile = psi.containingFile?.virtualFile

        val supertypes = if (recurseSupertypes && remainingDepth > 0) {
            descriptor.cachedChildren
                ?.filterIsInstance<HierarchyNodeDescriptor>()
                ?.mapNotNull { convertDescriptorToTypeElement(it, resolver, recurseSupertypes = true, remainingDepth = remainingDepth - 1) }
                ?.takeIf { it.isNotEmpty() }
        } else null

        val qualifiedName = ClassLikePsi.describeQualifiedName(psi)
        val (line, column) = computeLineColumn(psi)

        return TypeElement(
            name = ClassLikePsi.descriptorDisplayName(descriptor, psi, ClassLikePsi.NO_NAME),
            qualifiedName = qualifiedName,
            enclosingScope = if (qualifiedName == null) PsiUtils.getEnclosingScope(psi) else null,
            kind = ClassLikePsi.describeKind(psi),
            file = virtualFile?.let { ProjectUtils.getRelativePath(psi.project, it) },
            line = line,
            column = column,
            supertypes = supertypes
        )
    }

    private fun computeLineColumn(psi: PsiElement): Pair<Int?, Int?> {
        val containingFile = psi.containingFile ?: return null to null
        val document = PsiDocumentManager.getInstance(psi.project)
            .getDocument(containingFile) ?: return null to null
        val offset = PsiUtils.identifierOffset(psi)
        val line = document.getLineNumber(offset) + 1
        val column = offset - document.getLineStartOffset(line - 1) + 1
        return line to column
    }


    private fun buildRootTypeElement(descriptor: HierarchyNodeDescriptor, psi: PsiElement): TypeElement? {
        val name = ClassLikePsi.descriptorDisplayName(descriptor, psi, ClassLikePsi.NO_NAME)
        if (name.isBlank()) return null
        val virtualFile = psi.containingFile?.virtualFile
        val qualifiedName = ClassLikePsi.describeQualifiedName(psi)
        val (line, column) = computeLineColumn(psi)
        return TypeElement(
            name = name,
            qualifiedName = qualifiedName,
            enclosingScope = if (qualifiedName == null) PsiUtils.getEnclosingScope(psi) else null,
            kind = ClassLikePsi.describeKind(psi),
            file = virtualFile?.let { ProjectUtils.getRelativePath(psi.project, it) },
            line = line,
            column = column,
            supertypes = null
        )
    }
}
