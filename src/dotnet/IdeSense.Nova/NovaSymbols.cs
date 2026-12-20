using System.Collections.Generic;
using System.Linq;
using JetBrains.DocumentModel;
using JetBrains.ProjectModel;
using JetBrains.ReSharper.Feature.Services.Util;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Files;

namespace IdeSense.Nova;

internal static class NovaSymbols
{
    // Rider's McpSymbolNavigationHost.ResolveAt uses the document-based PSI lookup for both
    // references and declarations, including files without an editor.
    public static IDeclaredElement? Resolve(ISolution solution, DocumentOffset position) =>
        ResolveAll(solution, position).FirstOrDefault();

    public static IEnumerable<IDeclaredElement> ResolveAll(ISolution solution, DocumentOffset position) =>
        TextControlToPsi.GetDeclaredElements(solution, position, SourceFilesMask.ALL_FOR_PROJECT_FILE, out _)
            .Where(element => element.IsValid()).Distinct();
}
