using System;
using System.Collections.Generic;
using System.Linq;
using JetBrains.Application.DataContext;
using JetBrains.Application.Parts;
using JetBrains.Application.Progress;
using JetBrains.DocumentModel;
using JetBrains.DocumentModel.DataContext;
using JetBrains.Lifetimes;
using JetBrains.ProjectModel;
using JetBrains.ProjectModel.DataContext;
using JetBrains.ReSharper.Feature.Services.Cpp;
using JetBrains.ReSharper.Feature.Services.Cpp.DeclaredElements;
using JetBrains.ReSharper.Feature.Services.Cpp.QuickDoc;
using JetBrains.ReSharper.Feature.Services.Occurrences;
using JetBrains.ReSharper.Feature.Services.QuickDoc;
using JetBrains.ReSharper.Feature.Services.Util;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Cpp.Language;
using JetBrains.ReSharper.Psi.Cpp.Symbols;
using JetBrains.ReSharper.Psi.Cpp.Tree;
using JetBrains.ReSharper.Psi.DataContext;
using JetBrains.ReSharper.Psi.Tree;
using JetBrains.Util;

namespace IdeSense.Nova;

[SolutionComponent(Instantiation.DemandAnyThreadSafe)]
public sealed class NovaExplanation(DataContexts dataContexts, IQuickDocService quickDoc,
    CppDeclaredElementLangInfoProvider languageInfo)
{
    public object Explain(ISolution solution, DocumentOffset position, Lifetime lifetime)
    {
        var targets = NovaDefinition.ResolveTargets(solution, position, lifetime).ToList();
        if (targets.Count > 1)
            return new { candidates = targets.Select(t => NovaDefinition.Describe(t.Element, t.Range, t.File)).ToArray() };
        if (targets.Count == 0 || targets[0].Element is not ICppDeclaredElement element)
            return new { error = "Could not resolve symbol at position." };
        var target = targets[0].Range;
        var symbol = NovaDefinition.Describe(element, target, targets[0].File);
        var warnings = new List<string>();
        var declaration = element.GetDeclarations().FirstOrDefault(d =>
        {
            var name = d.GetNameDocumentRange();
            return name.IsValid() && name.Document == target.Document &&
                   name.TextRange.Contains(target.TextRange.StartOffset);
        });
        var range = DeclarationRange(declaration, element);
        var indicator = NullProgressIndicator.Create(lifetime);

        var signature = Facet("Signature", warnings, () =>
        {
            var context = TextControlToPsi.GetElements<ITreeNode>(solution, position).FirstOrDefault() ?? declaration;
            if (context == null) return null;
            var tooltip = languageInfo.GetLangInfo(element, context).Tooltip;
            return tooltip == null ? null : string.Join("\n", tooltip.Lines.Select(line => line.Text));
        });
        var documentation = Facet("Documentation", warnings, () =>
        {
            // CppQuickDocProvider selects the resolved element and reads the caret for its presentation context.
            var rules = DataRules.AddRule("IdeSense", PsiDataConstants.DECLARED_ELEMENTS, element.ToDeclaredElementsDataConstant())
                .AddRule("IdeSense", ProjectModelDataConstants.SOLUTION, solution)
                .AddRule("IdeSense", DocumentModelDataConstants.DOCUMENT, position.Document)
                .AddRule("IdeSense", DocumentModelDataConstants.EDITOR_CONTEXT, new DocumentEditorContext(position));
            using var nested = lifetime.CreateNested();
            var context = dataContexts.CreateWithDataRules(nested.Lifetime, rules);
            string? html = null;
            quickDoc.ResolveGoto(context, (presenter, language) => html = presenter.GetHtml(language).Text?.Text);
            return html;
        });
        var type = element.GetElementType();
        var canHaveBases = type == CppDeclaredElementTypes.CLASS || type == CppDeclaredElementTypes.STRUCT ||
                           type == CppDeclaredElementTypes.MEMBER_FUNCTION || type == CppDeclaredElementTypes.DESTRUCTOR ||
                           type == CppDeclaredElementTypes.MEMBER_OPERATOR || type == CppDeclaredElementTypes.CONVERSION_OPERATOR;
        var supers = canHaveBases ? Facet("Supers", warnings, () =>
            Locations(solution, CppContextSearchUtil.FindBases(element, indicator))) : null;
        var implementations = Facet("Implementations", warnings, () =>
            CppContextSearchUtil.CanHaveImplementations(element)
                ? Locations(solution, CppContextSearchUtil.FindInheritors(element, true, true, indicator))
                : Array.Empty<NovaDeclaration>());
        var usages = Facet("Usages", warnings, () => NovaUsages.Collect(solution, element, lifetime, limit: 200));
        indicator.CheckForInterrupt();
        return new
        {
            symbol, signature, documentation, supers, implementations, usages, warnings,
            startLine = range.IsValid() ? (int?)range.StartOffset.ToDocumentCoords().Line + 1 : null,
            endLine = range.IsValid() ? (int?)range.EndOffset.ToDocumentCoords().Line + 1 : null
        };
    }

    private static DocumentRange DeclarationRange(IDeclaration? declaration, ICppDeclaredElement element)
    {
        if (declaration == null) return DocumentRange.InvalidRange;
        // A function's declarator contains the parameter list. Its SimpleDeclaration owns the body.
        var type = element.GetElementType();
        if (declaration is Declarator &&
            (type == CppDeclaredElementTypes.GLOBAL_FUNCTION || type == CppDeclaredElementTypes.MEMBER_FUNCTION ||
             type == CppDeclaredElementTypes.MEMBER_OPERATOR || type == CppDeclaredElementTypes.GLOBAL_OPERATOR ||
             type == CppDeclaredElementTypes.CONVERSION_OPERATOR || type == CppDeclaredElementTypes.LITERAL_OPERATOR ||
             type == CppDeclaredElementTypes.CONSTRUCTOR || type == CppDeclaredElementTypes.DESTRUCTOR))
            return declaration.GetContainingNode<SimpleDeclaration>()?.GetDocumentRange() ?? declaration.GetDocumentRange();
        return declaration.GetDocumentRange();
    }

    private static NovaDeclaration[] Locations(ISolution solution, ICollection<IOccurrence> occurrences)
    {
        var locations = new List<NovaDeclaration>();
        foreach (var occurrence in occurrences)
        {
            if (occurrence is not IDeclaredElementOccurrence declared ||
                declared.OccurrenceElement.GetValidDeclaredElement() is not ICppDeclaredElement related)
                throw new InvalidOperationException("CLion returned an occurrence without a C/C++ source declaration.");
            var symbol = CppDeclaredElementUtil.FindRepresentativeSymbol(related.GetSymbols());
            var declaration = symbol?.LocateDeclarator(solution) as IDeclaration;
            var range = declaration?.GetNameDocumentRange() ?? DocumentRange.InvalidRange;
            var file = declaration?.GetSourceFile();
            if (file == null || !range.IsValid())
                throw new InvalidOperationException("CLion returned a declaration without a source location.");
            locations.Add(NovaDefinition.Describe(related, range, file.GetLocation().FullPath));
        }
        return locations.ToArray();
    }

    private static T? Facet<T>(string name, List<string> warnings, Func<T?> action) where T : class
    {
        try { return action(); }
        catch (Exception ex) when (ex is not OperationCanceledException)
        {
            warnings.Add($"{name} facet failed: {ex.Message}");
            return null;
        }
    }
}
