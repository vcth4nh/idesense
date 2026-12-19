using System.Collections.Generic;
using System.Linq;
using JetBrains.Application.DataContext;
using JetBrains.Application.Parts;
using JetBrains.Application.Progress;
using JetBrains.DocumentModel;
using JetBrains.DocumentManagers;
using JetBrains.DocumentModel.DataContext;
using JetBrains.Lifetimes;
using JetBrains.ProjectModel;
using JetBrains.ProjectModel.DataContext;
using JetBrains.ReSharper.Feature.Services.Cpp;
using JetBrains.ReSharper.Feature.Services.Cpp.Navigation;
using JetBrains.ReSharper.Feature.Services.Cpp.Search;
using JetBrains.ReSharper.Feature.Services.Navigation.ContextNavigation;
using JetBrains.ReSharper.Feature.Services.Occurrences;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Cpp.Language;
using JetBrains.ReSharper.Psi.DataContext;
using JetBrains.ReSharper.Psi.Files;
using JetBrains.ReSharper.Psi.Tree;

namespace IdeSense.Nova;

internal sealed class NovaDeclaration(string file, DocumentRange range, string name, string kind, string? qualifiedName)
{
    public string File { get; } = file;
    public int Line { get; } = (int)range.StartOffset.ToDocumentCoords().Line + 1;
    public int Column { get; } = (int)range.StartOffset.ToDocumentCoords().Column + 1;
    public string Name { get; } = name;
    public string Kind { get; } = kind;
    public string? QualifiedName { get; } = qualifiedName;
}

[SolutionComponent(Instantiation.DemandAnyThreadSafe)]
public class NovaDefinition
{
    public object Find(ISolution solution, DocumentOffset position, Lifetime lifetime)
    {
        var targets = ResolveTargets(solution, position, lifetime)
            .Select(target => Describe(target.Element, target.Range, target.File)).ToArray();
        return new { targets };
    }

    internal static IEnumerable<(IDeclaredElement Element, DocumentRange Range, string File)> ResolveTargets(
        ISolution solution, DocumentOffset position, Lifetime lifetime)
    {
        var rules = DataRules.AddRule("IdeSense", ProjectModelDataConstants.SOLUTION, solution)
            .AddRule("IdeSense", DocumentModelDataConstants.DOCUMENT, position.Document)
            .AddRule("IdeSense", DocumentModelDataConstants.EDITOR_CONTEXT, new DocumentEditorContext(position))
            .AddRule("IdeSense", PsiDataConstants.DECLARED_ELEMENTS,
                (ICollection<IDeclaredElement>)NovaSymbols.ResolveAll(solution, position).ToList());
        var context = solution.GetComponent<DataContexts>().CreateWithDataRules(lifetime, rules);
        // Go to Declaration lists the candidates of CppDeclarationSearch, one row per candidate, and
        // runs the search of the selected candidate. A candidate holds the elements with one target;
        // Present() and the search use the first element. CppContextSearchUtil.GetDeclaredElements
        // gives these elements from the references at the caret, also for a dependent name.
        IRequestContextSearch search = new CppDeclarationSearch();
        var elements = search.GetCandidates(context)
            .Select(candidate => (candidate.Present() as IDeclaredElementOccurrence)?.OccurrenceElement.GetValidDeclaredElement())
            .OfType<IDeclaredElement>();
        var locations = from element in elements
                        from target in Targets(solution, context, element, lifetime)
                        select (Element: element, target.Range, target.File);
        return locations.GroupBy(target => (target.File, target.Range.TextRange.StartOffset))
            .Select(group => group.First());
    }

    // CppDeclarationSearch uses the caret's parser symbol to select a definition at a reference
    // and the corresponding header declaration when invoked on a definition.
    private static List<(DocumentRange Range, string File)> Targets(ISolution solution, IDataContext context,
        IDeclaredElement element, Lifetime lifetime)
    {
        var allowJump = solution.GetSettingsStore(null).GetValue(CppNavigationSettingsAccessor.AllowNavigationFromDefinitionToDeclaration);
        var indicator = NullProgressIndicator.Create(lifetime);
        var request = CppDeclarationSearch.CreateSearchRequest(context, element, allowJump);
        var occurrences = request.Search(indicator);

        // The menu includes the original declaration. When Ctrl+B can jump from a prototype to
        // a different location, the parser symbol at the caret identifies that original exactly.
        var caret = CppContextSearchUtil.GetSymbolAtCaret(context);
        if (occurrences.Count > 1 && caret != null)
        {
            var alternate = new CppSearchDeclarationsRequest(element, caret, context.GetData(ProjectModelDataConstants.PROJECT),
                returnSymbolAtCaret: false, allowDefinitionToDeclarationJump: allowJump).Search(indicator);
            if (alternate.Count > 0) occurrences = alternate;
        }

        var targets = new List<(DocumentRange, string)>();
        foreach (var occurrence in occurrences.OrderBy(item => item, Comparer<IOccurrence>.Create(request.CompareOccurrences)))
        {
            if (occurrence is RangeOccurrence atRange)
            {
                var range = atRange.GetDocumentRange();
                if (range.IsValid()) targets.Add((range, atRange.SourceFile.GetLocation().FullPath));
            }
            // Go to Declaration on the folder part of an include path opens nothing (CL-263.8311.200).
            else if (occurrence is IDeclaredElementOccurrence atElement &&
                     atElement.DisplayElement.GetValidDeclaredElement() is IPathDeclaredElement { IsDirectory: false } path)
            {
                var document = solution.GetComponent<DocumentManager>().GetOrCreateDocument(path.PhysicalPath);
                targets.Add((new DocumentRange(new DocumentOffset(document, 0)), path.PhysicalPath.FullPath));
            }
        }
        return targets.Distinct().ToList();
    }

