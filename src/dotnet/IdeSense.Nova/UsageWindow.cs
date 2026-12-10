using System;
using System.Collections.Generic;
using System.Linq;
using JetBrains.Application.Progress;
using JetBrains.Lifetimes;
using JetBrains.ReSharper.Feature.Services.Cpp.Occurrences;
using JetBrains.ReSharper.Feature.Services.Navigation.Requests;
using JetBrains.ReSharper.Feature.Services.Occurrences;
using JetBrains.ReSharper.Feature.Services.Occurrences.OccurrenceInformation;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Search;

namespace IdeSense.Nova;

// ParallelFinder can visit files in a different order on two passes. Resume strictly after a source position.
internal sealed class UsagePoint(string path, int line, int column) : IComparable<UsagePoint>
{
    public string Path { get; } = path;
    public int Line { get; } = line;
    public int Column { get; } = column;

    public int CompareTo(UsagePoint other)
    {
        int files = string.CompareOrdinal(Path, other.Path);
        if (files != 0) return files;
        int lines = Line.CompareTo(other.Line);
        return lines != 0 ? lines : Column.CompareTo(other.Column);
    }
}

internal sealed class UsageWindow(int limit, UsagePoint? after, Lifetime lifetime)
{
    internal sealed class Entry(UsagePoint point, IOccurrence occurrence) : IComparable<Entry>
    {
        public UsagePoint Point { get; } = point;
        public IOccurrence Occurrence { get; private set; } = occurrence;
        public int UnlocatedCount { get; private set; } = point.Line == 0 ? 1 : 0;
        public int CompareTo(Entry other) => Point.CompareTo(other.Point);
        public void Merge(IOccurrence other)
        {
            if (Point.Line == 0) UnlocatedCount++;
            else if (Occurrence is CppReferenceOccurrence { InDependentCode: true }) Occurrence = other;
        }
    }

    private readonly SortedSet<Entry> entries = new();
    private bool hasMore;
    public IEnumerable<Entry> Entries => entries;
    public UsagePoint? Next => hasMore ? entries.Max.Point : null;

    // Finder guarantees that Merge calls for a search are serialized.
    public void Add(IOccurrence occurrence)
    {
        lifetime.ThrowIfNotAlive();
        if (occurrence is CppDeclarationOccurrence or CppRelatedDeclaredElementOccurrence) return;
        var path = occurrence.GetFileSystemPath();
        var point = path != null && !path.IsEmpty && occurrence is IHaveDocumentRangeOccurrence location
            ? new UsagePoint(path.FullPath, (int)location.DocumentCoords.Line + 1, (int)location.DocumentCoords.Column + 1)
            : new UsagePoint(path?.FullPath ?? "", 0, 0);
        if (after != null && point.CompareTo(after) <= 0) return;
        var entry = new Entry(point, occurrence);
        if (entries.TryGetValue(entry, out var existing)) existing.Merge(occurrence);
        else
        {
            entries.Add(entry);
            if (entries.Count <= limit) return;
            entries.Remove(entries.Max);
            hasMore = true;
        }
    }
}

// Preserve the native request's candidate selection, search domain and occurrence filters. A tool
// has no Usage View to populate: retain only the bounded page of distinct source positions.
internal sealed class StreamingUsageSearch(ICollection<IDeclaredElement> elements, ISearchDomain domain, Action<IOccurrence> visit)
    : SearchDeclaredElementUsagesRequest(elements,
        SearchPattern.FIND_USAGES | SearchPattern.FIND_IMPLEMENTORS_USAGES | SearchPattern.FIND_LATEBOUND_REFERENCES, domain)
{
    protected override void SearchReferences(SearchReferencesContext context, IProgressIndicator indicator, AsyncSearchResult unused)
    {
        var consumer = new Consumer(context.Consumer, visit);
        Solution.GetPsiServices().ParallelFinder.Find(context.SearchElements, context.SearchDomain, consumer, SearchPattern, indicator, Root);
    }

    private sealed class Consumer(ISearchResultsConsumer native, Action<IOccurrence> visit) : IFindResultConsumer<IOccurrence>
    {
        public IOccurrence? Build(FindResult result) => native.Build(result);
        public FindExecution Merge(IOccurrence value)
        {
            var merged = native.MergeWithResult(value);
            if (merged.IsOccurrenceCommitted) visit(value);
            return merged.FindExecution;
        }
    }
}
