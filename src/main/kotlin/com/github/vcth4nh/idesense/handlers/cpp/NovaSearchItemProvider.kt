package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.handlers.SearchItemProvider
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.psi.PsiElement
import com.jetbrains.rd.ide.model.CompositionIconModel
import com.jetbrains.rd.ide.model.IconModel
import com.jetbrains.rd.ide.model.ImageSourceIconModel
import com.jetbrains.rd.ide.model.RdSymbolDataForPreview
import com.jetbrains.rd.ide.model.previewRangesModel
import com.jetbrains.rdclient.gotoType.ProtocolNavigationItem
import com.jetbrains.rider.projectView.solution
import java.util.concurrent.CancellationException

internal class NovaSearchItemProvider : SearchItemProvider {
    override fun shortName(item: PsiElement): String? = (item as? ProtocolNavigationItem)?.searchItemData?.shortName

    override fun match(item: PsiElement): SymbolMatch? {
        if (item !is ProtocolNavigationItem) return null
        val file = item.containingVirtualFile ?: return null
        val data = item.searchItemData
        val document = FileDocumentManager.getInstance().getDocument(file)
        val position = document?.let {
            val offset = previewOffset(item)?.takeIf { offset -> offset in 0..document.textLength } ?: return@let null
            val line = document.getLineNumber(offset)
            line + 1 to offset - document.getLineStartOffset(line) + 1
        }

        return SymbolMatch(
            name = data.shortName,
            qualifiedName = data.clrName,
            kind = kind(data.iconId, data.shortName),
            file = ProjectUtils.getToolFilePath(item.project, file),
            line = position?.first,
            column = position?.second,
        )
    }

    /**
     * Same backend request as RiderPreviewPrimaryUsageFinder.tryFindPsiElementForUsageInfo in
     * CL-262.8665.321. A ProtocolNavigationItem's own text range is always (0, 0).
     * RiderSearchEverywherePreviewProvider.EagerRequestHandler also returns (0, 0) when the
     * occurrence has no navigation range. Keep the symbol with an unknown position in that case.
     */
    private fun previewOffset(item: ProtocolNavigationItem): Int? {
        val key = item.key ?: return null
        val range = try {
            runBlockingCancellable {
                item.project.solution.previewRangesModel.eagerPreviewRequest.startSuspending(
                    RdSymbolDataForPreview(key, item.searchItemData),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger<NovaSearchItemProvider>().debug("Could not read the C/C++ search result's navigation range", e)
            return null
        }
        return range.startOffset.takeUnless { it == 0 && range.endOffset == 0 }
    }

    // CppDeclaredElementTypes (JetBrains.ReSharper.Cpp.dll) chooses the PsiSymbols icon.
    // CppDeclaredElementIconProvider (JetBrains.ReSharper.Feature.Services.Cpp.dll) decorates
    // members with their access level. CLion puts these icons in SearchItemData.iconId.
    private fun kind(icon: IconModel?, name: String): String {
        val nodes = if (icon is CompositionIconModel) icon.subNodes else listOf(icon)
        val symbols = nodes.filterIsInstance<ImageSourceIconModel>()
            .filter { it.iconPackStringId == "PsiSymbols" }
            .map { it.iconNameStringId }
        for (symbol in symbols) {
            when (symbol) {
                "Class", "Struct", "Union", "Interface", "Enum", "Field", "Parameter",
                "Property", "Event", "Operator", "Macro", "Namespace" -> return symbol.uppercase()
                "Method" -> return if (symbols.any { it in ACCESS_ICONS }) "METHOD" else "FUNCTION"
                "Constructor" -> return if (name.startsWith('~')) "DESTRUCTOR" else "CONSTRUCTOR"
                "TypeDef" -> return "TYPE_ALIAS"
                "EnumMember" -> return "ENUM_MEMBER"
                "Typeparameter" -> return "TYPE_PARAMETER"
                "Variable", "GlobalVariable" -> return "VARIABLE"
            }
        }
        return "SYMBOL"
    }

    private companion object {
        val ACCESS_ICONS = setOf("ModifiersPublic", "ModifiersProtected", "ModifiersPrivate")
    }
}
