using System;
using System.Collections.Generic;
using System.Linq;
using JetBrains.Application.DataContext;
using JetBrains.Application.Parts;
using Newtonsoft.Json.Linq;
using JetBrains.Application.Progress;
using JetBrains.DocumentModel;
using JetBrains.DocumentModel.DataContext;
using JetBrains.Lifetimes;
using JetBrains.ProjectModel;
using JetBrains.ProjectModel.DataContext;
using JetBrains.ReSharper.Feature.Services.Cpp;
using JetBrains.ReSharper.Feature.Services.Cpp.DeclaredElements;
using JetBrains.ReSharper.Feature.Services.Cpp.QuickDoc;
using JetBrains.ReSharper.Feature.Services.Cpp.Occurrences;
using JetBrains.ReSharper.Feature.Services.Navigation.Requests;
using JetBrains.ReSharper.Feature.Services.Occurrences;
using JetBrains.ReSharper.Feature.Services.Occurrences.OccurrenceInformation;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Cpp;
using JetBrains.ReSharper.Psi.Cpp.Caches;
using JetBrains.ReSharper.Psi.Cpp.Language;
using JetBrains.ReSharper.Psi.Cpp.Resolve;
using JetBrains.ReSharper.Psi.Cpp.Symbols;
using JetBrains.ReSharper.Psi.Cpp.Util;
using JetBrains.ReSharper.Psi.DataContext;
using JetBrains.ReSharper.Psi.Util;
using JetBrains.ReSharper.Psi.Tree;
using JetBrains.Util;
using JetBrains.ReSharper.Psi.Search;

namespace IdeSense.Nova;

[SolutionComponent(Instantiation.DemandAnyThreadSafe)]
public class NovaUsages(DataContexts contexts, CppDeclaredElementLangInfoProvider languageInfo)
{
    public object Find(ISolution solution, DocumentOffset position, Lifetime lifetime, bool includeLibraries, JObject? options)
    {
        var resolved = NovaSymbols.ResolveAll(solution, position).ToList();
        var rules = DataRules.AddRule("IdeSense", ProjectModelDataConstants.SOLUTION, solution)
            .AddRule("IdeSense", DocumentModelDataConstants.DOCUMENT, position.Document)
            .AddRule("IdeSense", DocumentModelDataConstants.EDITOR_CONTEXT, new DocumentEditorContext(position))
            .AddRule("IdeSense", PsiDataConstants.DECLARED_ELEMENTS, (ICollection<IDeclaredElement>)resolved);
        using var nested = lifetime.CreateNested();
        var context = contexts.CreateWithDataRules(nested.Lifetime, rules);
        var targets = CppContextSearchUtil.GetDeclaredElements(context, ReferencePreferenceKind.ToUsage).Distinct().ToList();
        if (targets.Count == 0) return new { error = "No C/C++ symbol at this position." };
        if (targets.Count > 1)
        {
            var candidates = new List<object>();
            var locations = new HashSet<(string, int, string?)>();
            foreach (var target in targets)
            {
                var declaration = target.GetDeclarations().FirstOrDefault(d => d.GetNameDocumentRange().IsValid() && d.GetSourceFile() != null);
                if (declaration == null) return new { error = "CLion offers several Find Usages targets here, including one without a source declaration. Select a declaration directly." };
                var range = declaration.GetNameDocumentRange();
                var path = declaration.GetSourceFile().GetLocation().FullPath;
                var tooltip = target is ICppDeclaredElement cpp ? languageInfo.GetLangInfo(cpp, declaration).Tooltip : null;
                string? signature = tooltip == null ? null : string.Join("\n", tooltip.Lines.Select(line => line.Text));
                if (locations.Add((path, range.TextRange.StartOffset, signature)))
                    candidates.Add(new { target = NovaDefinition.Describe(target, range, path), signature });
            }
            if (candidates.Count > 1) return new { candidates };
        }
        return Collect(solution, targets[0], lifetime, includeLibraries, (int?)options?["limit"], options?["after"]?.ToObject<UsagePoint>());
    }