    internal static NovaDeclaration Describe(IDeclaredElement element, DocumentRange target, string file)
    {
        if (element is IPathDeclaredElement)
            return new NovaDeclaration(file, target, element.ShortName, "FILE", null);
        var qualified = DeclaredElementPresenter.Format(element.PresentationLanguage,
            DeclaredElementPresenter.QUALIFIED_NAME_PRESENTER, element).Text;
        return new NovaDeclaration(file, target, element.ShortName, Kind(element), qualified);
    }

    private static string Kind(IDeclaredElement element) =>
        Kinds.TryGetValue(element.GetElementType(), out var kind) ? kind : "SYMBOL";

    private static readonly IReadOnlyDictionary<DeclaredElementType, string> Kinds =
        new Dictionary<DeclaredElementType, string>
        {
            [CppDeclaredElementTypes.NAMESPACE] = "NAMESPACE",
            [CppDeclaredElementTypes.NAMESPACE_ALIAS] = "NAMESPACE",
            [CppDeclaredElementTypes.CLASS] = "CLASS",
            [CppDeclaredElementTypes.STRUCT] = "STRUCT",
            [CppDeclaredElementTypes.UNION] = "UNION",
            [CppDeclaredElementTypes.__INTERFACE] = "INTERFACE",
            [CppDeclaredElementTypes.ENUM] = "ENUM",
            [CppDeclaredElementTypes.ENUMERATOR] = "ENUM_MEMBER",
            [CppDeclaredElementTypes.PARAMETER] = "PARAMETER",
            [CppDeclaredElementTypes.LOCAL_VARIABLE] = "VARIABLE",
            [CppDeclaredElementTypes.GLOBAL_VARIABLE] = "VARIABLE",
            [CppDeclaredElementTypes.CLASS_FIELD] = "FIELD",
            [CppDeclaredElementTypes.STRUCT_FIELD] = "FIELD",
            [CppDeclaredElementTypes.UNION_MEMBER] = "FIELD",
            [CppDeclaredElementTypes.TYPEDEF] = "TYPE_ALIAS",
            [CppDeclaredElementTypes.TYPE_ALIAS] = "TYPE_ALIAS",
            [CppDeclaredElementTypes.TEMPLATE_PARAMETER] = "TYPE_PARAMETER",
            [CppDeclaredElementTypes.CONSTRUCTOR] = "CONSTRUCTOR",
            [CppDeclaredElementTypes.DESTRUCTOR] = "DESTRUCTOR",
            [CppDeclaredElementTypes.MEMBER_FUNCTION] = "METHOD",
            [CppDeclaredElementTypes.GLOBAL_FUNCTION] = "FUNCTION",
            [CppDeclaredElementTypes.MEMBER_OPERATOR] = "OPERATOR",
            [CppDeclaredElementTypes.GLOBAL_OPERATOR] = "OPERATOR",
            [CppDeclaredElementTypes.LITERAL_OPERATOR] = "OPERATOR",
            [CppDeclaredElementTypes.CONVERSION_OPERATOR] = "OPERATOR",
            [CppDeclaredElementTypes.MACRO] = "MACRO",
            [CppDeclaredElementTypes.MACRO_PARAMETER] = "PARAMETER",
            [CppDeclaredElementTypes.CONCEPT] = "CONCEPT",
            [CppDeclaredElementTypes.PROPERTY] = "PROPERTY",
            [CppDeclaredElementTypes.EVENT] = "EVENT",
            [CppDeclaredElementTypes.MODULE] = "MODULE",
            [CppDeclaredElementTypes.MODULE_PARTITION] = "MODULE",
        };
}
