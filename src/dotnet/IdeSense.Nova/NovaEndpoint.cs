using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using JetBrains.Application.BuildScript.Application.Zones;
using JetBrains.Application.Parts;
using JetBrains.DocumentManagers;
using JetBrains.DocumentModel;
using JetBrains.IDE;
using JetBrains.Lifetimes;
using JetBrains.ProjectModel;
using JetBrains.Rd;
using JetBrains.Rd.Base;
using JetBrains.Rd.Impl;
using JetBrains.Rd.Tasks;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Files;
using JetBrains.ReSharper.Psi.Caches;
using JetBrains.ReSharper.Psi.Modules;
using JetBrains.Rider.Model;
using JetBrains.Rider.Backend.Features;
using JetBrains.Util;
using JetBrains.Util.dataStructures.TypedIntrinsics;
using JetBrains.Util.DataFlow.Concurrency;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using Newtonsoft.Json.Serialization;

namespace IdeSense.Nova;

[ZoneMarker]
public class ZoneMarker : IRequire<ILanguageCppZone> { }

// Solution-scoped RD extension. The framework buffers calls until both ends bind the model.
internal sealed class NovaEndpoint : RdExtBase
{
    internal readonly RdCall<string?, string?> Query = new(
        Serializers.ReadString, Serializers.WriteString, Serializers.ReadString, Serializers.WriteString)
    {
        Async = true
    };

    protected override Action<ISerializers> Register => _ => { };

    public NovaEndpoint() => BindableChildren.Add(new KeyValuePair<string, object>("query", Query));
}

[SolutionComponent(Instantiation.ContainerAsyncPrimaryThread)]
public sealed class NovaHost
{
    private static readonly JsonSerializerSettings SerializerSettings = new()
    {
        ContractResolver = new CamelCasePropertyNamesContractResolver()
    };

    private readonly ISolution solution;
    private readonly IPsiFiles psiFiles;
    private readonly DocumentManager documents;
    private readonly IPsiCachesState caches;

    public NovaHost(ISolution solution, SolutionModel model, IPsiFiles psiFiles, DocumentManager documents, IPsiCachesState caches)
    {
        this.solution = solution;
        this.psiFiles = psiFiles;
        this.documents = documents;
        this.caches = caches;
        var endpoint = model.GetCurrentSolution().GetOrCreateExtension("IdeSenseNovaV1", () => new NovaEndpoint());
        endpoint.Query.SetAsync(Analyze);
    }

    private async Task<string?> Analyze(Lifetime lifetime, string? json)
    {
        var query = JObject.Parse(json ?? throw new ArgumentException("Missing C/C++ analysis request."));
        // The IntelliJ index can be ready before Nova has finished loading its primary C++ caches.
        await caches.IsPrimaryIdle.ToConcurrentProperty().WaitForLatestTrueAsync(lifetime);
        return await psiFiles.CommitWithRetryBackgroundRead<string?>(lifetime, () =>
        {
            using var context = CompilationContextCookie.GetExplicitUniversalContextIfNotSet();
            var path = VirtualFileSystemPath.Parse((string)query["path"]!, solution.GetInteractionContext());
            var modelFile = solution.FindProjectItemsByLocation(path).OfType<IProjectFile>()
                .Select(item => item.ToSourceFile()).FirstOrDefault(source => source != null);
            var document = modelFile?.Document ?? documents.GetOrCreateDocument(path);
            var line = (int)query["line"]!;
            var column = (int)query["column"]!;
            if (document == null)
                return JsonConvert.SerializeObject(new { error = $"No C/C++ document for {path.FullPath}." });
            if (line < 0 || line >= (int)document.GetLineCount() ||
                column < 0 || column > (int)document.GetLineLength((Int32<DocLine>)line))
                return JsonConvert.SerializeObject(new { error = $"The C/C++ source position {line + 1}:{column + 1} is outside {path.FullPath}." });
            var position = new DocumentOffset(document, document.GetLineStartOffset((Int32<DocLine>)line) + column);
            var result = (string)query["operation"]! switch
            {
                "definition" => solution.GetComponent<NovaDefinition>().Find(solution, position, lifetime),
                "explain" => solution.GetComponent<NovaExplanation>().Explain(solution, position, lifetime),
                "usages" => solution.GetComponent<NovaUsages>().Find(solution, position, lifetime, false, (JObject?)query["options"]),
                "usagesWithLibraries" => solution.GetComponent<NovaUsages>().Find(solution, position, lifetime, true, (JObject?)query["options"]),
                _ => throw new ArgumentException("Unknown C/C++ analysis operation.")
            };
            return JsonConvert.SerializeObject(result, SerializerSettings);
        });
    }
}
