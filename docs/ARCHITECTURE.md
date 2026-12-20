# Architecture

This file describes how the code works: the mechanism behind each tool, the code map and the
platform contracts. The goal, the scope and the design principles are in
[PRINCIPLES.md](PRINCIPLES.md). The process is in [CONTRIBUTING.md](CONTRIBUTING.md).

## Tool → backing mechanism

Each tool delegates to a platform API. This is **not** uniformly an extension point —
some tools use a platform service, plain PSI/VFS, or a processor that itself iterates EPs.
The "verified against" column cites the exact call site so a future reader can re-check in one grep.

| Tool | Backing mechanism | verified against |
|---|---|---|
| `ide_find_usages` | `SuperMethodsProvider.findDirectReferences` first (Java, Kotlin, PHP), else EP `FindUsagesHandlerFactory.EP_NAME` (Alt+F7 equivalence class), else `ReferencesSearch`; then EP `CustomUsageSearcher.EP_NAME` for each element of the handler; symbol anchor: `SymbolAnchorResolver` | `FindUsagesHandlerSearch.kt` / `FindUsagesTool.kt` / `SuperMethodsProvider.kt` |
| `ide_find_definition` | each target of Go to Declaration (Ctrl+B), in the order of the IDE: `PsiUtils.resolveTargetElements` — all targets of the first `GotoDeclarationHandler` with a result, else the target of the reference; when the reference resolves to no single element, the step of the IDE's `fromTargetEvaluator` on an `ImaginaryEditor`: the element of `TargetElementUtil.findTargetElement` with the flags of Go to Declaration, else `TargetElementUtil.getTargetCandidates` of the reference at the position — then `PsiElement.navigationElement` for each target | `FindDefinitionTool.kt` / `PsiUtils.kt` |
| `ide_find_class` | headless Go-to-Class popup: `PopupFaithfulClassSearch` → `GotoClassModel2` (Ctrl+N) | `FindClassTool.kt` / `PopupFaithfulClassSearch.kt` |
| `ide_find_file` | EP iteration: `ChooseByNameContributor.FILE_EP_NAME` (Go-to-File, Ctrl+Shift+N) | `FindFileTool.kt` |
| `ide_find_symbol` | headless Go-to-Symbol popup: `PopupFaithfulSymbolSearch` → `GotoSymbolModel2` (Ctrl+Alt+Shift+N) | `FindSymbolTool.kt` / `PopupFaithfulSymbolSearch.kt` |
| `ide_find_implementations` | EP: `DefinitionsScopedSearch.search()` (Ctrl+Alt+B) | `FindImplementationsTool.kt` |
| `ide_find_super_methods` | `LanguageServices.findSuperMethods()` — dispatches to `SuperMethodsProvider` EP per language (Ctrl+U) | `FindSuperMethodsTool.kt` / `handlers/LanguageServices.kt` |
| `ide_type_hierarchy` | EP: `LanguageTypeHierarchy` via `HierarchyTreeWalker`; Rust fallback: `RustTypeHierarchyFallback` (Strategy II) | `TypeHierarchyTool.kt` / `HierarchyTreeWalker.kt` |
| `ide_call_hierarchy` | EP: `LanguageCallHierarchy` via `HierarchyTreeWalker` | `CallHierarchyTool.kt` / `HierarchyTreeWalker.kt` |
| `ide_data_flow` | `SliceLanguageSupportProvider` of EP `com.intellij.lang.sliceProvider` → `SliceRootNode`/`SliceNode` walk (`SliceManager.createToolWindow` equivalence; Analyze Data Flow to Here / from Here) | `DataFlowTool.kt` / `SliceTreeWalker.kt` |
| `ide_file_structure` | EP: `LanguageStructureViewBuilder` → `TreeModelWrapper` + `SmartTreeStructure` (Structure view) | `FileStructureTool.kt` |
| `ide_read_file` | none — `PsiUtils.resolveVirtualFileAnywhere` / `PsiManager.findFile` (VFS + PSI) | `ReadFileTool.kt` |
| `ide_diagnostics` | multiple: `DaemonCodeAnalyzerEx` (open files) + `CodeSmellDetector` (closed files) + `BuildDiagnosticsCacheService` + `TestResultsCollector` | `GetDiagnosticsTool.kt` / `DiagnosticsAnalysisService.kt` |
| `ide_explain_symbol` | composes: anchor via `SymbolAnchorResolver`; quick doc via `DocumentationManager`, else `PsiDocumentationTargetProvider.EP_NAME`; facets via `SuperMethodsProvider` EP + `DefinitionsScopedSearch` + `FindUsagesHandlerSearch` + optional `DiagnosticsAnalysisService` | `ExplainSymbolTool.kt` / `SymbolAnchorResolver.kt` |
| `ide_index_status` | service: `DumbService.getInstance(project).isDumb` | `GetIndexStatusTool.kt` |
| `ide_sync_files` | none — `VfsUtil.markDirtyAndRefresh` + `LocalFileSystem` + `PsiDocumentManager.commitAllDocuments` | `SyncFilesTool.kt` / `AbstractMcpTool.kt` (`commitDocuments`) |
| `ide_install_plugin` | none — `PathManager.getPluginsDir()` + JDK `ZipInputStream` (zip-slip guarded) | `InstallPluginTool.kt` |
| `ide_restart` | none — `ApplicationManagerEx.getApplicationEx().restart(true)` (scheduled via `AppExecutorUtil`) | `RestartIdeTool.kt` |
| `ide_refactor_rename` | `RenameProcessor` + `RenamePsiElementProcessor` EP + `AutomaticRenamerFactory` EP iteration | `RenameSymbolTool.kt` |
| `ide_move_file` | `MoveFilesOrDirectoriesProcessor` (delegates to `MoveFileHandler` EP per language; PHP class files route through PhpStorm's class-move processor) | `MoveFileTool.kt` |

## Where a tool differs from the IDE on purpose

Each entry gives the difference, its reason and the code. "Mimic the IDE" is the default (see
[PRINCIPLES.md](PRINCIPLES.md)). A new deviation needs the sign-off of the owner of the
repository, and an entry here.

- **Find usages: base declarations and marks.** The tool searches the base declarations and the
  overriding declarations too, and it marks each usage that is not a sure match (`BASE`,
  `OVERRIDE`, `DYNAMIC`). The rule is "Marked false positives" in [PRINCIPLES.md](PRINCIPLES.md).
  The detail is in [Find Usages](#find-usages) (`FindUsagesHandlerSearch`, `UsageMatch`).
  A marked usage stays in the result also when the Find Usages window lists it in no state: for a
  TypeScript class of one project, WebStorm listed no usage in a Markdown backtick span, and the
  tool gives each one with `DYNAMIC`.
- **Find usages: Go literal keys of a same-named field.** The search leaves them out and counts
  them in a note. See the item "Left-out usages" of [Find Usages](#find-usages)
  (`GoFindUsages.isFieldKeyOfType`).
- **Find usages: no search of the Python class `object`.** Each class is a subclass of `object`, so
  these usages give almost no information. The PyCharm factory asks no question when the nearest
  super method is in `object`. A note names each skipped method
  (`PythonSuperMethodsProvider.skippedBaseDeclarations`, `SkippedBasesNote`).
- **Find usages: a note about the string literals with the name of a method.** For a method or a
  function, a note names the string literals of its language in the search scope whose whole
  value is the name, and the declaration (a constant, a field, a variable) whose value such
  a literal is. The IDE has no sign for a call by name through a string. In PhpStorm 2026.3
  (PS-263.7307.215), Find Usages of the Laravel policy method `AlbumPolicy::canAccess` of Lychee
  listed no line of the constant `CAN_ACCESS = 'canAccess'`, with the default options and with
  the option "Text occurrences", which takes no string of a PHP file. Rename with "Search in
  comments and strings" listed that line, among comments and other strings. The application
  calls the method only through the constant (`Gate::check(AlbumPolicy::CAN_ACCESS, ...)`), so
  the caller of the tool can report that the method has no other callers (#425). The note
  changes no row. The owner of the repository approved this deviation. See the item "String
  literals with the name" of [Find Usages](#find-usages) (`NameInStringNote`).
- **Usage types.** `usageType` is a vocabulary of the plugin (`UsageTypes`), not the usage types of
  the IDE. A usage inside a comment is always `COMMENT`, in each language: this is the rule of the
  platform group "Usage in comments" (`UsageTypeGroupingRule`). The other types come from
  substrings of PSI class names (`FindUsagesTool.classifyUsage`; see #27).
- **A scope with no source roots is an error.** For `project_production_files` or
  `project_test_files` in a project with no such source root, `ide_find_usages`, `ide_find_class`,
  `ide_find_file`, `ide_find_symbol` and `ide_find_implementations` return `scope_matches_no_files`.
  The IDE scope is empty there too, but an empty list reads as "no matches"
  (`BuiltInSearchScopeResolver.missingRootsReason`). The hierarchy tools give an empty tree, as the IDE does.
- **`ide_type_hierarchy` with `direction: both`.** The result is the union of the supertypes walk
  and the subtypes walk, as two lists, not the combined tree of the IDE. See
  [Why `direction: both` is a union](#why-direction-both-is-a-union) (`TypeHierarchyTool`).
- **`ide_type_hierarchy`: the name `anonymous`.** The Type Hierarchy window of WebStorm shows a
  TypeScript class expression (`new (class extends Server { ... })()`) with an icon and no text,
  and the class has no name. A result has no icon, so the tool gives the node the name
  `anonymous`, the text of the Go to Implementation list for the same class (#304)
  (`ClassLikePsi.descriptorDisplayName`, `ClassLikePsi.NO_NAME`). A node with a text in the
  hierarchy keeps that text (a Java anonymous class: `Anonymous class`), and a class with an empty
  name keeps it (a PHP anonymous class). `ide_call_hierarchy` keeps the text of the
  element as the name for such a node (for example `func() Module` for a Go field of a function
  type).
- **The order of same-name symbols.** `ide_find_symbol` and the name anchors put declarations before
  values (field, variable, property, constant, parameter), then a symbol in a file of its own name,
  then sort by file, line and column (`SameNameSymbolOrder`). The popup sorts by proximity to the file
  in the editor (`DefaultChooseByNameItemProvider.processByNames`, idea/262.8665.337); a headless call
  has no editor, so that order changes between IDE sessions. The order has no path rules: the IDE has none.
- **`ide_call_hierarchy` limits.** The default depth is 3 (maximum 20). The tree holds at most 200
  nodes below the root, because a callers tree can hold thousands of nodes. The walk adds a node’s
  immediate children before expanding each branch in order. A cut sets
  `truncated`, and the nodes after the cut show no children (`CallHierarchyTool`).
- **`ide_type_hierarchy` limits.** The default depth is 5 (maximum 20). The `supertypes` tree holds
  at most 200 nodes below the root, the limit of `ide_call_hierarchy`, and a cut sets `truncated`
  in the same way. The Type Hierarchy window has no limit. The tool expands all levels in one call,
  and each occurrence of a shared supertype gets its own supertypes, as in the window (#451). So a
  lattice of interfaces gives a tree that doubles at each level. The `subtypes` list has no limit
  (#281), and its walk expands a type at most one time for each level of `maxDepth` (#469)
  (`TypeHierarchyTool`, `HierarchyTreeWalker.MAX_NODES`).
- **`ide_type_hierarchy`: the `subtypes` list.** The Subtypes Hierarchy view of the IDE shows a
  tree. The tool gives `subtypes` as one flat list, and an entry has no link to its parent. The flat
  form comes from the first version of the tool, and the decision of #467 keeps it. A tree, choice 4
  of that issue, changes the shape of the result for each caller and needs a node limit (#281).
  When two branches share a subtype, the view shows it below each branch, each time with its own
  subtypes (#451). The list holds each subtype one time, at its first node in the depth-first order
  of the walk. A second entry of the same declaration has no parent link, so it gives the caller no
  information (#467) (`TypeHierarchyTool`, the local function `collectSubtypes`).
- **`ide_call_hierarchy` stops a recursion at the first repeat.** The walk gives no children to a
  node whose element is already on its own path from the root. Such a node has `children: null`
  (`HierarchyTreeWalker.walkRecursive`). The Java provider of the IDE has a rule of this kind
  itself (`JavaCallReferenceProcessor.isRecursiveNode`,
  `plugins/java/lib/modules/intellij.java.impl.jar`, IU-263.7307.200). The callers tree gives no
  children to such a node. The callees tree (`CalleeMethodsTreeStructure`) leaves out a callee
  that is already above the expanded node, so there only a direct self-call shows a repeat. The
  Kotlin and Rust providers have no such stop (`org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.calls`
  in `plugins/Kotlin/lib/modules/intellij.kotlin.codeInsight.jar`, IU-263.7307.200;
  `org.rust.ide.hierarchy` in `plugins/intellij-rust/lib/modules/intellij.rustrover.core.jar`,
  RR-263.7307.313), and the Callers window of RustRover lets a person expand a recursive function
  again and again. The tool expands all levels in one call, so without the rule each level of a
  recursion repeats the callers of the function down to `maxDepth` and uses up the node limit. No
  call is lost: the callers or callees of that element are at its first occurrence on the same
  path (`CallHierarchyRecursionTest`).
- **One row for a Go method that a type gets through an embedded pointer** (`ide_find_implementations`
  and `ide_explain_symbol`). GoLand gives the declared method and a light element for the promoted
  method. Both hits get the same position (`PsiUtils.positionElement`), and
  `ImplementationLocations.Collector` keeps one row for each position and name. The GoLand popup shows
  two equal rows only for a small result: a list that loads in the background keeps its rows in a
  `TreeSet` that compares the row texts (`BackgroundUpdaterTaskBase`,
  `GotoTargetHandler.createComparator`; GoLand 262.8665, `lib/intellij.platform.lang.impl.jar`).
- **Each implementation where the Go to Implementation popup joins rows** (`ide_find_implementations`).
  The popup keeps one row for implementations whose rows show the same texts: its list is a `TreeSet`,
  and the comparator compares a string that joins the presentable text, the container text and the
  location text of a row (`BackgroundUpdaterTaskBase`, `GotoTargetHandler.createComparator`,
  `GotoTargetHandler.GotoData.getComparingObject`; IU-263.7307.200,
  `lib/intellij.platform.lang.impl.jar`). The tool gives each implementation, as the Find tool window
  of the action does. For `Expression` of JetBrains/Exposed 1.5.0 the popup title says "186 found",
  and the tool and the Find tool window give 189: a module has two copies of two test files, so 3
  pairs of object expressions have equal row texts. The join keeps one of two declarations that are
  in different files and drops the other, so the tool does not mirror it (#388).
- **A `warnings` entry for a searcher that throws** (`ide_find_implementations` and
  `ide_explain_symbol`). The IDE runs the searchers of the implementation search in
  `ExecutorsQuery.processResults`. Its exception table for the call of a searcher (offsets 37 to
  55) passes over the searcher on `IndexNotReadyException` and throws a `ProcessCanceledException`
  again. It gives each other `Exception` to `LOG.error`, goes on with the next searcher, and after
  the last searcher returns `true`, as for a complete search (IU-263.7307.200,
  `lib/intellij.platform.core.jar`, offsets 59 to 95, where a `CancellationException` is thrown
  again as `CeProcessCanceledException`; IC-251.26927.53 and IU-253.28294.334, `lib/util-8.jar`,
  offsets 59 to 83, with no handler for `CancellationException`). For `Expression` of
  JetBrains/Exposed 1.5.0, a searcher of the Kotlin plugin threw for some minutes after the
  indexing. The popup of Go to Implementation had "55 found", and the Find tool window of the
  action had 58 results, of 189 outside that state. Whether the IDE showed a notice of an internal
  error was not observed. The tool returned 58 rows in the minutes after the indexing; the IDE
  window showed 58 results about 54 minutes later, in a second occurrence of the same exception;
  nobody compared the two lists (#387). The tool runs the same searchers in the same order,
  through the same query classes (a `UniqueResultsQuery` of an `ExecutorsQuery`): the searcher
  that the static initializer of `DefinitionsScopedSearch` registers for the extensions of
  `com.intellij.definitionsSearch`, then the extensions of `DefinitionsScopedSearch.EP_NAME`
  (`SmartExtensionPoint.getExtensions`, offsets 98 to 124). Each searcher runs in a `try`. Each
  `Exception` that is no `IndexNotReadyException` and no `CancellationException`, also a
  `ControlFlowException`, becomes a `warnings` entry that names the searcher and the exception,
  and a WARN record (with no throwable for a `ControlFlowException`); the search goes on as in the
  platform. An `IndexNotReadyException` stops the search, and the call gives the error
  `index_not_ready`; the implementations facet of `ide_explain_symbol` is then `null`, with a
  `warnings` entry. A cancellation goes on to `ExecutorsQuery`, and the platform decides. No entry
  comes for a failure in a search that a searcher runs inside itself (IU-263.7307.200:
  `ClassImplementationsSearch.processImplementations` calls `ClassInheritorsSearch.search` and
  `FunctionalExpressionSearch.search`, each an `ExecutorsQuery` of its own,
  `plugins/java/lib/modules/intellij.java.indexing.impl.jar`, offsets 9 and 38), in the second
  search of the tool for lambdas and method references (`addFunctionalExpressionImpls`), on a later
  page whose rows come from a new search because the first collection was full (a page from the
  cursor has no `warnings` key), or for a cancellation. The rule is "No silent drop" in
  [PRINCIPLES.md](PRINCIPLES.md) (`ImplementationLocations.searchDefinitions`). A searcher that
  other code adds with `registerExecutor` on `DefinitionsScopedSearch.INSTANCE` is not in the list
  of the tool: in the jars of the IDEs of version 2026.3 and of IC-251.26927.53, only the static
  initializer does that, and a platform test checks the form of the list of the platform.
- **`ide_find_super_methods` at a method that a Go interface declares.** The tool returns that method
  with an empty hierarchy: a method of an interface has no super method. Go to Super of GoLand works
  on the interface type at this position. The tool gives the type result for a position on the type
  name or on an embedded interface (`GoSuperMethodsProvider.tryInterfaceMethodAnchor`).
- **The Rust type hierarchy is code of the plugin.** RustRover registers no type hierarchy provider,
  so no IDE view exists to mirror (`RustTypeHierarchyFallback`, `RustTypeHierarchyImpl`; see #185).
- **The qualified name of a Go field or method.** The tool puts the package and the type before the
  name: `package.Struct.field`, `package.Struct.Mutex` for an embedded `sync.Mutex`,
  `package.Receiver.Method` and `package.Interface.method`. A field and an interface method get the
  name of the nearest enclosing type declaration, also inside an anonymous struct. A field with no
  enclosing type declaration (an anonymous struct of a `var`, a parameter or a literal) gets
  `package.field`. The Go plugin registers no `qualifiedNameProvider`. Its own name,
  `GoNamedElementImpl.getQualifiedName`, is different: a field gets `package.field`
  (`GoPsiImplUtil.getFqn`), a method gets `Receiver.Method`, and an interface method gets the
  presentation text of the enclosing `GoSpecType` and the name, with no package
  (`plugins/go-plugin/lib/modules/intellij.go.impl.jar`, GO-263.7307.211). With these names, the
  fields of one name in two structs of one package get one name, and so do the methods of two types
  of one name in two packages (#136) (`QualifiedNameUtil.goFallback`).
- **The qualified name of a Kotlin type alias.** The tool gives the package and the name
  (`org.example.Alias`), and for an alias in a class or object the name of that class in front. The
  IDE gives no name: Copy Reference uses `KotlinQualifiedNameProvider`, which reads
  `KtClassOrObject`, `KtFunction`, `KtProperty` and `KtSimpleNameExpression` and has no code for
  `KtTypeAlias` (`plugins/Kotlin/lib/modules/intellij.kotlin.base.codeInsight.jar`, IU-263.7307.200).
  With the name, an agent can tell the alias from another declaration of the same name (#278)
  (`QualifiedNameUtil.kotlinFqName`, which reads `KtNamedDeclaration.getFqName`).
- **The qualified name of a Python variable.** For a variable at module level or in a class body (a
  `PyTargetExpression`), the tool gives the dotted name of `PyQualifiedNameOwner.getQualifiedName()`:
  `beets.__version__`, `enums.Channel.ALPHA`. The IDE gives no name: Copy Reference copies the path
  and the line (`beets/__init__.py:13`, `src/enums.py:8`; PY-263.7307.329), because
  `PyQualifiedNameProvider` names only a `PyClass` and a `PyFunction`
  (`intellij.python.community.impl.jar`, build 262.8665). With the name, an agent can tell a class
  attribute from an attribute of the same name in another class (#176) (`QualifiedNameUtil`, the
  fallback for `PyQualifiedNameOwner`). An instance attribute (`self.x`) and a local variable get no
  name.
- **`ide_file_structure`: the line of a node that a Rust macro call makes.** The tool gives the line
  of the macro call: the line of the navigation element of the node, when that element is in the
  outlined file (`FileStructureTool.lineOf`). The Structure tool window of RustRover shows such a
  node, but a click or Return on it does not move the caret, and the navigation bar shows a file of
  the macro expansions (RR-263.7307.313). The node has no line of its own in a source file. Go to
  Symbol of RustRover goes to the macro call for the same item (#190).
- **`ide_file_structure`: the name `{}`.** The JavaScript structure view gives no text to an object
  literal that is not the right side of an assignment, for example an object in an array
  (`JSStructureItemPresentation.buildPresentationForElement`,
  `plugins/javascript-plugin/lib/modules/intellij.javascript.structureView.jar`, WS-263.7307.202).
  The File Structure popup shows such a node with an icon and no text. A text tree has no icon, so
  the tool gives the node the name `{}` and keeps its children (#198) (`FileStructureTool.nodeName`).
- **`ide_file_structure`: a name and a signature of one line, cut at 80 characters when they had a
  line break and are longer.** For an element with no name, the JavaScript structure view gives the
  source text of the element, also over several lines. The popup shows the node in one row and cuts
  the text at the width of the popup. The tool puts one space in place of each run of white space in
  a name of each language. It cuts only a name that had a line break and is longer than 80
  characters, after 79 characters, and adds `…`. A name with no line break stays complete, so a long
  function signature stays whole (#199) (`FileStructureTool.nodeName`). The signature, the location
  text of the IDE, gets the same rule after the white space at its two ends goes away: in WebStorm
  the location text of an OpenAPI node is its description, which can have many lines (#335)
  (`FileStructureTool.nodeSignature`).
- **`ide_file_structure` in dumb mode: `index_not_ready`.** The Structure window shows an outline in
  dumb mode, but the text of a node can be reduced then. The Java structure view calls
  `DumbService.isDumb` and leaves out the types and the initializers (`PsiMethodTreeElement`,
  `JavaVariableBaseTreeElement`; `plugins/java/lib/java-impl.jar` of IC-251.26927.53,
  `intellij.java.structureView.jar` of IU-262.8665.337). Such an outline has the same lines as the
  full outline, so the caller cannot see that it is reduced. In RustRover the structure view throws
  the platform `IndexNotReadyException` in dumb mode (seen in RustRover 2026.2, RR-262.8665.323; the
  trace is in #174). The tool checks for dumb mode as the other tools that need the index (#174)
  (`FileStructureTool.doExecute`).
- **`ide_file_structure`: at most 1000 nodes, in level order.** The tool reads the structure tree
  level by level and stops at 1000 nodes, so the upper levels are complete and the deepest levels
  are cut first. A cut sets `truncated`. Each node whose children the limit cut ends its line
  with `[children cut]`, and so does the file line when the limit cuts the top level
  (`FileStructureTool.walk`, `TreeFormatter.CHILDREN_CUT_MARK`). A JSON file of 293 KB gave an
  outline of 2604 nodes and a response of 326 KB (#150). For other JavaScript files the structure
  view gave a node whose children are a copy of the root tree. For one JavaScript file the walk
  with no limit did not return, at a depth of 629 nodes or more, and the File Structure popup
  showed the outline of that file in less than 10 s (#177). The Structure tool window does not
  read the whole tree at the start. It puts an `AsyncTreeModel` over a `StructureTreeModel`, and
  the `AsyncTreeModel` reads the children of a node when the tree asks for them: `getChildCount`
  and `getChild`, and `isLeaf` for a node with the leaf state `ASYNC`
  (`lib/intellij.platform.ui.tree.jar`). At the start the window opens the tree to
  `getMinimumExpandDepth` levels (`TreeUtil.expand`; 2 levels when the model is no
  `StructureViewModel.ExpandInfoProvider`). Below that, a node opens when a person opens it, or
  by the auto-expand rules of `StructureViewComponent$MyExpandListener.treeNodesInserted`: the
  single new child of a node when `ExpandInfoProvider.isSmartExpand` is true, and each new child
  that `isAutoExpandNode` accepts (`ExpandInfoProvider.isAutoExpand`), above a depth that the
  registry value `ide.tree.autoExpandMaxDepth` sets (`StructureViewComponent`,
  `plugins/platform-structureView-plugin/lib/modules/intellij.platform.structureView.jar`,
  IU-263.7307.200). The tool has no tree that opens nodes on request, so it gives the upper
  levels first.
- **`ide_data_flow` limits.** The Dataflow window has no limit: it computes the children of a row
  when its user opens the row. The tool walks the tree breadth first and stops at `maxNodes` rows, at
  `maxDepth` (no default) or at a time limit, because a data-flow tree of a large project can hold
  thousands of rows. A row that a limit stops gets `truncated`, and a note gives the count for each
  reason. The values are in "Limits" of [The walk](#the-walk) (`DataFlowTool`, `SliceTreeWalker`).
- **`ide_data_flow`: the mark `duplicate`.** When a usage occurs two or more times in the tree, the
  window gives the children to one copy and shows each other copy with no children and no mark. The
  tool marks such a copy `duplicate: true` from the state of the platform node
  (`SliceNode.getDuplicate()`), so that an agent does not read the copy as the end of the flow. See
  "The duplicate mark" in [The walk](#the-walk).
- **`ide_data_flow`: the copy that holds the children.** When a usage occurs two or more times in
  the tree, the window gives the children to the copy that it loads first, so the order of the
  clicks of its user can change the copy. Expand All loads the rows depth first from the top. For
  an anchor in OpenRefine it gave the children to a copy at depth 4, and the tool gives them to a
  copy at depth 2 (#480). The tool walks breadth first and gives the children to the first copy in
  breadth-first order, at the lowest depth that has a copy. The window shows the same tree when its
  user opens the paths to the shallow copies first (#480). The window has no single tree for such
  an anchor, and the tool must give one tree for one input. Breadth first, the limits cut these
  children last: the walk adds the rows level by level, so `maxNodes` cuts the deepest level first,
  and `maxDepth` cuts them only when the shallowest copy is at the limit. The duplicate check of a
  row comes before its limit check. So a depth-first walk could reach a deep copy at `maxDepth`
  first: that copy would get no children, each other copy would be a duplicate, and no row would
  hold the children. See "Which copy holds the children" in [The walk](#the-walk)
  (`SliceTreeWalker`, `Walk.visit`, `Walk.expand`).
- **`ide_data_flow`: a filter that does not parse is an error.** The dialog drops such a filter at
  OK and runs with no filter. The tool returns the parse error, so that the agent gets no result
  that it did not ask for. See [Not in the tool](#not-in-the-tool) (`DataFlowTool`).
- **`ide_data_flow`: fixed defaults.** The dialog shows the options of its last use. The tool uses
  only its parameters, with the defaults of a new IDE, so that a call gives the same result whatever
  a person last chose in the dialog. See [Not in the tool](#not-in-the-tool).

## Project Structure

Package map under `src/main/kotlin/com/github/vcth4nh/idesense/`
(file list is `ls`-derivable — this documents *purpose*, which is not):

- `server/` — MCP infra: `McpServerService` (app-level lifecycle), `JsonRpcHandler`,
  `ProjectResolver` (multi-project/workspace), `transport/` (Ktor CIO + SSE), `models/`
- `tools/` — one class per MCP tool. `AbstractMcpTool` (VFS refresh and document commit before
  `doExecute()` only when `syncExternalChanges` is on, off by default; threading helpers),
  `ToolRegistry` (data-driven registration),
  `schema/SchemaBuilder` (all tool input schemas), `SymbolAnchor`/`SymbolAnchorResolver` (see
  "Symbol Anchors"). Subpackages: `navigation/` (incl. the note builders `BaseDeclarationsNote`,
  `OverridingDeclarationsNote`, `SkippedBasesNote`, `DroppedUsagesNote`, and `structure/`, the
  modifier text of `ide_file_structure`), `intelligence/`,
  `project/` (incl. `InstallPluginTool`/`RestartIdeTool` dev-loop), `refactoring/`, `models/`
  (the result data classes)
- `tools/navigation/hierarchy/` — **IDE extension-point delegation** for
  `ide_call_hierarchy`/`ide_type_hierarchy`. `HierarchyTreeWalker` drives the IDE's own
  `HierarchyProvider` browser/tree-structure headlessly; `ClassLikePsi` is the cross-IDE
  PSI reflection layer (kind/qualifiedName/name without compile-time language deps);
  `HierarchyScope`; `RustTypeHierarchyFallback`/`Impl` (Strategy II — RustRover
  ships no type-hierarchy provider). See "Hierarchy Tools" below.
- `tools/navigation/dataflow/` — the data-flow tree of `ide_data_flow`: `SliceProviders` (the
  slicer providers of each language), `SliceTreeWalker` (the breadth-first walk of the IDE's
  slicer nodes), `SliceRows` (the row data). See "Data Flow" below.
- `handlers/` — `LanguageServices` (object with `getKind`/`findSuperMethods` dispatch)
  backed by `LanguageKindResolver` and `SuperMethodsProvider` IntelliJ `LanguageExtension`
  EPs (declared in `plugin.xml`). Also: `PopupFaithfulSymbolSearch`/`ClassSearch`
  (headless Go-to-Symbol popup model), `SameNameSymbolOrder`, `SymbolDataConverter`,
  `LanguageDisplayName`, `BuiltInSearchScope*`, `FindUsagesHandlerSearch` (with the language parts
  `go/GoFindUsages`, `javascript/JavaScriptFindUsages`, `markdown/MarkdownFindUsages`),
  `HandlerDataClasses` (wire-format data classes). `handlers` does not import `tools`. The
  `LanguageKindResolver` and `SuperMethodsProvider` implementations of a language are in
  `handlers/<lang>/`.
- `constants/` — `ToolNames`, `ParamNames`, `UsageTypes`, `UsageMatch` (the marks of a usage),
  `UsageDrop` (the kinds of a left-out usage)
- `util/` — `QualifiedNameUtil` (QualifiedNameProvider EP delegation + Go/Rust
  fallbacks), `ClassResolver`, `ProjectUtils`, `PsiUtils`, `PluginDetectors`,
  `ThreadingUtils`, `LinePreview`
- `settings/`, `startup/`, `ui/` — config + configurable, startup activities, tool-window UI.
  The tool window takes its actions from `actions/`, its icons from `icons/` and its command list
  from `history/` (`CommandHistoryService`).
- `exceptions/`: `McpException` and its subclasses.

Resources: `src/main/resources/META-INF/` (`plugin.xml` and the optional `*-features.xml`
language extensions).

Tests: `src/test/kotlin` (the test kinds are in [CONTRIBUTING.md](CONTRIBUTING.md#test-kinds),
"Test kinds"), live harness in `live-test/`.

## Architecture Concepts

### Workspace / Multi-Module Project Support

The plugin supports workspace projects where a single IDE window contains multiple sub-projects
represented as modules with separate content roots:

- **Project resolution** (`ProjectResolver.resolve`): Checks exact basePath → module content roots → subdirectory match
- **File resolution** (`AbstractMcpTool.resolveFile`, `PsiUtils.resolveLocalFile`): Tries basePath, then module content roots
- **Relative path computation** (`ProjectUtils.getRelativePath`): Strips the matching content root prefix
- **VFS/PSI sync** (`AbstractMcpTool.ensurePsiUpToDate`): Refreshes all content roots, not just basePath. It runs only when `syncExternalChanges` is on.
- **Error responses**: `ProjectResolver` builds `available_projects`. The setting `availableProjectsMode` selects the expanded or the compact list (see "Settings" in [README.md](../README.md#settings)).
- **All open projects at once**: with no `project_path`, a tool that implements `AllProjectsTool` (today `ide_index_status`) answers for each open project instead of `multiple_projects_open`. It is a separate interface that a tool implements when it can answer for each open project, not a default method of `McpTool`.

Key utility: `ProjectUtils.getModuleContentRoots(project)` returns all module content root paths.

### MCP Server Architecture

The server exposes tools only (for example `ide_refactor_rename`, `ide_find_usages`), no prompts and
no resources. `JsonRpcHandler` answers the JSON-RPC methods `initialize`,
`notifications/initialized`, `ping`, `tools/list` and `tools/call` (`JsonRpcMethods`).
In `tools/list`, a tool with `McpTool.readOnly` gets `"annotations": {"readOnlyHint": true}`, and
another tool gets no `annotations` key. A client can then run several calls of the read-only tools
at the same time, and it can send a call a second time when the connection closed before the
answer. So a tool gets `readOnly` only when two of its calls at the same time are safe (#449).

**Server Infrastructure:**
- Custom embedded **Ktor CIO** HTTP server (not IntelliJ's built-in server)
- The port, the host and the other server settings are in "Settings" of [README.md](../README.md#settings)
- **Non-loopback bind is opt-in.** There is no auth token on any transport, so a non-loopback host (`0.0.0.0`, a LAN address, …) hands every enabled tool to anything that can reach the port. `ServerHostPolicy` is the single choke point on every bind path: a non-loopback host is honored only when the user has ticked **Allow non-loopback bind**; otherwise the server falls back to loopback, stays running (local agents keep working), and warns via notification. Every URL the plugin reports — status panel, generated client configs — is built from the host actually bound, never the configured one
- Single server instance across all open projects

**Key Server Classes:**
- `McpServerService` - Application-level service managing server lifecycle
- `KtorMcpServer` - Embedded Ktor CIO server with CORS support
- `KtorSseSessionManager` - SSE session management using Kotlin channels
- `JsonRpcHandler` - JSON-RPC 2.0 request processing

**Transport**: This plugin supports three transport modes with JSON-RPC 2.0. A tool result that `StructuredToolResult` builds includes native `structuredContent` (MCP 2025-11-25). Only `AbstractMcpTool.createSuccessResult` (today the empty-file answer of `ide_file_structure`) and the fallback for a formatting failure give a result with text only. The text content block mirrors the structured content for backward compatibility: in **JSON** mode (default) it contains the serialized JSON; in **TOON** mode it contains the TOON representation instead. The format is controlled by the **Response Format** setting.

*Streamable HTTP (Primary, MCP 2025-11-25):*
- `POST /mcp/streamable-http` → Stateless JSON-RPC requests/responses
- `GET /mcp/streamable-http` → 405 Method Not Allowed
- `DELETE /mcp/streamable-http` → 405 Method Not Allowed
- Protocol version is negotiated on `initialize` (the versions in `McpConstants.SUPPORTED_PROTOCOL_VERSIONS`); streamable-HTTP defaults to 2025-11-25

*Legacy SSE (MCP 2024-11-05):*
- `GET /mcp/sse` → Opens SSE stream, sends `endpoint` event with POST URL
- `POST /mcp?sessionId=<id>` → 202, the answer is an SSE `message` event (`POST /mcp/sse` goes to the same handler)

*Stateless (legacy):*
- `POST /mcp` with no `sessionId` → immediate JSON, default protocol `McpConstants.LEGACY_MCP_PROTOCOL_VERSION`

### IDE-Specific Defaults

Server names and default ports come from `IdeProductInfo.IdeProduct` (`util/IdeProductInfo.kt`).
The table for a user is in [README.md](../README.md#ide-specific-defaults), "IDE-Specific
Defaults". `IdeProductInfo` has a Rider entry, but `plugin.xml` marks the plugin incompatible
with Rider (`incompatible-with`).

## Multi-Language Architecture

Three mechanisms — pick by whether the platform exposes a usable extension point
(see "Delegate to the platform" in [PRINCIPLES.md](PRINCIPLES.md)):

**1. IDE extension-point delegation (preferred).** `ide_call_hierarchy` /
`ide_type_hierarchy` drive the IDE's own machinery — no per-language handlers. See
"Hierarchy Tools" below. Qualified names everywhere go through `QualifiedNameUtil` →
`QualifiedNameProvider` EP.

**2. `LanguageServices` dispatch object (where no universal EP fits).** Used for kind
resolution and `ide_find_super_methods`.

- `LanguageServices` (`handlers/LanguageServices.kt`) — object with `getKind(element)`
  (dispatches to `LanguageKindResolver` EP → `LanguageFindUsages.getType()` fallback →
  className fallback) and `findSuperMethods(element, project)` (dispatches to
  `SuperMethodsProvider` EP). `plugin.xml` declares both EPs.
- `LanguageKindResolver` / `SuperMethodsProvider` — IntelliJ `LanguageExtension` EPs.
  Each language registers its implementations in its `<lang>-features.xml`. The
  implementations use reflection where needed to avoid compile-time deps on language plugins
  (prevents `NoClassDefFoundError` in IDEs lacking them). JavaScript and TypeScript register
  only a `SuperMethodsProvider`, so their kind comes from the two fallbacks of `getKind`.

**3. `DefinitionsScopedSearch` EP delegation.** `ide_find_implementations` runs the searchers
of the platform's `DefinitionsScopedSearch.search()` — the same API behind Ctrl+Alt+B — through
the same query classes, with one `try` for each searcher (see "A `warnings` entry for a searcher
that throws" above).
Works for all languages (each plugin registers its own `QueryExecutor`).

**Registration flow** (`ToolRegistry`, during `McpServerService` init):
1. `registerUniversalTools()` — tools that work in every IDE (incl. `ide_refactor_rename`,
   `ide_sync_files`, `ide_find_implementations`, `ide_install_plugin`/`ide_restart`)
2. `registerLanguageNavigationTools()` — the hierarchy tools, `ide_find_super_methods`
   (gated by `LanguageServices.hasAnySuperMethodsProvider()`) and `ide_data_flow`
   (gated by `SliceProviders.languageNames()`)

## Hierarchy Tools (IDE Extension-Point Delegation)

`ide_call_hierarchy` / `ide_type_hierarchy` do **not** re-implement traversal. They drive
the IDE's own `HierarchyProvider` headlessly so output matches the IDE's Hierarchy tool
window. Code in `tools/navigation/hierarchy/`:

- **`HierarchyTreeWalker`** — the engine. Resolves `LanguageCallHierarchy` /
  `LanguageTypeHierarchy` for the element's language, calls `provider.getTarget()` /
  builds the provider's browser, reflectively invokes the protected
  `createHierarchyTreeStructure(typeName, element)`, and walks the resulting
  `HierarchyNodeDescriptor` tree up to `maxDepth` and an optional node budget (`maxNodes`).
  The subtypes walk records for each PSI element the levels that were left when it expanded the
  element. It expands a later node of the element only when more levels are left there. The walk
  goes depth-first, so it can meet a type first deep in the tree, with few levels left. With this
  rule, the flat list of `ide_type_hierarchy` has each subtype inside `maxDepth`, in each order of
  the branches (#469). Each new expansion of a type needs more levels than the earlier ones, so a
  type is expanded at most `maxDepth` times, and a cycle of types in code with an error ends. A
  later node with no more levels left is still a node of the tree, with no subtypes below it. The
  list holds each type one time, at its first node (#467). Call walks and the
  supertypes walk ask the language provider for the children of each occurrence. The Call Hierarchy windows of
  IntelliJ IDEA (IU-263.7307.200) and RustRover (RR-263.7307.313) both expanded a shared caller
  under each of two branches. For a self-call, IDEA showed a leaf and RustRover allowed repeated
  expansion (#424). The Supertypes Hierarchy view of IntelliJ IDEA (IU-263.7307.200) showed a
  shared supertype with its own supertypes under each of two branches (#451). A call walk or a
  supertypes walk gives no children to a node whose element is already on its own path from the
  root (see "`ide_call_hierarchy` stops a recursion at the first repeat" in
  [Where a tool differs from the IDE on purpose](#where-a-tool-differs-from-the-ide-on-purpose)).
  For types, only code with an error has such a cycle.
  **Strategy I.**
- **`BrowserBackedResolver`** (in the walker) — resolves each descriptor's logical
  element, preferring `descriptor.getEnclosingElement()` (the IDE's own "logical owner"
  notion) over the browser's `getElementFromDescriptor`. Normalizes Rust callers (whose
  browser returns the call site) to the enclosing method like every other language.
- **`ClassLikePsi`** — cross-IDE PSI reflection: `kind` (delegates to
  `LanguageServices.getKind()`), qualified/display name, walk-up to
  class-/method-like. Uses `Class.forName` + `isInstance` so a single binary runs in
  PyCharm/GoLand/RustRover/etc. without compile-time language-plugin refs. Element
  `kind` is the one thing with no universal
  API — classification here is unavoidably per-language.
- **`HierarchyScope`** — enum mapping wire values (`all`, `production`, `test`,
  `this_class`, `this_module`) to the IDE's hierarchy scope-type strings. `all` maps
  to `SCOPE_ALL` deliberately (matches the IDE's default-selected tab; `SCOPE_PROJECT`
  = "Production" yields an empty scope in projects with no production source roots,
  e.g. JS/TS — which silently emptied callers).
- **`RustTypeHierarchyFallback` / `RustTypeHierarchyImpl`** — **Strategy II.** RustRover
  registers a call-hierarchy provider but **no** type-hierarchy provider, so Rust type
  hierarchy uses a relocated hand-rolled algorithm that synthesizes descriptors. This is
  the only language without full EP delegation.

### Why `direction: both` is a union

`TypeHierarchyBrowserBase` (`lib/intellij.platform.lang.impl.jar`) has three hierarchy types:
`getSupertypesHierarchyType()`, `getSubtypesHierarchyType()` and the combined
`getTypeHierarchyType()` ("Class {0}"). `HierarchyTreeWalker` never asks for the combined type, and
`TypeHierarchyTool` runs one walk for each direction. The call hierarchy maps one to one
(`CallHierarchyBrowserBase.getCallerType()`, `getCalleeType()`). The combined branch of
`createHierarchyTreeStructure` in each language (bytecode of the language plugins):

| Language | Browser → tree structure of the combined view | Headless |
|---|---|---|
| Java | `TypeHierarchyBrowser` → `TypeHierarchyTreeStructure` | yes |
| Kotlin (K2) | `KotlinTypeHierarchyBrowser` → `KotlinTypeHierarchyTreeStructure`; its `createSuperClasses` asserts the EDT and runs a modal task (`analyzeInModalWindow`) | no |
| Python | `PyTypeHierarchyBrowser` → `PyTypeHierarchyTreeStructure` | yes |
| JavaScript, TypeScript | `JSTypeHierarchyBrowser` → `JSTypeHierarchyTreeStructure`; TypeScript has no provider of its own and gets the JavaScript one through its base language | yes |
| PHP | `PhpTypeHierarchyBrowser` → `PhpTypeHierarchyTreeStructure` | yes |
| Go | `GoTypeHierarchyBrowser` returns null for the combined type | no view |
| Rust | no type hierarchy provider (only `RsCallHierarchyProvider`) | no view |

Only the two separate walks work headless in all eight languages.

### Scope

`HierarchyTreeWalker.applyBrowserScope` writes the scope string of `HierarchyScope` into the
per-call browser by reflection: into the `myScope` of the sheet, as the current sheet, and into the
own `myScope` of a browser that overrides `getCurrentScopeType()` (GoLand's
`GoCallHierarchyBrowser`). The base `HierarchyTreeStructure.getSearchScope` maps "Production" to the
production files (in source content, not in test sources), "Test" to the test files, "This Class"
to a `LocalSearchScope` of the element, "This Module" to `Module.getModuleScope(true)`, and each
other value to the all scope. `ide_type_hierarchy` accepts only `all`, `production` and `test`
(`HierarchyScope.TYPE_HIERARCHY_SCOPES`). The language plugin decides whether a value has an effect:

| Language | Call hierarchy | Type hierarchy |
|---|---|---|
| Java, Kotlin | the base mapping | the inheritor search takes the scope |
| Python | the base mapping | no effect: `PyClassInheritorsSearch.search(PyClass, boolean)` has no scope parameter |
| PHP | the base mapping | no effect: `PhpSubtypesHierarchyTreeStructure` takes no scope |
| JavaScript, TypeScript | the base mapping | no effect: `JSSubtypesHierarchyTreeStructure` takes no scope |
| Go | the browser reads its own `myScope`; the GoLand window has its own scope list (`GoChangeScopeAction`) with no Production, This Class or This Module entry | the scope applies |
| Rust | no effect: `RsCallHierarchyBrowser.prependActions` removes the scope action, and `RsCallerTreeStructure` searches the references with a null scope | the scope applies through the plugin code (`HierarchyScope.resolveGlobalScope` in `RustTypeHierarchyImpl`) |

The project model decides the rest: `production` and `test` are empty without such source roots,
and `this_module` covers the whole project when it has one module. RustRover takes its test source
roots from the Cargo layout, the `tests/` and `benches/` folders of a crate
(`CargoProjectServiceKt.setup`); `RsTestSourcesFilter.isTestSource` accepts only doctest injections
(`intellij-rust.jar`).

### The per-call browser and the client session

- **Construction.** Each walk creates a browser through `createHierarchyBrowser`, on the calling
  thread, inside the read action: the platform rejects `invokeAndWait` there, and the constructors
  only allocate Swing components that nothing shows (`HierarchyTreeWalker.createBrowserHeadless`).
- **Disposal.** The constructor of `HierarchyBrowserBaseEx` registers a `SingleAlarm` under the
  browser, so a browser that nobody disposes leaks a panel and a timer for each call.
  `HierarchyWalkResult` owns the browser and is `AutoCloseable`; the tools close it after the
  conversion, and `releaseOnFailure` disposes the browser of a failed build. `dispose()` has no EDT
  assertion and changes no Swing state, so `disposeBrowser` runs inside the read action.
- **Client session.** The browser constructor creates the project service `HierarchyBrowserManager`
  (`client="all"`: one instance for each client session), which registers the "Hierarchy" tool
  window. The MCP thread has no `ClientId`, so in remote development a second instance would
  conflict with the instance of the GUI session. Thus `HierarchyTreeWalker.walk` runs under
  `ClientId.withExplicitClientId(guiClientId(project))`. `ClientId` and `ClientSessionsManager` are
  `@ApiStatus.Internal` on the class (`lib/intellij.platform.core.jar`, 2026.2), with no public
  replacement. Thus `build.gradle.kts` pins `pluginVerification.failureLevel` to
  `COMPATIBILITY_PROBLEMS`, which keeps the use of internal API a warning (#74).

### A class as the anchor of a call hierarchy

The walker builds no hierarchy when `getTarget` of the provider gives no target: the IDE action is
then disabled (`BrowseHierarchyActionBase.isEnabled`, `lib/intellij.platform.lang.impl.jar`), and
`createHierarchyBrowser` of several providers casts its argument to the type of a target. For a
class, `getTarget` gives (bytecode of the 263 builds):

- Java: the default constructor of a class that declares no constructor
  (`LightDefaultConstructor.create`; build 253 has no such branch), and a record itself. No target
  for another class.
- Kotlin: the class, unless it is an interface (`getCallHierarchyElement`).
- Python: the class.
- Rust: a struct (`RsFieldsOwner`). No target for an enum or a trait.
- JavaScript, TypeScript, Go and PHP: no target.

A position on the name of a declaration that no method encloses gives the provider that declaration
(`PsiUtils.resolveTargetElement`), as the editor does with `TargetElementUtil` and
`ELEMENT_NAME_ACCEPTED` (#443). When the anchor is a class-like element
(`ClassLikePsi.isClassLike`), `CallHierarchyTool` replaces the failure of the walker with an error
that names the class and asks for a constructor or a method. The error ends with the constructors
that the class declares, with the position of each name (`ClassLikePsi.declaredConstructors`: the
method-like children with the kind `CONSTRUCTOR`). A PHP `__construct` has the kind `METHOD`, so the
error of a PHP class lists no constructor. The check looks at the input, not at the cause of the
failure. The message of the walker goes to the log at INFO. Another anchor with no
target gets the "no method" error. `ide_type_hierarchy` gives its "no class" error for a position
with no target, for example on a `package` or `import` line.

Related issues: #218, #223 and #225 (Go call hierarchy), #224 (Python property), #185 (Rust subtypes),
#443 (a position on a class or field name).

## Data Flow

`ide_data_flow` gives the tree of the IDE actions "Analyze Data Flow to Here" and "Analyze Data
Flow from Here" (the slicer). It does no analysis of its own: it walks the nodes of the Dataflow
window, with no window. Code: `DataFlowTool` and `tools/navigation/dataflow/`. The source
citations below are of intellij-community at the tag `idea/263.7307.200`
(`platform/lang-impl/src/com/intellij/slicer/` unless the text names another folder).

### The call

1. `DataFlowTool.doExecute` checks the arguments before the smart mode check: the anchor
   (`SymbolAnchor.parse`), `direction`, `filter` only with `to_here`, `showDereferences` only with
   `from_here`, `maxDepth`, `maxNodes` and `scope`. Then `requireSmartMode`.
2. One smart read action (`suspendingReadAction`) finds the element as
   `SliceHandler.getExpressionAtCaret` does (`SliceHandler.java:43-58`): the offset of the position
   through `TargetElementUtil.adjustOffset`, no element at offset 0, `findElementAt`, the provider of
   the file language, `provider.getExpressionAtCaret(atCaret, dataFlowToThis)`, and only a physical
   element. When a position gives no element, the hint of the error (`PsiUtils.namedElementsOnLine`)
   keeps only the named elements where the same steps find an element at the first column of the
   name. A `symbol` goes through `SymbolAnchorResolver` (see "Symbol Anchors"), and the provider
   gets the leaf at the name of the declaration (`PsiUtils.identifierOffset`). The same read action
   makes the `SliceAnalysisParams` (`AnalysisScope` of the project, the module or the file, with
   `setIncludeTestSource`; `valueFilter` from `provider.parseFilter`) and
   `provider.createRootUsage`. Its last step reads the modification count of `DumbService`.
3. `SliceTreeWalker.walk` runs outside the read action. It makes
   `SliceRootNode(project, DuplicateMap(), rootUsage)`, as `SliceManager.createToolWindow` does
   (`SliceManager.java:100-104`). The window hides the root node (`tree.setRootVisible(false)`,
   `SlicePanel.java:238`), so the top row of the window is the single child of the root node: the
   `SliceNode` of the root usage. The tool returns that node as `root`.
4. After the walk the tool reads the count again. A changed count, or dumb mode at the end, gives
   the note that rows can be missing: a search in dumb mode gives an empty result with no signal
   (see "Dumb mode can start after a dumb mode check" in "Platform Contracts and Traps").

### The walk

- **Order.** The walk is breadth first from the top row. For each row, one short read action runs
  `node.update()` (the row text), `node.calculateDupNode()` and `SliceRows.describe`. A row that
  is no duplicate and is inside the limits gets `node.getChildren()` with no outer read action:
  `SliceUsage.processChildren` runs the search in its own non-blocking read action
  (`SliceUsage.java:109`), which starts again after a write action. The children are sorted with
  `SliceTreeBuilder.SLICE_NODE_COMPARATOR`, the comparator of the window (`SlicePanel.java:131`):
  in one file by text offset, else by file name (`Comparing.compare` of the names, so the case
  counts), and a node with no file last. The window put `ProbeTest.kt` before `Probes.kt` in
  IntelliJ IDEA 2026.3 (IU-263.7307.200), and `ProbeTest.php` before `Probes.php` in PhpStorm
  2026.3 (PS-263.7307.215).
- **Threads.** The walk runs on `Dispatchers.Default` under `ProgressManager.runProcess` with its
  own `ProgressIndicatorBase`. Without that indicator, the time limit and the cancel of the call
  cannot stop a search: `SliceNode.getChildren` makes its own `ProgressIndicatorBase` when the
  thread has none (`SliceNode.java:56-62`), and `SliceUsage.processChildren` checks only the
  indicator of the thread (`SliceUsage.java:65-66`). A watcher
  coroutine cancels the indicator at the end of the time limit and when the call is cancelled. A
  `ProcessCanceledException` that is not of the walk (a write action, or a read of the impatient
  reader: `SliceNode.doGetChildren` runs in `executeByImpatientReader`, `SliceNode.java:103`) runs
  the step again after `ProgressIndicatorUtils.yieldToPendingWriteActions`. An
  `IndexNotReadyException` waits for smart mode and runs the step again. No step runs on the EDT:
  Kotlin K2 refuses the analysis on the EDT and in a write action
  (`KaBaseAnalysisPermissionChecker`: "Called in the EDT thread.", "Called from a write action.";
  `plugins/Kotlin/lib/modules/intellij.libraries.kotlinc.analysis.api.impl.base.jar`,
  IU-263.7307.200), and the K2 slicer calls `analyze` for the children and for the row text
  (`KotlinSliceUsageSuffix`). The window also computes the children on a background thread in a
  read action (`StructureTreeModel` with `Invoker.forBackgroundThreadWithReadAction`,
  `platform/ui.tree/src/com/intellij/ui/tree/StructureTreeModel.java:70`).
- **Limits.** `DataFlowTool.DEFAULT_MAX_NODES` (200), `MAX_NODES_LIMIT` (1000) and
  `WALK_TIME_BUDGET_MS` (45 s); `maxDepth` has no default. The IDE has no limit: no class of the
  slicer has a depth limit or a node limit, and the window computes the children of a row on
  demand. A row that a limit stops gets `truncated` (`SliceTruncation`: `NODE_BUDGET`, `DEPTH`,
  `TIME`), and the note gives the count and the advice for each limit (`DataFlowTool.notes`).
- **A failing row.** An exception of the analysis of one row that is not a cancel (for example
  of a language plugin in `node.update()` or in the search for the children) does not end the
  call. The row keeps its data, or else its position and expression with an empty `text`
  (`SliceRows.position`), and gets `truncated` with `SliceTruncation.FAILED`. The walk logs the
  exception at WARN with the position of the row, and the note counts the row. A cancel
  (`CancellationException`, `ControlFlowException`) still ends the step or the call, and an
  `IndexNotReadyException` in the walk still waits for smart mode. After the time limit, the rows
  that are left get their data with no retry, so an `IndexNotReadyException` there marks the row
  `FAILED`.
- **Which copy holds the children.** `calculateDupNode` puts the usage of a node into the
  `DuplicateMap` of the tree (`DuplicateMap.putNodeCheckDupe`, a `putIfAbsent`). When a node
  computes its children and an earlier node has the same usage, it gives no children ("don't open
  a node if there is a duplicate above", `SliceNode.java:89`). The window also calls
  `calculateDupNode` before it expands a row (`SlicePanel.java:285`). So the order in which the
  tree loads its rows decides which copy of a usage holds the children. The tool walks breadth
  first, so the first copy in breadth-first order holds them: a copy at the lowest depth, where the
  top row has depth 0 (`SliceTreeWalkerTest.testBackwardInterMethodBreadthFirstDuplicate`,
  `testBreadthFirstGivesTheChildrenToTheShallowCopy`). In the window, the clicks of its user decide
  the order. Expand All loads the rows depth first from the top, so it can give the children to a
  deep copy. In IntelliJ IDEA 2026.3 (IU-263.7307.200), with `from_here` at `ReconStats.java` 69:30
  in OpenRefine 3.10.1, a real product of the live tests, Expand All gave the children of
  `Column.java:111` to its copy at depth 4, below the first child of the top row
  (`DataExtensionChange.java:226`). The tool gives them to the copy at depth 2 below
  `NewEntityLibrary.java:161`, and it marks the copy at depth 4 `duplicate: true`. When the paths
  to the shallow copies were opened first and Expand All ran after that, the window showed the tree
  of the tool, also in the order of the rows (#480). With
  `java/java-tests/testData/codeInsight/slice/backward/InterMethod.java`, the copy of `g` at depth 2
  held the children in each order of clicks that was tried, also when the path to the copy at depth
  4 was opened first. That path goes through the parent of the copy at depth 2. The tool differs
  from Expand All on purpose: see "`ide_data_flow`: the copy that holds the children" in
  [Where a tool differs from the IDE on purpose](#where-a-tool-differs-from-the-ide-on-purpose).
  The IDE tests of the `<flownN>` markers (`SliceTestUtil.checkUsages`) use no duplicate map, so
  they give the children to each copy.
- **The duplicate mark.** The node holds the state (`SliceNode.getDuplicate()`,
  `DuplicateNodeRenderer.DuplicatableNode`). The window shows no mark: the call of
  `DuplicateNodeRenderer.paintDuplicateNodesBackground` in `SlicePanel.createTree` is commented out
  (`SlicePanel.java:225-233`). In IntelliJ IDEA 2026.3 a duplicate row had the colors of the other
  rows, no icon, no tooltip and no expand arrow. The tool gives `duplicate: true`, because a row
  with no children and no mark reads as the end of a flow.

### Row data

`SliceRows.describe` runs after `node.update()`. `text` joins the cached chunks of the usage
(`usage.getPresentation().getText()`: `UsageInfo2UsageAdapter.computeText` and the overrides of the
languages, for example `JavaSliceUsage.computeText` and `KotlinSliceUsage.computeText`). Chunk 0
is the line number only when `UsageInfo2UsageAdapter.computeText` takes the chunks of
`ChunkExtractor`: a text file with a document, and a usage with a navigation offset. Then the tool
drops chunk 0. Else chunk 0 is the element text (no document) or the kind and the name of the
element (a binary file), and it stays. The tool also drops the chunk that Java, Kotlin and PHP put
after chunk 0 (`FontUtil.spaceAndThinSpace()`, a space and a thin space). So `text`
keeps the additions of the language plugin: the location (`in X.set(String)`), the Java
` (filter: …)` text, and the Kotlin `(Tracking lambda parameter)` text. `expression` is the text of
the usage range (`UsageInfo.getRangeInElement`) to the end of its first line: `ChunkExtractor`
makes that range bold, and the row shows one line. `remark` is
`getPresentation().getTooltipText()`, for example "Variable dereferenced" on a dereference row
(`JavaSliceDereferenceUsage`, `KotlinSliceDereferenceUsage`). `line` and `column` come from
`usage.getNavigationOffset()` in the host document. The window draws a row with the renderer of
its provider (`SlicePanel.MultiLanguageTreeCellRenderer`). The SQL renderer
(`SqlSliceUsageCellRenderer`) shows a database object as its kind and name in bold, so the `text`
of such a row can be different (not checked in a running IDE).

### Internal API

`SliceRootNode`, `SliceNode` and `DuplicateMap` are `@ApiStatus.Internal` in 2026.3
(`lib/intellij.platform.lang.impl.jar`, IU-263.7307.200). In 2025.1.3 they are not internal
(`lib/app-client.jar`, IC-251.26927.53), and the signatures that the tool uses are the same in the
two builds. The public alternative, `SliceUsage.processChildren` with a duplicate map of the
plugin, copies the duplicate rule of `SliceNode` and can drift from the IDE (principle 2,
"Delegate to the platform"). The plugin verifier reports the use of internal API as a warning
only: `pluginVerification.failureLevel` is `COMPATIBILITY_PROBLEMS` (#74). The provider lookup
`LanguageSlicing` is also internal in 2026.3. `SliceProviders` reads the same extension point
through a `LanguageExtension` of the plugin (public API). The language list of the tool
description comes from the beans of that extension point, on each read of the description, so a
language plugin that loads later counts.

### Languages

The providers of `com.intellij.lang.sliceProvider` in the 2026.3 IDEs (the registration in the
plugin XML of the jar):

| IDE | Language | Provider | Value filter | Dereferences |
|---|---|---|---|---|
| IntelliJ IDEA (IU-263.7307.200) | Java | `com.intellij.slicer.JavaSliceProvider` (`plugins/java/lib/modules/intellij.java.backend.jar`) | yes, not for the type `void` or the null type (`supportValueFilters`) | yes |
| IntelliJ IDEA | Kotlin (K2) | `org.jetbrains.kotlin.idea.k2.codeinsight.slicer.KotlinSliceProvider` (`plugins/Kotlin/lib/modules/intellij.kotlin.codeInsight.jar`) | no | yes |
| IntelliJ IDEA | Groovy | `org.jetbrains.plugins.groovy.slicer.GroovySliceProvider` (`plugins/Groovy/lib/Groovy.jar`) | no | no |
| PhpStorm (PS-263.7307.215) | PHP | `com.jetbrains.php.slicer.PhpSliceProvider` (`plugins/php-impl/lib/modules/intellij.php.backend.jar`) | no | yes |
| IntelliJ IDEA, PhpStorm, PyCharm, WebStorm, GoLand, RustRover | SQL | `com.intellij.sql.slicer.SqlSliceProvider` (`plugins/DatabaseTools/lib/modules/intellij.database.sql.impl.jar`) | no | no |

"Dereferences" tells whether the provider reads `SliceAnalysisParams.showInstanceDereferences`.
The IDE hides both actions when no language has a provider (`SliceBackwardAction.java:22`,
`SliceForwardAction.java:23`: `LanguageSlicing.hasAnyProviders()`). So `ToolRegistry` lists
`ide_data_flow` only when `SliceProviders.languageNames()` is not empty.
PyCharm, WebStorm, GoLand and RustRover have no provider for Python, JavaScript, TypeScript, Go or
Rust, and no other data-flow action. The test IDE (IC 2025.1.3) runs the K2 provider
(`DataFlowToolKotlinTest.testTheTestIdeRunsTheK2Provider`).

### Not in the tool

- **The grouped views.** "Group by Leaf Expression" (`GroupByLeavesAction`: Java, Kotlin, Groovy
  and SQL add it to a backward tree in `registerExtraPanelActions`) and "Group by Leaf Expression
  Nullness" (Java `CanItBeNullAction`, Kotlin `KotlinGroupByNullnessAction`). The provider methods
  `startAnalyzeLeafValues` and `startAnalyzeNullness` open a new tab of the tool window or an
  error dialog, and each language makes its own analyzer (the SQL method `createLeafAnalyzer` is
  private; IU-263.7307.200, `intellij.database.sql.impl.jar`).
- **Two scopes of the dialog.** The VCS scope (uncommitted files) and the named custom scopes of
  `BaseAnalysisActionDialog`.
- **The remembered options.** The dialog shows the options of its last use (`SliceManager` keeps
  them in the workspace). The tool reads only its parameters, with the defaults of a new IDE:
  `AnalysisUIOptions.SCOPE_TYPE = AnalysisScope.PROJECT`, `ANALYZE_TEST_SOURCES = true`, and
  `SliceManager.StoredSettingsBean.showDereferences = true`.
- **A filter that does not parse.** The dialog shows the parse error while its user types, but it
  drops such a filter at OK (`SliceBackwardHandler.java:92` catches `SliceFilterParseException`).
  The tool returns the parse error.

## Symbol Search

Symbol search across all languages drives IntelliJ's headless "Go to Symbol" popup stack via `PopupFaithfulSymbolSearch` (in `handlers/PopupFaithfulSymbolSearch.kt`):
- Wraps `GotoSymbolModel2` + `ChooseByNameModelEx` — the same APIs as IntelliJ's own Ctrl+Alt+Shift+N popup
- Inherits the IDE's parallel execution, dumb-mode safety, cancellation, the name order of the popup (`SameNameSymbolOrder` orders the symbols of one name), and qualified-query support (e.g. `BasicSolver.run`)
- `FindSymbolTool` owns the over-fetch loop and converts NavigationItems to wire-format `SymbolData` via `SymbolDataConverter`
- An exact-name search (`searchExactName`) serves the exact mode of `ide_find_symbol` and the name anchors of `SymbolAnchorResolver`. The popup ranks its items by a fuzzy match, so an item with the exact name can come after any number of other items (GoLand indexes a symbol as `package.name`, and the text `PKI` matches each symbol of the package `caddypki`). The exact-name search gives the popup stack only the index names that end with the name, and it keeps only the items with the exact name (#131)
- `SymbolDataConverter` delegates `kind` classification to `LanguageServices.getKind()` and qualified names to `QualifiedNameUtil`
- Supports language filtering (e.g., `languageFilter = setOf("Java", "Kotlin")`)

## Symbol Anchors

`ide_explain_symbol`, `ide_call_hierarchy`, `ide_find_usages` and `ide_data_flow` take a `symbol`
(a name or a qualified name) or `file` + `line` + `column`. `SymbolAnchor.parse` rejects both forms together, a
blank name and an incomplete position (`invalid_arguments`). The `className` of
`ide_type_hierarchy` resolves in the same way. `SymbolAnchorResolver.resolve` (in a read action):

1. **Qualified name.** `ClassResolver.findClassByName` asks each `QualifiedNameProvider` (the
   reverse of Copy Reference), then the PHP index for an interface or a trait. A file or a directory
   (`PsiFileSystemItem`) is no symbol and goes to step 2: the last fallback of the Java provider
   resolves a file path. A method given without a parameter list that has same-name overloads gives
   the overloads as candidates, because the provider selects one of them silently. The Java provider
   returns a field with the member name before it looks at the methods
   (`JavaQualifiedNameProvider.qualifiedNameToElement`, `plugins/java/lib/java-impl.jar`,
   IC-251.26927.53). So a name without a parameter list that a field and methods share gives the
   field and the methods next to it in the source as candidates. A name with a parameter list never
   gives the field: the resolver runs the method branch of the provider without the field. It finds
   the class of the text before the `#` (`JavaPsiFacade.findClass` in all scope) and takes the first
   method of `findMethodsByName(member, false)` whose parameter list (the canonical texts of the
   parameter types, joined by `, `) equals the text from the `(`. The result is the navigation
   element of that method, as for a hit of the provider: the record component for the accessor of a
   record, the Kotlin function for a method of a Kotlin light class. A class with no such method
   gives `NotFound` (#448). When no Java class has the name (another language, or no Java plugin),
   the hit stays. A class is left as it is: the default constructor of a Kotlin class with no
   constructor in the source leads to the class.
2. **Go to Symbol popup.** `PopupFaithfulSymbolSearch.searchExactName` in the project files, the case
   of the query first (`exactCaseFirst`), at most 200 exact matches. The platform matches the
   qualifier of the query as a pattern against the full name of an item, and the exact-name filter
   compares only the name of an item with the text after the last separator, so a match can have
   another qualified name than the query. For a query with a qualifier and more than one match the
   resolver keeps the matches whose printed qualified name equals the query (#273). When no match has
   that name, it keeps the matches whose printed name has the owner of the query: the text before
   the member name, with `#` read as `.` and with no parameter list. A Java member prints as
   `demo.Greeter#greet`, so the query `demo.Greeter.greet` equals no printed name (#447). The
   comparison leaves out the member name, because the popup has compared it already and a Kotlin
   property prints as the name of its getter (`demo.KVerifier#getKey`). When no match has that
   owner either, all matches stay.
3. **Result.** No match gives `NotFound`, one match `Resolved`, more matches `Ambiguous` with up to 10
   candidates in the order of `SameNameSymbolOrder` (`SymbolCandidatesResult`). A `qualifiedName`
   that two or more candidates have, or that is the text of the call, selects no single candidate.
   The message names the first such name and the position (`SymbolResolution.Ambiguous.message`,
   `ErrorMessages.ambiguousSymbol`).

The resolver is in `tools`, because it returns `tools.models.SymbolMatch`. A Go or a Rust name never
resolves in step 1, so the popup decides it: `RsQualifiedNameProvider.qualifiedNameToElement` returns
null (`plugins/intellij-rust/lib/modules/intellij.rustrover.core.jar`, RR-262.8665.323), and the Go
plugin registers no `qualifiedNameProvider` (GO-262.8665.336). Observed in the running IDEs (2026.2):

- IntelliJ IDEA: the popup hides overriding methods, so a plain method name with no overloads
  resolves to the declaration in the base type. The Java provider wants `#` for a member
  (`demo.Quirks#parse`); a dotted member name goes to the popup.
- GoLand: the popup matches the qualifier by camel humps, so `Shape.Describe` also matches
  `baseShape.Describe` and gives candidates.
- RustRover: the popup returns nothing for a qualified pattern (`Shape::area`, a full crate path),
  also in `ide_find_symbol`. A plain name works.

## Find Usages

`ide_find_usages` and the usages of `ide_explain_symbol` call `FindUsagesHandlerSearch.processReferences`.
Its KDoc has the detail and the bytecode citations. The summary:

- **Passes.** The direct pass searches the symbol. The base pass searches each base declaration
  (`findBaseDeclarations`: all levels, the nearest first, only for a member that itself has a base),
  and after each one the other declarations that override it (`basePassTargets`), with the mark
  `BASE`. The override pass searches each overriding declaration (`findOverridingDeclarations`) with
  the mark `OVERRIDE`; the Go path has none. The result is the union. The collectors keep the first
  hit at a position, so a usage of the direct pass keeps no mark.
- **One target.** The search first asks the provider of the language of the target for
  `findDirectReferences`. A result that is not null replaces the handler. Else the first
  `FindUsagesHandlerFactory` that can find the usages gives a handler: for the direct pass in
  `USAGES_WITH_DEFAULT_OPTIONS` (the Find Usages action with no dialog), or in `HIGHLIGHT_USAGES`,
  which asks no question, when the symbol has a base declaration. With no handler, the search is a
  plain `ReferencesSearch`. A Go handler (`GoFindUsages.isGoHandler`) runs `processElementUsages`:
  only that path of GoLand gives the usages through interface methods and in comments. Each other
  handler runs `findReferencesToHighlight`, because `processElementUsages` can assert the EDT there.
  The option clones search no text occurrences.
- **Custom usage searchers** (#489). The Find Usages action also lists the usages of each extension
  of `com.intellij.customUsageSearcher`. `FindUsagesManager.createUsageSearcher` runs each searcher
  for each primary and secondary element of the handler, after the search of the handler for that
  element, with the options of the search (`lib/intellij.platform.lang.impl.jar`, build 263.7307).
  The tool runs them at the same point of each path: after the references of each expanded target,
  after `processElementUsages` of each Go target, and after the direct references of a target. On
  the path of the direct references, the handler for the options comes in `HIGHLIGHT_USAGES`, which
  asks no question; when its factory throws, a `warnings` entry names the factory, and the searchers
  do not run for that target. The options are a clone of the options of the handler with the scope
  of the call and no text occurrences. The searchers run for the symbol and for each base
  declaration, with the mark of the pass. They do not run for the targets that the handler of the
  IDE searches inside its own search: the overriding declarations of the override pass and the other
  overriding declarations of a base declaration. The IDE removes no usage of a searcher that the
  handler also gave; the usage view merges the usages of one line by default (`GroupNode.tryMerge`).
  The collectors keep the first hit at a position. The usage view lists a `PsiElementUsage` with an
  element also when its file is outside the scope, if the scope is an `EverythingGlobalScope`, a
  `ProjectScopeImpl` or a `ProjectAndLibrariesScope` (`UsageViewManagerImpl.isInScope`, lines
  371-393 of `UsageViewManagerImpl.java`, tag `idea/263.7307.200`). The collectors do the same for a
  usage of a searcher (`UsageHit.anyFile`). `project_files` is `GlobalSearchScope.projectScope`,
  which `ProjectScopeBuilderImpl.buildProjectScope` makes a `ProjectScopeImpl`;
  `project_and_libraries` is `GlobalSearchScope.allScope`, which
  `ProjectScopeBuilderImpl.buildAllScope` makes a subclass of `ProjectAndLibrariesScope`, or an
  `EverythingGlobalScope` for the default project or a LightEdit project
  (`lib/intellij.platform.lang.impl.jar`, build 263.7307; in PyCharm, `PyProjectScopeBuilder` gives
  subclasses of the same two classes). For these two scopes a usage of a searcher in a file outside
  the scope is a row. `project_production_files` and `project_test_files` are a
  `DelegatingGlobalSearchScope` of `BuiltInSearchScopeResolver`, so the file check stays for them. A
  searcher that throws gives a `warnings` entry, and the next searcher runs, as in the IDE. A
  cancellation and a `LinkageError` leave the search. A usage with no element in a file or with no
  offset is a left-out usage (`CUSTOM_NO_POSITION`). A target with no handler (the plain
  `ReferencesSearch`) gets no custom usages: the IDE runs no search for it.
- **Marks** (`UsageMatch`). `DYNAMIC` comes first, from the rule of the IDE group "Dynamic usages".
  The platform sets the flag in `UsageInfo(PsiReference)` when `multiResolve(false)` is empty or
  `resolve()` is null (`com.intellij.usageView.UsageInfo`, `lib/intellij.platform.core.jar`, build
  262.8665), and the listeners of `com.intellij.usageViewElementsListener` can set it. In the six IDEs
  of build 262, only `JSUsageViewElementsListener` (`JavaScriptFindUsages`) and the Markdown
  `BacktickUsageViewElementsListener` (`MarkdownFindUsages`) exist. For a new IDE version, examine the
  plugin descriptors for this extension point again and mirror each new listener. Then the provider
  can change the mark (`usageMark`).
- **PHP.** For a PHP method, PhpStorm asks "find usages of base method?" and then searches the
  selected methods and the methods that override them, with no mark. The tool asks no question
  (`PhpSuperMethodsProvider.findDirectReferences`, #182). It searches the method, its base methods
  with the other methods that override them (`FindUsagesHandlerSearch.basePassTargets`), and its
  overriding methods (#183). So the result holds each usage of both answers. The tool decides the
  mark of each usage from the declarations that its reference resolves to
  (`PhpSuperMethodsProvider.usageMark`).
- **Left-out usages** (`UsageDrop`). The general rule is "No silent drop" in
  [PRINCIPLES.md](PRINCIPLES.md). The language provider gives the kind of a usage to leave out
  (`SuperMethodsProvider.droppedUsageKind`, a `UsageDrop` value). `FindUsagesHandlerSearch` does
  not give that row to the caller, and it counts each position one time. `ide_explain_symbol`
  counts the left-out usages in the same way. Three kinds exist:
  - `GO_FIELD_KEY`: a key of a Go composite literal that names a struct field with the same name
    as the type of the query (`certmagic.ACMEIssuer{CA: iss.CA}` for the type `CA`). Find Usages
    of GoLand lists the key as a usage of the type, but the key refers to the field. This is an
    approved deviation from GoLand. A key of an embedded field names the type and stays.
  - `PHP_SELF_REFERENCE`: a reference to a PHP class through `$this`, `self` or `static` inside
    that class (#179). Find Usages of PhpStorm hides these rows by default
    (`PhpThisOrSelfFilteringRule`, `plugins/php-impl/lib/php.jar`), so the drop mirrors the IDE.
  - `CUSTOM_NO_POSITION`: a usage of a custom usage searcher with no element in a file or with no
    offset in that file. The search counts each such usage, because it has no position. The
    search gives this kind, not the provider.
- **Notes and warnings.** The first page of `ide_find_usages` has `notes` from
  `BaseDeclarationsNote`, `OverridingDeclarationsNote` (both name at most 3 declarations and count
  the marked usages), `SkippedBasesNote`, `DroppedUsagesNote` ("or more" when the search stopped
  at its limit) and `NameInStringNote`. When the factory or a handler stage throws, the search
  continues with less (the anchor only, no secondary targets, or one target less), and `warnings`
  says so. A cursor page has
  no `notes` and no `warnings`. `ide_explain_symbol` has only the skipped-base and dropped notes,
  counts up to 200 usages, and lists sure code usages first in `topUsages`, then `BASE`, `OVERRIDE`,
  other marks and `COMMENT` (`ExplainSymbolTool.preferSureUsages`).
- **String literals with the name** (`NameInStringNote`, #425). For a method or a function
  (`ClassLikePsi.isMethodLike`, not a Java or a Kotlin constructor), `ide_find_usages` searches
  the string literals in the search scope of the call whose value is exactly the name. The
  candidates come from the index only: `PsiSearchHelper.processCandidateFilesForText` with
  `UsageSearchContext.IN_STRINGS`, case-sensitive, gives the files whose word index has the name
  in a string literal. `processElementsWithWord` takes its files from the same method
  (`PsiSearchHelperImpl.getFilesWithText`). The method is public API in IC-251
  (`lib/app-client.jar`) and in IU-263.7307.200 (`lib/intellij.platform.indexing.jar`). A
  candidate counts only when the language of its file type is a kind (`Language.isKindOf`) of the
  root of the base languages of the target: a dialect counts as its base language, and two
  dialects of one base count as one language. TypeScript and ECMAScript 6 are dialects of
  JavaScript: the constructor
  `JSLanguageDialect(String, DialectOptionHolder, String...)` passes `JavascriptLanguage.INSTANCE`
  as the base (`plugins/javascript-plugin/lib/intellij.javascript.parser.jar`, IU-263.7307.200).
  Kotlin and Java are two languages, and a JSON file counts for no target. For a JavaScript root,
  a file whose language is a kind of HTML is a candidate too (`isCandidateLanguage`): the
  constructor `WebFrameworkHtmlDialect(String)` passes `HTMLLanguage.INSTANCE` as the base, and
  `VueLanguage` (id `Vue`) is such a dialect (WS-263.7307.202). The script code of such a file is
  in the tree of the file, not an injection: the content of a script tag is a token of a
  `JSEmbeddedContentElementType`, an `ILazyParseableElementTypeBase`
  (`JSScriptContentProvider.getScriptElementType` for HTML, `LangMode.getScriptEmbedmentInfo` for
  Vue). The rule takes the languages by their ids (`JavaScript`, `HTML`), with no dependency on
  their plugins. In a file, a literal counts only when the language of its token
  (`PsiElement.getLanguage`, the language that `TextOccurrencesUtilBase.isStringLiteralElement`
  takes) is a kind of the root. Thus an HTML or a Vue file gives only the literals of its script
  code; an HTML attribute value is no string literal (`HTMLParserDefinition` has no string literal
  elements). The candidates go in a
  fixed order, the files of the project by the path that the note prints, then the other files by
  name. The search takes them one after the other. It reads the text of a file with no parse (the
  document when the IDE has one, else `VfsUtilCore.loadText`), and it parses the file only when
  the text has the name with a string delimiter directly on each side: a quote, an apostrophe or
  a backtick (`NameInStringNote.DELIMITERS`). It stops after `FILE_LIMIT` (100) parsed files, or
  at `COUNT_LIMIT` (20) literals; a file that fails the text check does not count. The literal
  forms of the languages of the plugin have one of these characters next to the value; their token
  types (IU-263.7307.200, PS-263.7307.215, GO-263.7307.211, PY-263.7307.329, RR-263.7307.313):
  `JSTokenTypes.STRING_LITERAL`, `SINGLE_QUOTE_STRING_LITERAL` and `BACKQUOTE` with
  `STRING_TEMPLATE_PART`; `GoTypes.STRING` and `RAW_STRING` (a backtick); `PyTokenTypes`
  `SINGLE_QUOTED_STRING`, `TRIPLE_QUOTED_STRING` and the `FSTRING_` tokens; `RsElementTypes`
  `STRING_LITERAL`, `RAW_STRING_LITERAL` (`r#"name"#`), `BYTE_STRING_LITERAL` and
  `CSTRING_LITERAL`; the `OPEN_QUOTE` and `CLOSING_QUOTE` of `KtTokens`; the Java
  `STRING_LITERAL`; the PHP `STRING_LITERAL` and `STRING_LITERAL_SINGLE_QUOTE`. **A stated
  limit:** the value of a PHP heredoc or nowdoc (`HEREDOC_CONTENTS`) and of a Java text block
  (`JavaTokenType.TEXT_BLOCK_LITERAL`) starts after a line break, so such a literal does not
  count. In a file, an occurrence of the name counts at a token that
  `TextOccurrencesUtilBase.isStringLiteralElement` accepts (the
  `ParserDefinition.getStringLiteralElements` of the language), as in the string part of Rename
  with "Search in comments and strings" (`TextOccurrencesUtilBase.processUsagesInStringsAndComments`
  in `lib/intellij.platform.analysis.impl.jar`, called by `RenameUtil.processUsages` in
  `lib/intellij.platform.refactoring.jar`; IU-263.7307.200, source at tag idea/263.7307.200). The
  literal is that token or its nearest parent with an `ElementManipulator`, and its value is
  `ElementManipulators.getValueText`. A literal on a line that the result holds as a usage does
  not count: the line where its value starts is the `path:line` of a usage of the result. The
  declaration of a literal is its parent, when that parent is a `PsiNameIdentifierOwner` with a
  name identifier (no file) whose name is not the literal. A named element with no name
  identifier, for example a Python keyword argument (`PyKeywordArgument`, PY-263.7307.329), is no
  declaration: `QualifiedNameUtil.getQualifiedName` walks up the parents of such an element and
  would print the name of an enclosing function. An owner with a name identifier goes to the
  providers of the qualified name alone, with no walk. A property of a JavaScript object literal
  (`{align: "start"}`, a child of a `JSObjectLiteralExpression`) is no declaration either: in
  WebStorm 2026.3, `ide_find_usages` on the name of such a property gave no usage, because the
  code reads the property through the object. Of the literals that the search
  found, the note lists `MAX_LISTED` (3): the values of a declaration first, then the others,
  each part in the fixed order. So the next step can name a declaration whenever the search found
  one. A literal of another file gets
  `<file name> (library)`, with no path as in `BaseDeclarationsNote`, so that no path of the machine is in the
  text. The count is exact only when the search took each candidate and found fewer than
  `COUNT_LIMIT` literals; else the note starts with `At least`. With no literal in the files that
  it parsed, there is no note. Thus two equal calls give the same note. The bound comes from a
  measurement in a platform test with 1599 JDK sources of `java.base/java` (17 KB on average) and
  1000 generated Java files of 337 lines. A parse of a file whose syntax tree is not loaded costs
  5 to 14 ms, so with no text check a name in the strings of 1000 files took 1.4 s for 100 files.
  With the text check, few files get to the parse: the longest call took 195 ms with no loaded
  syntax tree (a name in the strings of 1005 files, none of them parsed). The files of this test
  are in memory, so the time to read a file from the disk is not in these numbers. The word
  index gives a word in a
  string the context `IN_STRINGS` through the words scanner of the language (`ScanningIdIndexer`
  maps `WordOccurrence.Kind.LITERALS` to it). For PHP, `PhpWordsScanner` gives `LITERALS` for the
  tokens of `PhpTokenTypes.tsSTRINGS`, the set that `PhpParserDefinition.getStringLiteralElements`
  returns, and the manipulator of a PHP string gives the text between the quotes
  (`StringLiteralExpressionImpl.getValueRange`). PS-263.7307.215: `PhpWordsScanner` in
  `plugins/php-impl/lib/modules/intellij.php.backend.jar`, `PhpParserDefinition` and
  `StringLiteralExpressionImpl` in `plugins/php-impl/lib/intellij.php.frontback.impl.jar`,
  `PhpTokenTypes` in `plugins/php-impl/lib/php-openapi.jar`; no plugin of PhpStorm registers an
  `idIndexer` for PHP, so the index takes the words scanner (`IdTableBuilding.getFileTypeIndexer`).
  Platform tests cover Java and Kotlin (`FindUsagesNameInStringNoteTest`). `ide_explain_symbol`
  has no such note.
- **The anchor of a position.** `ide_find_usages` takes the reference target with the flags of the
  Find Usages action (`PsiUtils.resolveReferenceTarget`). It does not use `resolveTargetElement`,
  whose `GotoDeclarationHandler` step moves a `new Foo()` caret to the constructor and loses usages.
  The map of a Kotlin constructor to its class thus stays in `FindDefinitionTool.effectiveDeclarationTarget`.

Provider hooks (`SuperMethodsProvider`; a hook that throws changes nothing, a cancellation or a `LinkageError` leaves the search):

| Hook | Effect | Languages |
|---|---|---|
| `findBaseDeclarations` | the targets of the base pass | Go, Java, JavaScript/TypeScript, Kotlin, PHP, Python, Rust |
| `findDirectReferences` | the references of one target, with no handler | Java (each method and constructor), Kotlin (a declaration with a super declaration), PHP (each method) |
| `findOverridingDeclarations` | the override pass, and more targets of the base pass | PHP |
| `skippedBaseDeclarations` | the base declarations that the search leaves out, for a note | Python (the methods of `object`) |
| `usageMark` | the mark of a usage that is not dynamic | PHP (from the declarations that the reference resolves to) |
| `droppedUsageKind` | a usage to leave out (`UsageDrop`) | Go (`GO_FIELD_KEY`), PHP (`PHP_SELF_REFERENCE`) |

Related issues: #214 (a PHP field with an accessor), #216 (the reason text of the base note), #220
(PyCharm: a receiver type that does not declare the method), #221 (Go: a file that the build
constraints exclude).

## Pagination

The plugin supports cursor-based pagination for search tools that return flat result lists:
`ide_find_usages`, `ide_find_class`, `ide_find_file`, `ide_find_symbol`, `ide_find_implementations`.

**Key components:**
- `PaginationService` (`server/PaginationService.kt`): Application-level light service managing cursor cache
- Cursor tokens are opaque, immutable, base64url-encoded strings containing `{entryId}:{offset}:{pageSize}`
- Same cursor token always returns the same page (idempotent, safe for retries)
- Each response includes `nextCursor` for the next page

**Cache lifecycle** (the constants are in `PaginationService`):
- Over-collection: tools collect `DEFAULT_OVERCOLLECT` results internally, serve in configurable page sizes (default varies per tool)
- Inactivity-based TTL: `TTL_MINUTES` of idle time before cursor expires
- LRU eviction: max `MAX_CURSORS` active cursors
- Max `MAX_CACHED_RESULTS_PER_CURSOR` cached results per cursor; the `searchExtender` runs only while the cache holds fewer results
- Staleness detection via `PsiModificationTracker` — `stale: true` in response if PSI changed

The effect of these limits for a user is in [USAGE.md](USAGE.md#pagination-and-result-size),
"Pagination and Result Size".

**Tool integration pattern:**
1. Check for `cursor` parameter → serve from cache via `getPageFromCache()`
2. Fresh search → collect results, create cursor via `PaginationService.createCursor()`, serve first page
3. `searchExtender` lambda enables lazy cache extension when pages are exhausted
4. Each tool calls `AbstractMcpTool.buildPaginatedResult` with a lambda that maps the page to its own result model

**Schema:** All parameters of the paginated tools are optional in the schema (no `required` array) because the Anthropic API does not support `anyOf`/`oneOf` at the top level. Validation is done at runtime — if `cursor` is absent, the tool checks for its required search params and returns an error if missing.

**Backward compatibility:** Old `limit`/`maxResults` parameters work as aliases for `pageSize`. Legacy cursors (without embedded pageSize) are still decodable but require an explicit `pageSize` parameter.

## Argument Validation & Structured Errors

Two classes give the structured error path: `ArgumentValidator` checks the arguments against the
schema, and `McpErrors` builds the error bodies.

**`ArgumentValidator`** (`tools/schema/ArgumentValidator.kt`) — the enforcement counterpart to
`SchemaBuilder`. Pure and unit-tested. `JsonRpcHandler.processToolCall` calls
`validate(arguments, tool.inputSchema)` **after** project resolution and **before** `tool.execute`;
non-empty violations short-circuit to an `invalid_arguments` tool error (not recorded in command
history, not logged at ERROR). It is **strict** — checks required, primitive type, enum, **and
unknown keys** (so a typo in a parameter name is an error, not an ignored key). Type checking
mirrors the runtime accessors (`jsonPrimitive.int`/`.boolean`/`.content`): it rejects only the kinds
those would throw on and stays lenient on numeric-string→int (`line: "123"` passes, `line: "abc"`
does not). The undocumented pagination aliases `limit`/`maxResults` are allowlisted; `project_path`
is in-schema on every tool. **Consequence:** because validation enforces the schema, every
parameter (and enum value) a tool actually accepts MUST be declared in its `SchemaBuilder` schema —
an accepted-but-undeclared param is a bug. Conversely a param the tool ignores should not be sent; the
validator (correctly) rejects it.

**`McpErrors`** (`server/McpErrors.kt`) — builds canonical error bodies as `JsonObject`s (pure;
callers render them to a `ToolCallResult` via `StructuredToolResult.fromElement`). Canonical shape:
`{ "error": "<snake_case_code>", "message": "<human>", …context }`. Validation errors aggregate:
`{ "error": "invalid_arguments", "message": …, "violations": [ {"parameter", "problem", …} ] }` where
`problem` ∈ `{missing_required, unknown_parameter, invalid_type, invalid_enum}` (unknown carries
`allowedParameters`; type carries `expected`/`provided`; enum carries `provided`/`supportedValues`).

**Error channel & catch-all split.** Once a tool resolves, all errors are **tool results**
(`isError: true` + text mirror + native `structuredContent`), never JSON-RPC `error` objects — those
stay reserved for pre-dispatch protocol failures (parse, bad jsonrpc, missing params, unknown
tool/method, disabled tool). `AbstractMcpTool.createErrorResult(message)` wraps to
`{"error":"tool_error","message":message}` centrally, and is recursion-safe
(`createStructuredErrorResult`'s formatting-failure fallback builds plain text inline).
`processToolCall`'s catch is split: `catch (McpException)` → `McpErrors.fromException(e)` using
`e.errorType`, logged at INFO (client-caused, e.g. dumb mode); `catch (Exception)` →
`ide_service_timeout` at WARN when `McpErrors.serviceTimeoutIn(e)` finds a
`TimeoutCancellationException` in an active call (#333), `index_out_of_sync` at WARN when
`McpErrors.isIndexMismatch(e)`, `index_not_ready` at WARN when
`McpErrors.isPlatformIndexNotReady(e)` finds the `IndexNotReadyException` of the platform (#399), else
`internal_error` at ERROR.
A cancellation (a `CancellationException` or a `ControlFlowException`) has two cases in the catch
blocks of `JsonRpcHandler` (`cancellationInActiveCall`, #127). When the coroutine of the call is
cancelled, the cancellation leaves the block with no log entry and no answer. Before it leaves,
the history entry of a tool call gets the status CANCELLED, except for a disposed project (#284).
This occurs, for example, when the server stops. When the coroutine is still active, the client
still waits. Then the block gives its usual answer and history update, and it logs one line with
no throwable. Two examples extend `ProcessCanceledException`: `ServiceNotReadyException`, which
`FileBasedIndexImpl.ensureUpToDate` throws while the index is not ready (`lib/app-client.jar`),
and `AlreadyDisposedException` (`lib/util-8.jar`). `handleRequest` answers each cancellation in an
active call, so the request handlers of `KtorMcpServer` rethrow each cancellation
(`rethrowIfCancellation`). Their other source of a cancellation is the write of the answer. Then
the output channel of the call is cancelled (`CloseToken.wrapCause`, ktor-io 3.4.3), so no answer
can reach the client. The log gets no throwable, because the platform logger replaces a
`ControlFlowException` with the text "Control-flow exceptions ... should never be logged". It
also replaces a `CancellationException` while `idea.log.rethrow.ce` is `true`, the default
(`Logger.ensureNotControlFlow`, `lib/util-8.jar`). A `ProcessCanceledException` is a
`CancellationException`. The jars are those of ideaIC-2025.1.3.

**`error` code vocabulary** (the class that makes each code; the list for a user is in
"Error Handling" of [USAGE.md](USAGE.md#error-handling)): `invalid_arguments`
(`ArgumentValidator` and `AbstractMcpTool.createMissingRequiredParamError`, with `violations`;
the check of `SymbolAnchor.parse` in `ide_find_usages`, `ide_call_hierarchy` and
`ide_explain_symbol`, with no `violations`) · `tool_error` (generic `createErrorResult`) ·
`internal_error` (the generic catch of `processToolCall`) · `index_not_ready`
(`IndexNotReadyException` from `AbstractMcpTool.requireSmartMode`, the only `McpException` that a
tool throws; the generic catch gives the same body for the platform `IndexNotReadyException`, #399) · `invalid_scope` (`McpErrors.invalidScope`, an unsupported `scope` value) ·
`scope_matches_no_files` (`McpErrors.scopeMatchesNoFiles`, see "Where a tool differs from the IDE
on purpose") · `index_out_of_sync` (`McpErrors.indexOutOfSync`, for the platform failure "PSI and
index do not match"; the platform calls `rebuildStub()` on the file before it throws (`FileTrees`,
idea/262.8665.337), so a later call can succeed) · `ide_service_timeout`
(`McpErrors.serviceTimeout`, for a `withTimeout` of a service of the IDE that ends inside the call:
`CommandQueue.awaitAnswerCancellable` of the JavaScript plugin waits 20 s for the TypeScript
service, `intellij.javascript.backend.jar` of WS-263.7307.202; the plugin has no time limit of its
own for a call) · and `ProjectResolver`'s `no_project_open` /
`project_not_found` / `multiple_projects_open`.

## Platform Contracts and Traps

Each entry gives the contract, the consequence for the code, and the class that follows it.

- **A read action starts again only when the cancellation leaves the block.** The coroutine
  `readAction { }` (`AbstractMcpTool.suspendingReadAction`) runs the block again for a pending write
  action only when `ReadAction.CannotReadException` (a `ProcessCanceledException`) leaves the block
  (`InternalReadAction.tryReadCancellable`, `app-client.jar`, ideaIC-2025.1.3). A broad `runCatching`
  or `catch (Exception)` stops the restart and turns a race into an empty or a failed result, and
  `Method.invoke` wraps the exception in `InvocationTargetException`. Rule: never swallow a
  cancellation. `rethrowIfCancellation` (in `HierarchyTreeWalker.kt`) unwraps and rethrows a
  `CancellationException` or a `ControlFlowException` for `HierarchyTreeWalker`,
  `ImplementationLocations.Collector` and the reflective searches and getters of the
  `SuperMethodsProvider` implementations (#210), and for the reflective getters of
  `UniversalModifiers`. The block can run more than one time, so the
  state that it fills starts empty in each run (`FindUsagesTool` clears its warnings and notes).
  Broad catches remain in `BrowserBackedResolver.resolve`, `RustTypeHierarchyImpl`, `ClassResolver`
  and `QualifiedNameUtil`.
- **Dumb mode can start after a dumb mode check.** A check of `DumbService.isDumb` holds only for
  that moment. A search in a later plain read action can run in dumb mode: the platform
  `IndexNotReadyException` then gives an empty result (platform code catches it, for example
  `ExecutorsQuery`, and `HierarchyTreeWalker.walkRecursive` takes an empty child list), a
  find-usages warning, or `index_not_ready` when it leaves the tool (#195, #267, #399). The start of dumb mode is a write action
  (`DumbServiceImpl.incrementDumbCounter`, `app-client.jar`, ideaIC-2025.1.3). A write action
  cancels a coroutine read action and runs its whole block again
  (`InternalReadAction.tryReadCancellable` turns `ReadAction.CannotReadException` into
  `ReadResult.WritePending`, and `readLoop` runs the block again; `app-client.jar` of
  ideaIC-2025.1.3, `intellij.platform.ide.impl.jar` of IU-263.7307.200), and `smartReadAction`
  tests smart mode inside the read lock before each run of its block. So after `requireSmartMode`,
  `suspendingReadAction` of the same call is a smart read action: its block starts, and starts
  again, only in smart mode. Smart mode also excludes a scan of the files with no dumb mode: the
  constraint tests `SmartModeScheduler.getCurrentMode`, which includes the scanner (both builds).
  The start of a scan sets the running state of the scanner in a write action too
  (`UnindexedFilesScannerExecutorImpl$1$1.invokeSuspend` calls `edtWriteAction` in ideaIC-2025.1.3,
  `app-client.jar`, and `backgroundWriteAction` in IU-263.7307.200,
  `intellij.platform.lang.impl.jar`), so a scan that starts during a run also makes the block run
  again. The call must wait during a scan: a platform search with the `inSmartMode` constraint
  throws "Constraint inSmartMode cannot be satisfied" inside a read action
  (`NonBlockingReadActionImpl$Submission.attemptComputation`, both builds), and `ExecutorsQuery`
  logs the error and goes on: `JavaFunctionalExpressionSearcher` then gives no lambdas and method
  references. A call with a cursor has no `requireSmartMode`: the first smart read action of its
  search extender (`getPageFromCache`) makes the same check, so in dumb mode it gets
  `index_not_ready` at once. A watchdog coroutine in `IndexAccess.smartRead` adds up, for each
  smart read action of the call, the time before each run of its block: the wait for smart mode,
  and also a wait for the read lock behind a write action. Other steps of the call do not count,
  for example the wait for the lock of a cursor in `PaginationService` or a step on the UI
  thread. At `INDEX_WAIT_LIMIT_MS` (10 s) the watchdog cancels the read action; the call then gets
  `index_not_ready`. A test of the scan of the files is no public API: `DumbService.canRunSmart`
  is `@ApiStatus.Internal` in IU-263.7307.200, and ideaIC-2025.1.3 has no such method. The
  analysis of `ide_diagnostics` does not use `suspendingReadAction` (`DiagnosticsAnalysisService`
  uses `ReadAction.compute`, the daemon and `CodeSmellDetector`), so it does not wait.
- **A refactoring does nothing in dumb mode.** `BaseRefactoringProcessor.doRun` runs its search in
  `ProgressManager.runProcessWithProgressSynchronously`; the search catches the platform
  `IndexNotReadyException` and only sets a flag. After the search, when the flag is set or the IDE
  is in dumb mode, `doRun` shows the dumb mode notification of the IDE and returns, with no change
  and no exception (`DumbService.isDumb`, `app-client.jar` of ideaIC-2025.1.3;
  `DumbService.isUsableInCurrentContext`, false in dumb mode for a class that is not `DumbAware`,
  `intellij.platform.refactoring.jar` and `intellij.platform.core.jar` of IU-263.7307.200). A scan
  of the files with no dumb mode does not stop it. `RenameProcessor.doRun` calls `prepareRenaming`
  and then this `doRun`, and `MoveFilesOrDirectoriesProcessor` has no `doRun` (both builds). So the
  dumb mode check at the start of `ide_refactor_rename` and `ide_move_file` is not enough (#295).
  Their step on the UI thread goes through `AbstractMcpTool.smartEdtAction`, which starts the step
  only when `DumbService.isDumb` is false on the UI thread. The dumb state changes in a write
  action: on the UI thread in ideaIC-2025.1.3 (`DumbServiceImpl.incrementDumbCounter`), and in
  `ThreadingSupport.runWriteActionWithCheckInWriteIntent` in IU-263.7307.200
  (`DumbServiceImpl$incrementDumbCounterSuspending$3`, `intellij.platform.ide.impl.jar`). The step
  runs on `Dispatchers.EDT`, and its dispatcher gives the step the write-intent lock, so the check
  holds until the step starts. In ideaIC-2025.1.3, `EdtCoroutineDispatcher$Locking` runs the step in
  `WriteIntentReadAction.run` when the system property `ide.coroutine.write.intent.lock` is true,
  the default (`app-client.jar`, `util-8.jar`). In IU-263.7307.200,
  `EdtCoroutineDispatcher$LockWrapping` calls `ApplicationEx.dispatchCoroutineOnEDT` with the lock
  flag true (`ApplicationImpl`, `intellij.platform.ide.impl.jar`), and `NonBlockingFlushQueue` runs
  the step in `ThreadingSupport.tryRunWriteIntentReadAction` (`intellij.platform.core.impl.jar`). In
  dumb mode the function waits for the end, and the wait counts in the wait of the call
  (`IndexAccess.waitedNanos`, 10 s in total). `DumbService.smartInvokeLater` was not used: it also
  waits for a scan of the files (`SmartModeScheduler.getCurrentMode` reads the scanner, both
  builds), and it has no limit. The step can meet dumb mode after its start: `doRun` first runs the
  queued dumb mode tasks (`DumbService.completeJustSubmittedTasks`, both builds), and then the
  search. So after the run each tool checks the result. The rename target (and its source element,
  for a light element), read again through a smart pointer, no longer has its old name:
  `RenameProcessor.doRun` returns with no change when its element is not valid (both builds). The
  file left its folder, or the target folder has a new file of its name: not a folder, and not the
  item that was there before the run. A failed check gives `index_not_ready` when the modification
  count of `DumbService` changed during the step or the IDE is in dumb mode at its end, and
  `tool_error` otherwise. The count goes up at each change of the dumb counter, in the write action
  (`DumbServiceImpl$DumbState.nextCounterState`, ideaIC-2025.1.3;
  `DumbServiceImpl$DumbStateImpl.nextCounterState`, IU-263.7307.200), so it also shows a dumb mode
  that starts and ends inside the step. The count also holds the count of the file scanner
  (`UnindexedFilesScannerExecutor`), so a scan during the step also gives `index_not_ready`: the
  safe side. The event `DumbService.DUMB_MODE` is no proof: IU-263.7307.200 sends `enteredDumbMode`
  through `Application.invokeLater` after the write action
  (`DumbServiceImpl.incrementDumbCounterBlocking`,
  `DumbServiceImpl$incrementDumbCounterSuspending$3`), so it comes after the end of the step.
- **No exception may leave a search callback inside a stub index processor.** GoLand runs the
  callback of `DefinitionsScopedSearch` inside `StubIndexEx.processElements`, which takes an
  `IndexOutOfBoundsException` for index damage (`FileBasedIndexEx.extractCauseToRebuildIndex`) and
  rebuilds the stub index; all open projects are in dumb mode during the rebuild. A light element has
  the text offset -1 (`LightElement.getTextOffset()`, `intellij.platform.core.impl.jar`), and
  `Document.getLineNumber(-1)` throws that exception. A Go method that a type gets through an embedded
  pointer is such an element (`GoLightMethodDeclaration`, `intellij.go.impl.jar`).
  `PsiUtils.positionElement` then takes the position of the navigation element.
  `ImplementationLocations.Collector.addInCallback` keeps each failure except a cancellation and stops
  the search; `throwFailure` throws it after the search.
- **The name enumeration of the file name index ignores the scope.** With the registry key
  `indexing.filename.over.vfs` on (the default), `processNames` of the file contributor goes to
  `FSRecords.processAllNames` (`FileBasedIndexScanUtil.processAllKeys`, pycharm/2026.1.3 and
  pycharm/2026.2.0.1). The scope and the `IdFilter` have no effect, and the names come from the VFS
  name table of the machine, in the order of their first registration. A cap on the names thus keeps
  the names that the VFS saw first and loses files that were indexed later, depending on the index
  state. `FindFileTool.processContributor` never cuts the name enumeration: it ranks the names by
  `matchingDegree`, and the item phase, which filters by the scope, stops at the limit.
- **Find-usages factories can ask a question.** For a member with a base member, the factory or the
  handler of several languages opens a dialog or asserts the EDT (the PHP factory asks about the base
  method; `JavaFindUsagesHandler.getPrimaryElements` calls `SuperMethodWarningUtil`). Thus the direct
  pass of a member with base declarations takes `HIGHLIGHT_USAGES`, and the providers of Java, Kotlin
  and PHP give the references through `findDirectReferences`. The detail is in the KDoc of
  `FindUsagesHandlerSearch.processReferences` and of `findDirectReferences` in
  `JavaSuperMethodsProvider`, `KotlinSuperMethodsProvider` and `PhpSuperMethodsProvider`.
- **Never change the options object of a handler.** `GoFindUsagesHandler` returns one options object
  for each project, which its Find Usages dialog also reads. The search sets the scope and the text
  occurrences only on a `clone()` (`FindUsagesHandlerSearch.searchGo`,
  `KotlinSuperMethodsProvider.findDirectReferences`).
- **Kotlin K2 has no classic quick documentation.** Under K2, `DocumentationProvider.generateDoc` and
  `getQuickNavigateInfo` return null. `ExplainSymbolTool` then asks `PsiDocumentationTargetProvider.EP_NAME`
  for a documentation target: `computeDocumentationHint()` gives the signature, and
  `computeDocumentation()` cast to `DocumentationData` gives the HTML. It skips an asynchronous
  result, and the facet stays null.
- **Kinds from class names need an order.** The third tier of `LanguageServices.getKind`
  (`fallbackKindFromClassName`) tests substrings of the PSI class name in a fixed order. "constructor"
  contains "struct", so the constructor test comes before the struct tests (else
  `KtPrimaryConstructor` is `STRUCT`). A new substring rule goes above each rule whose text it
  contains. The second tier can throw for an element that the provider does not know
  (`XmlFindUsagesProvider.getType` throws `IllegalArgumentException` for an HTML file), so
  `kindFromIdeTypeOrClassName` catches it and goes to the third tier.
- **The JSON of a result encodes defaults.** The serializers of the tool results
  (`AbstractMcpTool.json`, `StructuredToolResult`) have `encodeDefaults = true`, so a new nullable
  field shows as `"field": null` in each response. A field that is absent in the normal case takes
  `@EncodeDefault(EncodeDefault.Mode.NEVER)` (`UsageLocation.match`, `FindUsagesResult.notes`,
  `ExplainSymbolResult.notes`), and its class takes `@OptIn(ExperimentalSerializationApi::class)`.
  Then the JSON omits the field while it is `null`. `FindUsagesResult.warnings` has no such
  annotation, so each `ide_find_usages` response has `"warnings": null`.
