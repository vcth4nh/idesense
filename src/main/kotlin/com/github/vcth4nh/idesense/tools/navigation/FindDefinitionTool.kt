package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.handlers.DefinitionProvider
import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.handlers.SymbolDataConverter
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.github.vcth4nh.idesense.tools.SymbolAnchor
import com.github.vcth4nh.idesense.tools.models.DefinitionResult
import com.github.vcth4nh.idesense.tools.models.DefinitionsResult
import com.github.vcth4nh.idesense.tools.models.SymbolCandidatesResult
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.LinePreview
import com.github.vcth4nh.idesense.util.PsiUtils
import com.github.vcth4nh.idesense.util.QualifiedNameUtil
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

class FindDefinitionTool : AbstractMcpTool() {

    companion object {
        // Kotlin PSI is only present when the Kotlin plugin is installed; resolve reflectively
        // so this class loads in non-IntelliJ IDEs (same approach as the PsiPackage guard below).
        private val ktConstructorClass: Class<*>? by lazy {
            try {
                Class.forName("org.jetbrains.kotlin.psi.KtConstructor")
            } catch (_: ClassNotFoundException) {
                null
            }
        }

        /**
         * Maps a resolved element to the declaration the IDE presents: prefers source files over
         * compiled ones, falls back to the navigationElement when the direct target has no virtual
         * file (Kotlin light classes, import directives), then remaps Kotlin constructors to their
         * class (#17). Shared with ide_explain_symbol so both report the same declaration identity.
         */
        internal fun effectiveDeclarationTarget(resolved: PsiElement): PsiElement {
            val targetElement = PsiUtils.getNavigationElement(resolved)
            val navigationTarget = if (targetElement.containingFile?.virtualFile != null) {
                targetElement
            } else {
                val navElement = targetElement.navigationElement
                if (navElement != targetElement && navElement.containingFile?.virtualFile != null) {
                    navElement
                } else {
                    targetElement
                }
            }
            return adjustConstructorTarget(navigationTarget)
        }

        /**
         * The element that gives the name, the kind and the qualified name of [target], the result
         * of [effectiveDeclarationTarget] for [resolved]: [target] itself, or [resolved] when
         * [target] has no name and [resolved] has one ([SymbolDataConverter.named]). In RustRover
         * [target] of an item that a macro call makes is the token of its name in the macro call,
         * or the path of the macro, and neither has a name (#188). The file and the position stay
         * those of [target], where Go to Declaration goes.
         */
        internal fun declarationIdentity(resolved: PsiElement, target: PsiElement): PsiElement =
            SymbolDataConverter.named(resolved, target)?.first ?: target

        /**
         * Kotlin resolves a constructor call to the KtPrimaryConstructor/KtSecondaryConstructor
         * element. Report the class being constructed instead, matching the declaration-site
         * result and Java's behavior for `new Foo()` (#17).
         */
        private fun adjustConstructorTarget(element: PsiElement): PsiElement {
            val ctorClass = ktConstructorClass ?: return element
            if (!ctorClass.isInstance(element)) return element
            return try {
                ctorClass.getMethod("getContainingClassOrObject").invoke(element) as? PsiElement ?: element
            } catch (_: Exception) {
                element
            }
        }
    }

    override val name = ToolNames.FIND_DEFINITION

    override val readOnly = true