    internal static object Collect(ISolution solution, IDeclaredElement target, Lifetime lifetime, bool includeLibraries = false, int? limit = null, UsagePoint? after = null)
    {
        // UsagesContextSearchBase constructs this request for CLion's CppFindUsagesContextSearch.
        var domain = solution.GetPsiServices().SearchDomainFactory.CreateSearchDomain(solution, includeLibraries);
        var bases = new HashSet<ICppLinkageEntity>();
        var overrides = new HashSet<ICppLinkageEntity>();
        var psi = solution.GetPsiServices();
        var declarator = target.GetResolveEntityFromDeclaredElement() as ICppDeclaratorResolveEntity;
        var method = declarator.FindGroupedFunction();
        if (method != null && CppInheritanceUtil.IsVirtual(method) == TriBool.True)
        {
            var hierarchy = CppMethodInheritanceInfo.GetCached(method);
            if (hierarchy != null)
                foreach (var parent in hierarchy.GetAllVirtualBases(skipImplicit: true, skipAliases: true))
                {
                    var baseEntity = CppLinkageEntityFactory.FromResolveEntity(parent.Method.Entity);
                    if (baseEntity != null) bases.Add(baseEntity);
                }
            var identity = CppLinkageEntityFactory.FromResolveEntity(declarator);
            if (identity != null)
            {
                var cache = solution.GetComponent<CppGlobalSymbolCache>().LinkageCache;
                overrides.UnionWith(CppInheritanceUtil.FindAllDerivedLinkageEntities(cache, identity).Keys);
            }
        }
        IDeclaredElement Declared(ICppLinkageEntity linkage) => new CppLinkageEntityDeclaredElement(psi, linkage);
        var targets = new[] { target }.Concat(bases.Select(Declared)).Concat(overrides.Select(Declared)).ToList();
        var indicator = NullProgressIndicator.Create(lifetime);
        var window = new UsageWindow(Math.Max(1, Math.Min(limit ?? 500, 5000)), after, lifetime);
        var search = new StreamingUsageSearch(targets, domain, window.Add);
        search.Search(indicator);
        indicator.CheckForInterrupt();
        var kindManager = OccurrenceKindManager.GetInstance(solution);
        var locations = new List<object>();
        foreach (var entry in window.Entries)
        {
            lifetime.ThrowIfNotAlive();
            var occurrence = entry.Occurrence;
            var key = entry.Point;
            if (entry.UnlocatedCount > 0)
            {
                locations.Add(new { path = key.Path, line = 0, column = 0, unlocated = entry.UnlocatedCount });
                continue;
            }
            var kinds = kindManager.GetOccurrenceKinds(occurrence);
            var type = UsageType(kinds, target);
            var container = new[] { occurrence.GetTypeElement(), occurrence.GetTypeMember() }
                .Select(envoy => envoy?.GetValidDeclaredElement()?.ShortName)
                .Where(name => !string.IsNullOrEmpty(name)).ToArray();
            string? match = null;
            if (occurrence is CppReferenceOccurrence { InDependentCode: true }) match = "DYNAMIC";
            else if ((bases.Count > 0 || overrides.Count > 0) && occurrence is ReferenceOccurrence reference)
            {
                var resolved = reference.PrimaryReference?.Resolve().DeclaredElement?.GetResolveEntityFromDeclaredElement();
                var linkage = CppLinkageEntityFactory.FromResolveEntity(resolved);
                if (linkage != null && bases.Contains(linkage)) match = "BASE";
                if (linkage != null && overrides.Contains(linkage)) match = "OVERRIDE";
            }
            locations.Add(new { path = key.Path, line = key.Line, column = key.Column,
                usageType = type, enclosingScope = container,
                match });
        }
        return new { symbol = QualifiedName(target), usages = locations, next = window.Next,
            bases = bases.Select(Declared).Select(Describe).ToArray(), overrides = overrides.Select(Declared).Select(Describe).ToArray() };
    }

    private static string QualifiedName(IDeclaredElement element) => DeclaredElementPresenter.Format(
        element.PresentationLanguage, DeclaredElementPresenter.QUALIFIED_NAME_PRESENTER, element).Text;

    private static object Describe(IDeclaredElement element)
    {
        var declaration = element.GetDeclarations().FirstOrDefault(d => d.GetNameDocumentRange().IsValid());
        if (declaration == null) return new { name = QualifiedName(element) };
        var range = declaration.GetNameDocumentRange();
        var coords = range.StartOffset.ToDocumentCoords();
        return new { name = QualifiedName(element), file = declaration.GetSourceFile()?.GetLocation().FullPath,
            line = (int)coords.Line + 1, column = (int)coords.Column + 1 };
    }

    private static string UsageType(ICollection<OccurrenceKind> kinds, IDeclaredElement target)
    {
        if (kinds.Contains(OccurrenceKind.Invocation) || kinds.Contains(OccurrenceKind.BaseMethodCall) ||
            kinds.Contains(OccurrenceKind.NewInstanceCreation)) return "METHOD_CALL";
        if (kinds.Contains(OccurrenceKind.InComment)) return "COMMENT";
        var type = target.GetElementType();
        if (type == CppDeclaredElementTypes.STRUCT_FIELD || type == CppDeclaredElementTypes.CLASS_FIELD ||
            type == CppDeclaredElementTypes.UNION_MEMBER) return "FIELD_ACCESS";
        return "REFERENCE";
    }
}
