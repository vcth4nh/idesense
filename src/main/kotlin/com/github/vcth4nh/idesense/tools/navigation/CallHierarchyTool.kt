package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.SchemaConstants
import com.github.vcth4nh.idesense.server.McpErrors
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.SymbolAnchor
import com.github.vcth4nh.idesense.tools.SymbolAnchorResolver
import com.github.vcth4nh.idesense.tools.SymbolResolution
import com.github.vcth4nh.idesense.tools.models.CallElement
import com.github.vcth4nh.idesense.tools.models.CallHierarchyResult
import com.github.vcth4nh.idesense.tools.models.SymbolCandidatesResult
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyKind
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyScope
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.HierarchyTreeWalker
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.NoHierarchyTargetException
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.ide.hierarchy.HierarchyNodeDescriptor
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tool for analyzing method call relationships across multiple languages.
 *
 * Supports: Java, Kotlin, Python, JavaScript, TypeScript, Go, PHP, Rust
 *
 * Delegates to the IDE's LanguageCallHierarchy extension point via [HierarchyTreeWalker].
 */
class CallHierarchyTool : AbstractMcpTool() {

    override val name = "ide_call_hierarchy"

    override val readOnly = true

    override val description = """
        Build a call hierarchy tree for a method/function — who calls it (callers) or what it calls
        (callees). Use over ide_find_usages when you need the full call chain as a tree rather than
        a flat reference list. Anchor on a symbol name or qualified name (symbol), or on the
        declaration position (file + line + column). A class name (symbol or position) anchors on
        its constructor where the IDE's provider supports that (Java: a class that declares no
        constructor; Kotlin, Python, Rust); elsewhere the error names the class — pass a constructor
        or method/function name instead.

        Each node gives a name, file position and, when available, a qualified name. The walk
        stops at maxDepth (default $DEFAULT_DEPTH). To continue a branch at this depth, call again at the
        method's declaration with the same direction and scope. A node whose method is already on
        its own path from the root (a recursion) gets no children.

        Gotchas: requires smart mode. Languages: Java, Kotlin, Python, JS/TS, Go, PHP, Rust. Rust
        "callees" may be incomplete due to PSI resolution limits. The tree holds at most ${HierarchyTreeWalker.MAX_NODES}
        nodes below the root. Only this node limit sets truncated=true. If it cuts the tree, the
        nodes after that point show no children, even if they have some. Then lower maxDepth or
        use ide_find_usages for a paginated list of direct usages.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .stringProperty(
            ParamNames.SYMBOL,
            "${SchemaConstants.DESC_SYMBOL} Mutually exclusive with file/line/column."
        )
        .file(required = false, description = "Project-relative file path, or a dependency/library absolute path or jar:// URL previously returned by the plugin. Use with line and column; mutually exclusive with symbol.")
        .lineAndColumn(required = false)
        .enumProperty("direction", "Direction: 'callers' (methods that call this method) or 'callees' (methods this method calls)", listOf("callers", "callees"), required = true)
        .intProperty("maxDepth", "How many levels deep to traverse the call hierarchy (default: $DEFAULT_DEPTH, max: $MAX_DEPTH)")
        .hierarchyScopeProperty(
            "Hierarchy scope. Default: all. (production = production sources only — empty in projects without production roots, same as the IDE.)",
            HierarchyScope.wireValues(HierarchyScope.CALL_HIERARCHY_SCOPES)
        )
        .build()

    companion object {
        private val LOG = logger<CallHierarchyTool>()
        private const val DEFAULT_DEPTH = 3
        private const val MAX_DEPTH = 20
        /** The class error lists this number of constructors. It gives only the count of the others. */
        internal const val MAX_LISTED_CONSTRUCTORS = 5
    }

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val direction = arguments["direction"]?.jsonPrimitive?.content
            ?: return createErrorResult("Missing required parameter: direction")
        val depth = (arguments["maxDepth"]?.jsonPrimitive?.int ?: DEFAULT_DEPTH).coerceIn(1, MAX_DEPTH)
        val scope = try {
            HierarchyScope.parse(arguments)
        } catch (_: IllegalArgumentException) {
            return createInvalidScopeError(arguments[ParamNames.SCOPE], HierarchyScope.wireValues(HierarchyScope.CALL_HIERARCHY_SCOPES))
        }
        val kind = when (direction) {
            "callers" -> HierarchyKind.CALLERS
            "callees" -> HierarchyKind.CALLEES
            else -> return createErrorResult("direction must be 'callers' or 'callees'")
        }
        val anchor = SymbolAnchor.parse(arguments)
        if (anchor is SymbolAnchor.Invalid) {
            return createStructuredErrorResult(McpErrors.generic("invalid_arguments", anchor.message))
        }

        requireSmartMode(project)

        return suspendingReadAction {
            ProgressManager.checkCanceled()

            val element = when (anchor) {
                is SymbolAnchor.BySymbol -> when (val resolution = SymbolAnchorResolver.resolve(project, anchor.symbol)) {
                    is SymbolResolution.Resolved -> resolution.element
                    is SymbolResolution.Ambiguous -> return@suspendingReadAction createJsonResult(
                        SymbolCandidatesResult(
                            candidates = resolution.candidates,
                            message = resolution.message(anchor.symbol),
                        )
                    )
                    is SymbolResolution.SearchLocation -> return@suspendingReadAction createErrorResult(ErrorMessages.noLanguageSupport(name, resolution.language))
                    SymbolResolution.NotFound -> return@suspendingReadAction createErrorResult(ErrorMessages.symbolNotFound(anchor.symbol))
                }
                is SymbolAnchor.ByPosition -> {
                    val element = resolveElementFromArguments(project, arguments, allowLibraryFilesForPosition = true).getOrElse {
                        return@suspendingReadAction createErrorResult(it.message ?: ErrorMessages.COULD_NOT_RESOLVE_SYMBOL)
                    }
                    noLanguageSupportMessage(element.containingFile)?.let { return@suspendingReadAction createErrorResult(it) }
                    // Tool-layer gate: reject position-based invocations where the caret is not on a
                    // resolvable navigation target (comment, whitespace, literal).
                    val target = PsiUtils.resolveTargetElement(element)
                        ?: return@suspendingReadAction createErrorResult(
                            "No method/function found at position." + caretHint(element, arguments)
                        )
                    // On the name of a declaration that no method encloses (a class, a field), the
                    // provider gets that declaration, as from the editor of the IDE: the leaf token
                    // is the target of no provider (#443).
                    if (ClassLikePsi.walkUpToMethodLike(element) == null && isNameOf(target, element)) target else element
                }
                is SymbolAnchor.Invalid -> error("unreachable: Invalid anchor handled above")
            }

            ProgressManager.checkCanceled()

            val walkResult = HierarchyTreeWalker.walk(project, element, kind, scope, depth, HierarchyTreeWalker.MAX_NODES).getOrElse {
                if (ClassLikePsi.isClassLike(element)) {
                    // The agent gets the actionable text below; keep the provider's own failure in the log.
                    LOG.info("Call hierarchy rejected class-like anchor '${ClassLikePsi.describeQualifiedName(element)}' (${element.javaClass.simpleName}, ${element.language.id}): ${it.message}")
                    return@suspendingReadAction createErrorResult(classLikeError(anchor, element))
                }
                if (it is NoHierarchyTargetException) {
                    return@suspendingReadAction createErrorResult(noMethodError(anchor, element, arguments))
                }
                return@suspendingReadAction createErrorResult(it.message ?: "Failed to build call hierarchy")
            }

            // The result owns the per-call browser; release it once the tree is converted (GH #26).
            walkResult.use {
                val rootCallElement = convertDescriptorToCallElement(walkResult.root, walkResult.resolver, depth)
                    ?: return@suspendingReadAction createErrorResult(noMethodError(anchor, element, arguments))

                createJsonResult(CallHierarchyResult(
                    element = rootCallElement.copy(children = null),
                    calls = rootCallElement.children ?: emptyList(),
                    truncated = walkResult.truncated
                ))
            }
        }
    }

    /** True when [leaf] is in the name of [declaration]: the element that the editor of the IDE gives at a name. */
    private fun isNameOf(declaration: PsiElement, leaf: PsiElement): Boolean {
        val name = (declaration as? PsiNameIdentifierOwner)?.nameIdentifier ?: return false
        return PsiTreeUtil.isAncestor(name, leaf, false)
    }

    /** The error when no method is at the anchor, or when the provider gives no target for it. */
    private fun noMethodError(anchor: SymbolAnchor, element: PsiElement, arguments: JsonObject): String =
        if (anchor is SymbolAnchor.BySymbol) "No method/function found for symbol '${anchor.symbol}'."
        else "No method/function found at position." + caretHint(element, arguments)

    /**
     * The error for a class-like anchor that the call hierarchy of its language does not accept (#443).
     * It ends with the constructors that the class declares and their positions, so that the caller
     * can call again at one of them.
     */
    private fun classLikeError(anchor: SymbolAnchor, element: PsiElement): String {
        val text = if (anchor is SymbolAnchor.BySymbol) {
            "No method/function found for symbol '${anchor.symbol}': it is a class-like declaration and this language's call hierarchy does not accept this class. Pass a constructor or method/function name (e.g. '${anchor.symbol}.method') or the file/line/column position of one."
        } else {
            val name = ClassLikePsi.describeQualifiedName(element) ?: (element as? PsiNamedElement)?.name
            "No method/function found at position: '$name' is a class-like declaration and this language's call hierarchy does not accept this class. Put the position on a constructor or method/function, or pass the name of one in 'symbol'."
        }
        return text + constructorList(element)
    }

    /** ` Constructors of this class: <name> at <file>:<line>:<column>, ...` for [classLike], or empty when it declares none. */
    private fun constructorList(classLike: PsiElement): String {
        val constructors = ClassLikePsi.declaredConstructors(classLike)
        if (constructors.isEmpty()) return ""
        val listed = constructors.take(MAX_LISTED_CONSTRUCTORS).joinToString(", ") { describeConstructor(it) }
        val more = if (constructors.size > MAX_LISTED_CONSTRUCTORS) " and ${constructors.size - MAX_LISTED_CONSTRUCTORS} more" else ""
        return " Constructors of this class: $listed$more."
    }

    /** The name of [constructor] with its parameter types (Java: `Circle(double)`), and the position of its name. */
    private fun describeConstructor(constructor: PsiElement): String {
        val name = (constructor as? NavigationItem)?.presentation?.presentableText ?: (constructor as? PsiNamedElement)?.name
        val psiFile = constructor.containingFile
        val document = PsiDocumentManager.getInstance(constructor.project).getDocument(psiFile)
        val virtualFile = psiFile.virtualFile
        if (document == null || virtualFile == null) return "$name"
        val offset = PsiUtils.identifierOffset(constructor)
        val line = document.getLineNumber(offset) + 1
        val column = offset - document.getLineStartOffset(line - 1) + 1
        return "$name at ${ProjectUtils.getToolFilePath(constructor.project, virtualFile)}:$line:$column"
    }

    /**
     * Converts an IDE [HierarchyNodeDescriptor] tree (as returned by [HierarchyTreeWalker])
     * into our wire-format [CallElement] tree. Recursive; bounded by [remainingDepth].
     * Returns null if the descriptor's PSI element couldn't be resolved or has no source location.
     */
    private fun convertDescriptorToCallElement(
        descriptor: HierarchyNodeDescriptor,
        resolver: com.github.vcth4nh.idesense.tools.navigation.hierarchy.LogicalElementResolver,
        remainingDepth: Int
    ): CallElement? {
        val psi = resolver.resolve(descriptor) ?: return null
        val virtualFile = psi.containingFile?.virtualFile ?: return null
        val document = PsiDocumentManager.getInstance(psi.project)
            .getDocument(psi.containingFile) ?: return null
        val offset = PsiUtils.identifierOffset(psi)
        val line = document.getLineNumber(offset) + 1
        val column = offset - document.getLineStartOffset(line - 1) + 1

        val children = if (remainingDepth <= 0) emptyList() else descriptor.cachedChildren
            ?.filterIsInstance<HierarchyNodeDescriptor>()
            ?.mapNotNull { convertDescriptorToCallElement(it, resolver, remainingDepth - 1) }
            ?: emptyList()

        val qualifiedName = com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
            .describeQualifiedName(psi)

        return CallElement(
            name = com.github.vcth4nh.idesense.tools.navigation.hierarchy.ClassLikePsi
                .descriptorDisplayName(descriptor, psi),
            qualifiedName = qualifiedName,
            enclosingScope = if (qualifiedName == null) PsiUtils.getEnclosingScope(psi) else null,
            kind = com.github.vcth4nh.idesense.handlers.LanguageServices.getKind(psi),
            file = ProjectUtils.getRelativePath(psi.project, virtualFile),
            line = line,
            column = column,
            children = if (children.isEmpty()) null else children
        )
    }

}