    override val description = """
        Jump to the declaration of the symbol under the caret — the IDE's Go to Definition (F4 / Ctrl+B).
        Use when you have a reference and need to see the declaration; prefer this over a text search
        or ide_find_class when you already know where the usage is.

        Returns: `definitions`, a list with one entry for each declaration that Go to Declaration
        offers at the position, in the order of the IDE; for example, a PHP function with a
        declaration in a stub and one in a polyfill gives two entries. Each entry: file path, 1-based
        line/column of the declaration, code preview, symbol name, kind, and qualified name when
        available (otherwise an enclosing-scope path).
        When CLion offers several C/C++ targets, returns candidates with their source positions.

        Gotchas: requires smart mode. Works for Java, Kotlin, Python, JS/TS, Go, PHP, Rust and
        C/C++ in CLion Nova, and for library sources (jar://…).
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .file(description = "Project-relative file path, or a dependency/library absolute path or jar:// URL previously returned by the plugin.")
        .lineAndColumn()
        .build()

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        requireSmartMode(project)

        val anchor = SymbolAnchor.parse(arguments)
        if (anchor is SymbolAnchor.ByPosition) {
            val native = suspendingReadAction {
                val position = SemanticPosition.from(project, anchor) ?: return@suspendingReadAction null
                val language = PsiManager.getInstance(project).findFile(position.file)?.language ?: return@suspendingReadAction null
                DefinitionProvider.EP.forLanguage(language)?.let { it to position }
            }
            if (native != null) {
                val (provider, position) = native
                val targets = provider.find(project, position.file, position.offset)
                return when (targets.size) {
                    0 -> createErrorResult(ErrorMessages.SYMBOL_NOT_RESOLVED)
                    1 -> createJsonResult(targets.single())
                    else -> createJsonResult(SymbolCandidatesResult(
                        candidates = targets.map { SymbolMatch(it.name, it.qualifiedName, it.kind, it.file, it.line, it.column) },
                        message = "Multiple declaration targets at this position.",
                    ))
                }
            }
        }

        return suspendingReadAction {
            val element = resolveElementFromArguments(project, arguments, allowLibraryFilesForPosition = true).getOrElse {
                return@suspendingReadAction createErrorResult(it.message ?: ErrorMessages.COULD_NOT_RESOLVE_SYMBOL)
            }

            // Symbol-based resolution returns the declaration directly (PsiNamedElement).
            // Position-based resolution returns a leaf token: each target of Go to Declaration there.
            val targets = if (element is PsiNamedElement) listOf(element) else PsiUtils.resolveTargetElements(element, positionOffset(element, arguments))

            definitionsResult(targets.map { resolvedElement ->
                definitionOf(project, resolvedElement).getOrElse {
                    return@suspendingReadAction createErrorResult(it.message ?: ErrorMessages.SYMBOL_NOT_RESOLVED)
                }
            })
        }
    }

    /** The offset of the position of [arguments] in the file of [leaf], the leaf at that position. */
    private fun positionOffset(leaf: PsiElement, arguments: JsonObject): Int {
        val document = PsiDocumentManager.getInstance(leaf.project).getDocument(leaf.containingFile) ?: return leaf.textRange.startOffset
        val line = arguments.getValue(ParamNames.LINE).jsonPrimitive.int
        val column = arguments.getValue(ParamNames.COLUMN).jsonPrimitive.int
        return getOffset(document, line, column) ?: leaf.textRange.startOffset
    }

    /** The result of the tool for [definitions]: the list, or the error of a position with no target. */
    private fun definitionsResult(definitions: List<DefinitionResult>): ToolCallResult =
        if (definitions.isEmpty()) createErrorResult(ErrorMessages.SYMBOL_NOT_RESOLVED)
        else createJsonResult(DefinitionsResult(definitions))

    /** The entry of one target of Go to Declaration, or a failure with the error text of the tool. */
    private fun definitionOf(project: Project, resolvedElement: PsiElement): Result<DefinitionResult> {
        val effectiveTarget = effectiveDeclarationTarget(resolvedElement)

        // Handle package/directory references (e.g., cursor on package segment in import statement)
        if (effectiveTarget is PsiDirectory) {
            val dirPath = getRelativePath(project, effectiveTarget.virtualFile)
            return Result.success(DefinitionResult(
                file = dirPath,
                line = 1,
                column = 1,
                name = effectiveTarget.name ?: dirPath,
                kind = "PACKAGE",
                preview = "Package directory: $dirPath",
            ))
        }
        // PsiPackage is Java-plugin-only; guard with Class.forName / isInstance to avoid NoClassDefFoundError in non-Java IDEs.
        // getDirectories remains reflective (loading package directories is out of scope for the QualifiedNameProvider migration).
        try {
            val psiPackageClass = Class.forName("com.intellij.psi.PsiPackage")
            if (psiPackageClass.isInstance(effectiveTarget)) {
                val qualifiedName = QualifiedNameUtil.getQualifiedName(effectiveTarget) ?: "unknown"
                val dirs = psiPackageClass
                    .getMethod("getDirectories", GlobalSearchScope::class.java)
                    .invoke(effectiveTarget, GlobalSearchScope.projectScope(project)) as Array<*>
                val dir = dirs.firstOrNull() as? PsiDirectory
                if (dir != null) {
                    val dirPath = getRelativePath(project, dir.virtualFile)
                    return Result.success(DefinitionResult(
                        file = dirPath,
                        line = 1,
                        column = 1,
                        name = qualifiedName,
                        kind = "PACKAGE",
                        preview = "Package: $qualifiedName",
                    ))
                }
            }
        } catch (_: ClassNotFoundException) {
            // Java plugin not available — skip PsiPackage handling
        }

        val targetFile = effectiveTarget.containingFile?.virtualFile
            ?: return Result.failure(IllegalStateException(ErrorMessages.DEFINITION_FILE_NOT_FOUND))

        val document = PsiDocumentManager.getInstance(project)
            .getDocument(effectiveTarget.containingFile)
            ?: return Result.failure(IllegalStateException(ErrorMessages.DEFINITION_DOCUMENT_NOT_FOUND))

        val targetLine = document.getLineNumber(effectiveTarget.textOffset) + 1
        val targetColumn = effectiveTarget.textOffset -
            document.getLineStartOffset(targetLine - 1) + 1

        val preview = LinePreview.ofLine(document, targetLine - 1, targetColumn - 1)

        val identity = declarationIdentity(resolvedElement, effectiveTarget)
        val name = if (identity is PsiNamedElement) {
            identity.name ?: "unknown"
        } else {
            identity.text.take(50)
        }
        val qualifiedName = QualifiedNameUtil.getQualifiedName(identity)
        val kind = LanguageServices.getKind(identity)
        val enclosingScope = if (qualifiedName == null) PsiUtils.getEnclosingScope(identity) else null

        return Result.success(DefinitionResult(
            file = getRelativePath(project, targetFile),
            line = targetLine,
            column = targetColumn,
            name = name,
            kind = kind,
            preview = preview,
            qualifiedName = qualifiedName,
            enclosingScope = enclosingScope
        ))
    }
}
