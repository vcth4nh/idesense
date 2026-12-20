<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# IdeSense Changelog

The changelog of the older project, from before the rebrand to IdeSense, is in
[docs/CHANGELOG-before-rebrand.md](docs/CHANGELOG-before-rebrand.md).

## [Unreleased]

### Added
- `ide_find_usages` gives a note for a method or a function whose name is the whole text of a string
  literal in the search scope, for example `CAN_ACCESS = 'canAccess'` next to the Laravel policy
  method `canAccess`. Only a literal of the language of the symbol counts; for a JavaScript or
  TypeScript symbol, the script code of an HTML or Vue file counts too. Code can call such a method
  through the string, by reflection or through a framework, and the reference search does not find
  these calls. The note gives the count of the literals, the place of 3 of them (the values of a
  declaration first) and the declaration whose value each one is, and it says that `ide_find_usages`
  on that declaration shows where the string goes. The search parses only the files whose text has
  the name with a quote, an apostrophe or a backtick on each side, in the order of their paths, and
  stops after 100 parsed files or at 20 literals, so two equal calls give the same note. The rows of
  the result do not change. The IDE shows no such note: this is a deviation on purpose (#425).
- The `tools/list` response gives each read-only tool the MCP annotation `readOnlyHint: true`. A
  client such as Claude Code can then run several calls of these tools at the same time, and it
  can repeat a call that had no answer when the connection closed. All tools are read-only except
  `ide_refactor_rename`, `ide_move_file`, `ide_sync_files`, `ide_install_plugin` and
  `ide_restart`; these tools have no annotation (#449).

### Changed
- **The result of `ide_find_definition` is a list.** Each call gives `{ definitions: [...] }`, with
  one entry for each declaration that Go to Declaration of the IDE offers at the position, in the
  order of the IDE. Each entry has the fields of the old result: `file`, `line`, `column`, `name`,
  `kind`, `preview`, `qualifiedName` and `enclosingScope`. A position with one declaration gives a
  list with one entry. Before, the result was one object
  `{ file, line, column, name, kind, preview, qualifiedName, enclosingScope }`: where the IDE
  offers several declarations, the tool gave only one of them, or the error
  `Could not resolve symbol definition`, for example at a call of a PHP function with a
  declaration in a stub and one in a polyfill. A position with no declaration gives the same
  error as before. **Breaking** for clients that read the fields at the top level of the result
  (#478, #178).
- The walk of `ide_data_flow` stops after 45 seconds, not after 60 seconds, and returns the rows
  that it has. Claude Code ends a request to an HTTP MCP server after 60 seconds by default, so a
  walk that stopped at 60 seconds returned its rows after the client had left (#450).

### Removed
- The extension point `mcpTool` is removed. It had no effect, because no code read it (#456).

### Fixed
- `docs/USAGE.md` and the companion skill (`tools-reference.md`) say that the Dataflow window of
  the IDE can show the children of a repeated row of `ide_data_flow` below another copy than the
  tool. The window gives them to the copy that it loads first, and Expand All loads the rows depth
  first. The tool still gives them to the first copy in breadth-first order, and this is a
  deviation on purpose. Before, `docs/USAGE.md` said that the window shows the copy with
  `duplicate: true` with no children (#480).
- `ide_call_hierarchy` at a position that no method encloses, and `ide_type_hierarchy` at a
  position outside each class, no longer give the text of a `ClassCastException`. At the name of a
  field, `ide_call_hierarchy` gives the tree of the field. At the name of a class, it gives the
  same result as the `symbol` of the class: for a Java class that declares no constructor, the tree
  of the default constructor (IntelliJ IDEA 2026.1 and later). Where the IDE builds no hierarchy,
  the error names the class and asks for a constructor or a method, for a position and for a
  `symbol`; it also lists the constructors of the class with their positions. Examples are a Java
  class that declares a constructor and a Kotlin interface. Before, the `symbol` of such a class
  gave the class with no calls. `ide_type_hierarchy` at a `package` or `import` line gives the
  error "No class found" (#443).
- `ide_type_hierarchy` gives each occurrence of a supertype its own supertypes, as the Supertypes
  Hierarchy of the IDE does. Before, a supertype that two branches share had its supertypes in the
  first branch only, with no mark. A type that is already on its own path from the root gets no
  supertypes. The `supertypes` tree holds at most 200 nodes below the root, as the tree of
  `ide_call_hierarchy` does, and the result has the field `truncated`, which is `true` when this
  limit cuts the tree. The `subtypes` list does not change (#451).
- `ide_type_hierarchy` gives each subtype one time in the `subtypes` list. Before, a subtype that
  two branches share was in the list one time for each branch, but its own subtypes were in the
  list one time only. The list has no link from an entry to its parent, so a second entry of the
  same type gave no information. The Subtypes Hierarchy of the IDE is a tree, and it shows such a
  subtype below each branch (#467).
- The `subtypes` list of `ide_type_hierarchy` holds each subtype that is inside `maxDepth`. Before,
  a subtype inside `maxDepth` could be absent from the list when the walk first met one of its
  supertypes through a longer path, and two equal calls could give different lists. The order in
  which the IDE gives the direct subtypes of a type changes between runs, and this order decided
  which path the walk took first (#469).
- `ide_call_hierarchy` expands a shared caller or callee in each branch where it
  appears. Previously, one branch could stop early because another branch had already
  visited the same call. A recursion stops at the first repeat: a node whose method is
  already on its own path from the root has no children (#424).
- The index timeout and `ide_index_status` help now explain that a file scan can delay a
  search even when `isDumbMode` is false (#445).
- The symbol examples use `#` for Java methods (#446). If a Java method signature does
  not resolve, the error gives the method name to retry without parameters. The caller
  can then copy an overload's exact `qualifiedName` or use its position (#406). The message
  of a `candidates` result now asks for the `qualifiedName` of one candidate or its position (#446).
- `ide_find_super_methods` gives each super method in a chain of Java local classes. Before, it
  gave only the first one, because the methods of two local classes had the same key in the walk.
  The base methods that `ide_find_usages` searches for such a method are now complete too (#442).
- In project files, the `qualifiedName` of a PHP field, for example `\Demo\Ticket::$code`, works as
  `symbol` and selects the field, also when the class has a method with the same name. Before, the
  tools found no symbol for it. A dotted PHP member name such as `\Demo\Ticket.code` now keeps only
  the members of `\Demo\Ticket`. Before, it also listed the members with that name of other
  classes, for example `\Demo\TicketCode::$code` (#483, #479).
- A Java or Kotlin name with a parameter list selects a method, also when the class has a field
  or a property with the same name. Before, `demo.Verifier#key(java.lang.String)` selected the field
  `key`. A name without a parameter list that a field and a method share now gives both as
  `candidates`. When the `qualifiedName` of a candidate gives the same list again, the message names
  it and asks for the position. A dotted member name such as `demo.Greeter.greet` now keeps only the
  members of `demo.Greeter`. Before, it also listed the members of other classes, for example
  `demo.LoudGreeter#greet` (#448, #447).
- The error of `ide_data_flow` at a position with no value to analyze names only the named
  elements of the line where the tool finds a value. Before, it also named the position that
  failed, for example the name of a PHP method, and other names where the tool finds no value. A
  line with no such element gives "Line N has no named element with a value to analyze". The error
  no longer asks for the position of a method, because the analysis of Groovy and PHP takes no
  method (#481).
- The texts of `ide_data_flow` say that Java and Kotlin take a method, and that Groovy and PHP
  take no method. Before, they said that each language takes a method. `docs/USAGE.md` says that
  with `includeTests: false` and the scope `project`, the searches of the analysis take only the
  files below a source root that is not a test source root. So in a project with no source root,
  the result loses each row that comes from such a search. Before, the document said that the
  parameter has an effect only when the project has test source roots (#482).
- `ide_find_usages` and the usages of `ide_explain_symbol` also hold the usages that a plugin of
  the IDE adds to Find Usages through a custom usage searcher, as the Find Usages window lists
  them. An example is the Laravel plugin of PhpStorm: for a method of a policy class, it adds the
  string literals that name the method in gate calls such as `Gate::allows('canAccess', $album)`.
  Before, the result had only the usages of the find-usages code of the language, with no sign
  that rows were absent. A usage searcher that throws is named in `warnings`, and the usages of
  the other searchers stay. A usage that a plugin gives with no position in a file is counted in
  `notes` (#489).

## [2.3.0] - 2026-12-09

### Added
- `ide_data_flow`: the data flow of a value, as the IDE actions "Analyze Data Flow to Here" and
  "Analyze Data Flow from Here" show it. `direction: "to_here"` gives where the value can come
  from, and `direction: "from_here"` gives where it goes. The anchor is a `symbol` or a
  `file`/`line`/`column` position. The options of the IDE dialog are parameters: `scope`,
  `includeTests`, `showDereferences` and `filter`. The result is the tree of the IDE with all rows
  open. `maxNodes`, `maxDepth` and a time limit stop a large tree; a stopped row, and a row whose
  analysis fails, has `truncated: true`, and a repeated row has `duplicate: true`. The tool gives
  results in the languages that have the analysis in the IDE: Java, Kotlin and Groovy in IntelliJ
  IDEA, PHP in PhpStorm, and SQL. The tool is on by default, and the plugin lists it when a
  language has the analysis in the IDE.

### Removed
- This release removes the tool `ide_search_text`. A calling agent can use its own text search
  instead, for example grep.

### Fixed
- The `notes` entry of `ide_find_usages` for a symbol that overrides or implements a base
  declaration now also says that a usage with `match: BASE` can refer to another declaration that
  overrides or implements the base declaration. Before, the note gave only the reason "a call
  through it can run" the symbol, and this reason is false for such a usage (#216).
- `ide_file_structure` returns at most 1000 nodes. It reads the structure tree level by level,
  so the upper levels are complete and the limit cuts the deepest levels first. The new field
  `truncated` is `true` when the limit cut the tree, and each node whose children the limit cut
  ends its line with `[children cut]`. A JSON file of 293 KB gave 2604 nodes and a response of
  326 KB. The limit also stops the walk of a tree with no end (#150, #177).
- `ide_find_implementations` and the `implementations` list of `ide_explain_symbol` keep the
  rows of the other searchers when one searcher of the implementation search throws an
  exception, and `warnings` names the searcher and the exception. Before, the IDE logged the
  exception, and the tool returned a short list with no sign. Not each failure gets an entry (see
  "Degraded searches" in `docs/USAGE.md`). When a searcher finds the index not ready,
  `ide_find_implementations` gives the error `index_not_ready` (#387).
- A platform `IndexNotReadyException` that code of the IDE throws inside a tool call gives the
  error `index_not_ready` with the wait instruction, and a warning in the log. Before, the call
  gave `internal_error` and an error record in the log (#399).
- A class with no qualified name of its own, for example an anonymous class, a Kotlin object
  expression or a class in a function, has `qualifiedName` `null`. Before, its `qualifiedName` was
  the name of a parent element: the variable that holds the instance, the method that holds the
  class, or a method of another class that a call around the class refers to. Each tool that gives
  a `qualifiedName` for a class changes: `ide_type_hierarchy`, `ide_call_hierarchy`,
  `ide_find_definition`, `ide_explain_symbol`, `ide_find_class`, `ide_find_symbol`,
  `ide_find_implementations` and `ide_find_super_methods`. `ide_type_hierarchy`,
  `ide_call_hierarchy`, `ide_find_definition` and the `symbol` of `ide_explain_symbol` give an
  `enclosingScope` for such a class. The body of a Java enum constant is such a class too, so the
  name of the constant moves to `enclosingScope`. Copy Reference of the IDE also gives no qualified
  name for such a class (#304, #176).
- `ide_type_hierarchy` gives the `name` `anonymous` to a class that has no name and no text in
  the type hierarchy of the IDE, for example a TypeScript class expression. Go to Implementation
  shows such a class as `anonymous`. Before, the `name` was the first 60 characters of the source
  text of the class, with its line breaks (#304).
- On a later page of a tool with a cursor, a failure of the search that was not a lost target gave
  "Search context invalidated due to file changes". Now the text names the failure, and the log
  gets a warning with the stack trace. The old text stays for a lost target (#417).
- The `line` and `column` of a usage of `ide_find_usages` and of the `topUsages` of
  `ide_explain_symbol` are now the start of the name, where Find Usages of the IDE goes. Before,
  they were the start of the reference element: the receiver of a PHP, Python, TypeScript or
  JavaScript method call (`$s` in `$s->area()`), or the `<` of a JSX tag. Other usages with a
  qualifier change in the same way, for example `Channel.ALPHA` in Python, `CoerceMode::Int` in
  Rust, the Java method reference `Counter::next` and a qualified link in a Kotlin KDoc
  comment (#307).
- `ide_file_structure` with no `show` now lists the items that a Rust macro call makes, as the
  Structure tool window of RustRover does by default ("Show Items from Macro Expansions" is on).
  Before, the default outline hid these items, and a file with only such items, for example a
  test file with 82 `rgtest!` calls, gave "File is empty or has no parseable structure." A `show`
  list without `macro_expanded` still hides them (#190).
- `ide_find_symbol` and `ide_find_class` now find an item that a Rust macro call makes, for example
  a test function of an `rgtest!` call or the struct of a `define_index_type!` call. Before, the two
  tools returned no such item. A symbol name in `ide_explain_symbol`, `ide_find_usages`,
  `ide_call_hierarchy`, `ide_type_hierarchy` and `ide_data_flow` goes through the same search, so it
  now also finds such an item. Before, `ide_explain_symbol` gave "Symbol not found in project files"
  for it. The `file`, `line` and `column` of such an item are the name in the macro call, or the
  path of the macro when the macro writes the name itself, as in Go to Symbol, Go to Class and Go to
  Declaration of RustRover. `ide_find_definition` and `ide_explain_symbol` now give the `name`, the
  `kind` and the `qualifiedName` of the item. Before, the `kind` was `SYMBOL`, and for the enum
  `Rule` that the attribute `#[ruff_macros::map_codes]` makes, the `name` and the `qualifiedName`
  were `ruff_macros::map_codes`. The same rule applies in WebStorm: `ide_find_symbol` now also gives
  a symbol that a JSDoc comment declares, for example `@function cast`, at the start of the comment,
  as Go to Symbol lists it and goes to it (#188).
- A declaration that no `QualifiedNameProvider` of the IDE names has `qualifiedName` `null`, for
  example a local variable, a parameter, a type parameter, a nested or local function, a method of a
  class in a Python function, or a property of a JavaScript object literal in the argument of a
  call. Copy Reference of the IDE also gives no qualified name for it. Before, its `qualifiedName`
  was the name of a parent element: the function or the class around it, or the variable that holds
  the result of a call around it. A Python class attribute gets its own qualified name, for example
  `enums.Channel.ALPHA`. Before, it got the name of its class. Each tool that gives a
  `qualifiedName` changes, and so does the name of a base declaration in a note of
  `ide_find_usages`. `ide_find_definition`, `ide_call_hierarchy` and the `symbol` of
  `ide_explain_symbol` give an `enclosingScope` for a declaration with no qualified name
  (#176, #226).
- `ide_find_super_methods` gives each super method in a chain of Kotlin local classes. Before, it
  gave only the first one, because the methods of two local classes had the same key in the walk
  (#176).

## [2.2.1] - 2026-12-02

### Fixed
- The `symbol` anchor of `ide_explain_symbol`, `ide_find_usages` and `ide_call_hierarchy` and the
  `className` of `ide_type_hierarchy` resolve the qualified name that the tools print for an item
  when another item has the same short name. For a language whose qualified names the IDE cannot
  look up (Rust), the Go to Symbol search matches the qualifier of the query as a pattern, so the
  printed name of a trait `Plugin` also accepted an enum variant `Plugin` of another module, and
  the answer was "Ambiguous symbol". When a query with a qualifier has more than one match, the
  resolver now keeps the matches whose printed qualified name is equal to the query. When no match
  has that name (the path of a re-export), all matches stay as candidates (#273).
- `ide_type_hierarchy` returns the supertraits of a Rust trait: `supertypes` of
  `trait Sub: SuperA + SuperB` holds `SuperA` and `SuperB`. The list was always empty, because the
  tool called a member that the Rust plugin does not have. The supertraits come from the bounds of
  the trait declaration. A supertrait from a `where Self: Trait` clause is not in the list (#279).
- `ide_find_implementations` and the `implementations` list of `ide_explain_symbol` keep an
  implementation whose element has no name: a Java anonymous class, a Kotlin object expression or a
  TypeScript class expression. They dropped it with no sign, while Go to Implementation of the IDE
  lists it. Its `name` is the text that the Go to Implementation list shows for it (for example
  `Anonymous in make() in JHolder`, the file name for a Kotlin object expression, `anonymous` for a
  TypeScript class expression), and its `qualifiedName` is `null` (#277).
- `ide_find_implementations` gives the row of a Java lambda (kind `LAMBDA`) or method reference
  (kind `METHOD_REFERENCE`) the text of the Go to Implementation list of the IDE as its `name`, for
  example `x -> {...} in plain() in Lambdas`. The name was the first 40 characters of the source
  text, the enclosing method and the qualified name of the class. The kind, the position and the
  `qualifiedName` of the row do not change (#386).
- `ide_explain_symbol` lists the lambdas and method references of a Java functional interface in
  `implementations`, as `ide_find_implementations` does, inside its limit of 10 implementations.
  The list was empty, and `implementationsTruncated` was `false` (#393).
- `ide_find_implementations` no longer gives the lambda and method reference rows of a Java
  functional interface for a `default` or a `static` method of the interface. Only the single
  abstract method has them, as in Go to Implementation. `ide_explain_symbol` follows the same
  rule (#393).

## [2.2.0] - 2026-11-27

### Added
- `ide_call_hierarchy` and `ide_find_usages` accept a `symbol` (name or qualified name) instead of
  `file`/`line`/`column`, resolved like the `ide_explain_symbol` anchor: exact qualified name first,
  then the Go to Symbol popup with the exact-name filter. An ambiguous name returns a `candidates`
  list instead of a guess. A class name given to `ide_call_hierarchy` anchors on its constructor
  where the IDE's provider supports that (Java, Kotlin, Python, Rust); elsewhere the error names the
  class. Calling either tool without `symbol` and without a full position now returns a structured
  `invalid_arguments` error (was a `tool_error` text) (#40).

### Changed
- The name anchors of `ide_explain_symbol`, `ide_type_hierarchy` (`className`), `ide_call_hierarchy`
  and `ide_find_usages` (`symbol`) no longer resolve a qualified method name given without its
  parameter list (`demo.Quirks#parse`) to the provider's first overload: the overloads come back as
  `candidates`, and `demo.Quirks#parse(java.lang.String)` selects one exactly. A file path is no
  longer accepted as a symbol (IntelliJ IDEA's qualified-name provider resolved paths as a last
  fallback); it returns "Symbol not found" (#40).
- The name anchors (`symbol`, `className`) prefer a declaration with the case of the name:
  `Handler` no longer matches a field `handler`. A name with no declaration in that case is still
  found without case. The exact mode of `ide_find_symbol` still ignores case (#131).
- `ide_find_usages` and `ide_explain_symbol` give the `usageType` `COMMENT` to a usage inside a
  comment or a doc comment, in every language. This is the rule of the "Usage in comments" group
  of the IDE's Find Usages window. Such a usage had another type before, in most cases
  `REFERENCE`: for example `Shape` in the PHP doc comment `/** @var Shape[] */`. A caller that
  filters on `REFERENCE` no longer gets these usages (#132).
- The message of `index_not_ready` for a call that starts in dumb mode tells the caller what to do:
  "IDE is in dumb mode, indexes not available. Wait for the end of the indexing (ide_index_status
  shows isDumbMode: false), then call again." It had only the first sentence. The message of a
  call that comes to its wait limit for the index does not change.
- `ide_find_usages` and `ide_explain_symbol` include the usages of the base declarations of a Go,
  Java, JavaScript, Kotlin, PHP, Python, Rust or TypeScript member. The result is the union of the
  usages of the member and the usages of each declaration that it overrides or implements. A usage
  of a base declaration has `match: BASE`: the call can run this member or another implementation.
  A usage whose reference matches only by the name has `match: DYNAMIC`. A usage with no `match`
  refers to the member itself. The `notes` entry of `ide_find_usages` names the base declarations
  and gives the count of the `BASE` usages. The `topUsages` of `ide_explain_symbol` lists the code
  usages with no `match` first (#171, #172, #175, #182, #196, #208).
- `ide_find_usages` and `ide_explain_symbol` leave out a key of a Go composite literal that names a
  struct field with the same name as the type of the query (`certmagic.ACMEIssuer{CA: iss.CA}` for
  the type `CA`). Find Usages of GoLand lists such a key as a usage of the type, but the key refers
  to the field. A key of an embedded field names the type and stays in the list.
- The first page of `ide_find_usages` has a `notes` entry for each kind of usage that the result
  leaves out, with the count (`<n> or more` when the search stopped at its limit), and an entry for
  each base method that the search does not search (a method of the Python class `object`).
  `ide_explain_symbol` has the new optional field `notes` with the same entries; its `usageCount`
  and `topUsages` do not hold a usage that is left out.
- The texts of `ide_find_usages`, `ide_find_implementations` and `ide_refactor_rename` say what a
  caller sees: each cursor collects up to about 5,000 results, a find-usages failure of the IDE gives a
  list that can be incomplete, and the value `ask` of `overrideStrategy` and
  `relatedRenamingStrategy` waits until a person answers an IDE dialog. The skill file no longer
  tells a caller to pass the sub-project root: the workspace root also selects the workspace
  project, and only `ide_sync_files` with no `paths` syncs just the sub-project of its root. The
  `kind` list of `ide_find_symbol` in `docs/USAGE.md` gives `FIELD` and `CONSTANT` their own lines.
- `ide_find_file` builds its name matcher with `NameUtil.buildMatcher(pattern).build()`, not with the
  overload that takes `NameUtil.MatchingCaseSensitivity`. JetBrains scheduled that overload for
  removal from the build 262 on. The matcher is the same: it ignores case (#255).
- `ide_file_structure` no longer shows the lambda nodes of a Java file or a PHP file when `show` is
  omitted: the Structure tool window of the IDE hides them in its default state. To get them, pass
  `lambdas` in `show` (for Java `["non_public", "fields", "lambdas"]` is the old default) (#341).
- The plugin no longer calls `PluginManagerCore.getPlugin`, which is internal API of the IntelliJ
  Platform from the build 262 on. The version in `serverInfo` comes from a resource that the build
  writes with the version of `plugin.xml`. The check for the PHP and the Rust plugin reads the
  extensions that IdeSense registers only when that plugin is installed and enabled. The results do
  not change (#257).

### Removed
- The default server name and port for JetBrains Aqua (`aqua-idesense`, port 29180). JetBrains
  discontinued Aqua. An IDE with the product code `QA` now gets the defaults of an IDE with no
  entry: `jetbrains-idesense` and port 29199. The ports of the other IDEs do not change (#241).

### Fixed
- The notification that "Copy Configuration" shows for Claude Code, and the README, gave the
  scopes of `claude mcp add` wrong. They now say that `--scope project` writes the shared file
  `.mcp.json`, and that `--scope local`, the default, is the scope for one person in the current
  project.
- `ide_type_hierarchy` and `ide_call_hierarchy` dispose the per-call hierarchy browser once the
  tree is converted. Every call constructed a `HierarchyBrowserBaseEx` (a Swing panel whose
  constructor registers a `SingleAlarm` under it in the Disposer tree) and never released it, so
  an agent that issued hierarchy calls in a loop grew the IDE's Disposer tree and heap for the
  life of the process (#26).
- `ide_type_hierarchy` `className` works on Go and Rust, and resolves plain class names on every
  language. It only used the `QualifiedNameProvider` extension point: in the 2026.2 IDEs RustRover's
  `RsQualifiedNameProvider.qualifiedNameToElement` returns null and GoLand registers no provider, so
  every Go/Rust name reported "Class not found". The lookup now falls back to the Go to Symbol popup;
  a name that is not a class-like declaration returns a clear error (#59).
- `ide_find_implementations` and `ide_explain_symbol` no longer make GoLand rebuild its stub index.
  For a Go method that a type gets through an embedded pointer, GoLand's search returns a light
  element (`GoLightMethodDeclaration`) whose text offset is -1. The tool used that offset inside the
  search callback; the platform took the `IndexOutOfBoundsException` for index damage, rebuilt the
  stub index and put every open project into dumb mode. The tool now takes the position from the
  navigation element, lets no exception except a cancellation leave the search callback, and
  returns the promoted method one time, at its declaration (#129).
- `ide_find_implementations` returns only results whose file is in the `scope`: in GoLand the
  default `project_files` scope returned library types. A result above the collection limit of 500
  no longer ends with `hasMore: false`: a cursor call continues the search, up to the cursor limit
  of 5,000 results. An implementation that a Rust macro writes is listed at the macro call (#134).
- `ide_find_implementations` no longer hides a cancellation of its search for Java lambdas and
  method references. The call then returned a partial list as a success.
- The name anchors of `ide_explain_symbol`, `ide_type_hierarchy`, `ide_call_hierarchy` and
  `ide_find_usages` find a name on a large project. They took the first 40 items of the Go to Symbol
  search and filtered by exact name after that. A name that the popup ranks after many other items
  gave "Symbol not found", a silent choice between two types of the same name, or a cut
  `candidates` list. They now take each item with the exact name, and the message of an ambiguous
  name gives the number of all matches. The exact mode of `ide_find_symbol` had the same cause: it
  lost an exact name that came after its collection cap (#131).
- `ide_find_class` with a scope that holds libraries no longer fails with `internal_error`
  "Wrong offset: -1" when the IDE cannot match a compiled class to the decompiled text of its class
  file. The result keeps such a class with `line` and `column` `null`, as Go to Class lists it.
  When the IDE gives no document for the file of a class, the match also has no line and column;
  it had line 1 and column 1 (#316).
- `ide_search_text` with `context` `code`, `comments` or `strings` returns each match whose
  `contextType` has the related label. The filter was the occurrence mask of the word index, which
  is a different classification: matches in plain text, in HTML and in JSON strings were absent from
  the filtered results. One case is lost: `strings` no longer finds a word that follows an escape
  sequence with no space (`World` in `"Hello\nWorld"`). `all` did not find it before (#133).
- `ide_search_text` returns a word inside an injected language fragment one time, as a match of
  its file. Examples of such fragments are a code block of a Markdown file or of a KDoc comment, a
  section of a PHPT file, a Vue template interpolation and a regular expression literal. The search
  also walked the fragments and gave a second match with the path `/<file name>`, the line and the
  column in the fragment, and the label of the word in the fragment, for example `CODE` for a word
  in a KDoc code span. With a `context` filter, the second match could be the only match of its
  line (#184).
- The excluded-path rules of `ide_search_text` test a file of a content root outside the project
  base path with its path relative to that content root. They tested its absolute path. So a
  folder above the content root with the name of a rule, for example `node_modules` or `venv`,
  removed each file of the root from the result, and the rules for `build/`, `bin/`, `out/`,
  `.gradle/`, `env/` and `.env/` at the root never applied there. A folder beside the base path
  whose name starts with the name of the base path folder (`app` and `appbin`) got a wrong
  relative path (`bin/...`), and its files were removed. A file below the base path keeps its
  path relative to the base path. A file of the project outside the base path and outside each
  module content root now gets no rule. Before, the rules tested its absolute path (#148).
- `ide_find_super_methods` at a method that a Go interface declares returns that method with an
  empty hierarchy. The `method` field named the interface, and the hierarchy listed the super
  interfaces of the interface: the result of Go to Super in GoLand for the type. A position on the
  type name still returns them (#135).
- A `FindUsagesProvider` that throws from `getType` no longer fails the whole call with
  `internal_error`. `XmlFindUsagesProvider` throws for an `HtmlFile`, which failed
  `ide_call_hierarchy` when a tree node was an HTML file. The kind then comes from the class name of
  the element (#126).
- `ide_find_usages` on a Go method that implements an interface method also returns the usages of
  the interface method, as Find Usages of GoLand does. The first page names the interface methods
  in a new `notes` field (absent when there are none). The tool asked GoLand's handler factory for
  the handler in a mode that opens the dialog "Find Usages of the Interface Methods?". Off the EDT
  the dialog threw, and the tool returned only the references to the concrete method, with no
  warning. The tool now asks for the handler in the mode of the Find Usages action without its
  dialog. GoLand then shows its notification "Looking for usages of the interface methods" until
  the user selects "Don't show again". A handler factory that throws now gives a `warnings` entry:
  PhpStorm gives it for a method with a base method. The `usageCount` and `topUsages` of
  `ide_explain_symbol` include the same usages (#130).
- `ide_find_usages` and `ide_explain_symbol` in GoLand return the usages in comments, the "Usage in
  comments" group of Find Usages. The tool searched on the path of highlight usages, where the Go
  handler removes the comment references. For Go, the tool now takes the search of the Find Usages
  action. A usage in a comment points at the word, not at the start of the comment.
  `ide_explain_symbol` counts these usages in `usageCount`, and its `topUsages` lists the code
  usages first (#132).
- `ide_find_usages` and `ide_explain_symbol` on a JavaScript or TypeScript member that overrides a
  base member return the usages through the base member. For a member with a base member in
  another class, WebStorm's handler factory asked "Do you want to find usages of the base
  method?". Off the EDT the question threw: the tool searched only the references to the member,
  and each call logged a stack trace. The tool now asks for the handler in the mode of highlight
  usages, which asks no question. It searches each base member in a second pass (#171).
- `ide_find_usages` and `ide_explain_symbol` on an item of a Rust trait impl return the usages
  through the trait item. RustRover's handler factory asked "Do you want to find usages of the base
  declaration?". Off the EDT the question threw: the tool searched only the references to the impl
  item, and each call logged a stack trace. The tool now asks for the handler in the mode of
  highlight usages and searches the trait item in a second pass (#172).
- `ide_find_usages` and `ide_explain_symbol` on a Python method that overrides a method of a base
  class return the usages through the base method. PyCharm's handler factory asked "Do you want to
  find usages of the base method?". Off the EDT the question threw: the tool searched only the
  references to the method, and each call logged a stack trace. The tool now asks for the handler in
  the mode of highlight usages and searches each base method in a second pass. The tool does not
  search a method of the class `object` (#208).
- `ide_find_usages` and `ide_explain_symbol` on a Java method or constructor no longer give the
  `warnings` entry "handler JavaFindUsagesHandler threw on primaryElements" and no longer write two
  stack traces to the IDE log for each call. The handler asserted the EDT for each method and
  constructor. For a method that overrides a super method, the tool returned the usages of the
  deepest super methods with no mark. It now returns the usages of the method itself with no mark
  and the usages of each super method with `match: BASE`. A Kotlin function or property that
  overrides a declaration had the same defect (the `warnings` entry "handler Function threw on
  primaryElements") and now gets the same result (#175).
- `ide_find_usages` and `ide_explain_symbol` mark a dynamic usage with `match: DYNAMIC`. A dynamic
  usage came back with no mark, as a sure usage: for example a call `x.send()` on a value with no
  known type. The mark follows the rule of the "Dynamic usages" group of the IDE's Find Usages
  window, and in JavaScript and TypeScript also the rule of WebStorm. A symbol name in a code span
  of a Markdown file has the mark too, as in the IDE. WebStorm hides these usages by default (#196).
- `ide_find_usages` and `ide_explain_symbol` on a PHP method with a base method no longer give the
  `warnings` entry "Find-usages handler factory PhpFindUsagesHandlerFactory threw while creating
  the handler" and no longer write a stack trace to the IDE log for each call. PhpStorm's handler
  factory asked "Do you want to find usages of base method?", and off the EDT the question threw.
  The tool now asks the factory for no PHP method: it searches the references to the method itself,
  and the usages of each base method and of the other methods that override that base method with
  `match: BASE`. The result holds each usage of the answer "Base Method" (#182).
- `ide_find_usages` and `ide_explain_symbol` on a PHP method also return the usages of each method
  that overrides or implements it, as Find Usages of PhpStorm does. Such a usage has the new mark
  `match: OVERRIDE`: it is a call on a value whose type has the overriding method. At an interface
  method these calls were absent, with no note. The `notes` entry of `ide_find_usages` names the
  overriding methods and gives the count of the `OVERRIDE` usages. The declarations of the
  overriding methods are not usages (#183).
- `ide_find_usages` and `ide_explain_symbol` on a PHP class, interface, trait or enum leave out the
  references through `$this`, `self` or `static` inside the class, as Find Usages of PhpStorm does by
  default. The tool listed them as plain usages. The first page has a `notes` entry with their
  count (#179).
- `ide_find_usages` no longer shows a `warnings` or a `notes` entry two times when the IDE started
  the search again after a write action.
- `ide_find_usages` and `ide_explain_symbol` name the class in the `warnings` entry of a
  find-usages handler or handler factory that throws, also when the class is anonymous. The entry
  had two spaces and no name, for example
  `Find-usages handler  threw on findReferencesToHighlight` for the handler of PyCharm for a class.
  The name of an anonymous class is now the class name without the package, for example
  `PyFindUsagesHandlerFactory$1`. The entry for a named class does not change (#206).
- `ide_explain_symbol` gives `usageCount: 200` and `usagesTruncated: true` for a symbol with more
  than 200 usages. For a Go symbol, the count was 200, 201 or 202, and equal calls gave different
  values. The search of the IDE gives usages from more than one thread, and some usages arrive
  after the tool stops the search. The tool counted these usages too (#215).
- The companion skill (`SKILL.md`, `tools-reference.md`) had wrong or absent facts about the
  tools. It now says that the `subtypes` of `ide_type_hierarchy` is a flat list, that a fresh
  `ide_find_usages` search takes the `symbol` anchor or a position, and that `ide_find_file` and
  `ide_search_text` return the pagination fields. It also gives the limit of 100 `problems` of
  `ide_diagnostics` (with no truncation flag), the stop of a cursor at 5,000 results, one
  `ide_search_text` match for each line, and the project-only file paths of `ide_type_hierarchy`
  (file mode) and `ide_file_structure`.
- The change notes of the plugin take no text of the older project. `CHANGELOG.md` also held the
  changelog of the older project, and IdeSense uses its version numbers again. The build took the
  change notes of the 2.0.0 plugin from the section `[2.0.0]` of the older project, and it merged
  the two sections `[1.0.0]`. The changelog of the older project is now in
  `docs/CHANGELOG-before-rebrand.md`.
- The description of the server no longer names "safe delete" as a capability. No tool does safe
  delete (#169).
- The descriptions of `ide_file_structure` and `ide_find_symbol` no longer say "disabled by
  default". Both tools are on by default (#168).
- `ide_file_structure` no longer puts parts of an annotation or a decorator into the modifiers of a
  declaration. When the arguments had white space, parts of them stayed at the start of the line.
  For example, `@Deprecated(since = "3.9")` gave
  `= "3.9") static public loadDataAndPrepareJob(...)`. The line now starts with the keywords only:
  `static public loadDataAndPrepareJob(...)`. Java and Kotlin annotations and JavaScript and
  TypeScript decorators had this defect (#173).
- `ide_file_structure` gives a node the line where the Structure window of the IDE goes: the line of
  the navigation element of the node. In WebStorm, the node `default` of an `export default { ... }`
  object had the line 1, because the IDE makes a node with no place in the source for it. It now has
  the line of the first member of the object. The node `exports` of `module.exports = { ... }` also
  had the line 1, and it now has the line of its first member. When the navigation element is in
  another file, for example the source of a compiled class, the line stays the line of the node in
  the file (#197).
- `ide_file_structure` keeps a JavaScript or TypeScript object literal that the IDE shows with no
  text, for example an object in an array, with its children. The node has the name `{}`. The
  outline left out such a node and all its children (#198).
- A node name of `ide_file_structure` is one line. Each run of white space becomes one space. A name
  that had a line break and is longer than 80 characters is cut and ends with `…`; a name with no
  line break stays complete, so a long function signature stays whole. In WebStorm, the name of a
  spread element over several lines had these lines, so the outline had lines that were no nodes
  (#199).
- `ide_file_structure` writes the keyword `static` one time for a Java static initializer:
  `static class initializer`, as the Structure tool window. The line was
  `static static class initializer` (#326).
- `ide_file_structure` leaves a comment between two modifier keywords out of the modifiers of a
  Java or Kotlin declaration. For `public /* c */ static void m() {}` the line was
  `public /* c */ static m(): void`, and a line comment also brought the next keyword after `//`.
  The line is now `public static m(): void` (#282).
- `ide_file_structure` gives a Python function no modifiers, as each other Python node. A static
  method, a class method, `__new__`, `__init_subclass__` and `__class_getitem__` had the modifier
  `STATICMETHOD` or `CLASSMETHOD`, the name of an enum constant of PyCharm and no keyword of the
  source (#280).
- A cancelled tool call no longer writes error entries to the IDE log. The server logged the
  cancellation with its exception, and the platform logger wrote "Control-flow exceptions ...
  should never be logged" in place of the exception. When the IDE stopped the MCP server during a
  call, the server also updated the command history of the disposed project. That update gave a
  second entry. Now a cancellation of the call itself ends the call with no log entry and no
  answer. This occurs, for example, when the server stops. A change of the host or the port in the
  settings starts the server again. The restart cancels a call that runs for more than one second,
  except a call over SSE. The entry of that call in the command history gets the status CANCELLED
  (#284). The IDE can also cancel an operation while the call is still active, for example when
  the index is not ready after an IDE start. Then the client gets the same answer as before, and
  the log gets one warning line with no exception (#127).
- The command history gives the new status CANCELLED to a tool call that ends because its
  coroutine is cancelled, for example when a change of the host or the port in the settings
  starts the server again. The entry has the duration and the text "The call was cancelled
  before it ended, for example because the server stopped." It kept the status PENDING, the same
  as a call that still runs. The status filter of the IdeSense tool window has the new value
  CANCELLED. A project that closes gets no update (#284).
- A tool call that meets the time limit of a service of the IDE gives the new error
  `ide_service_timeout`, with the text "A service of the IDE did not answer in its time limit
  (<the text of the timeout>). The limit belongs to the IDE, not to this request. Try again
  later." It gave `internal_error` with the text of a Kotlin coroutine timeout, for example when
  the TypeScript service of WebStorm did not answer in 20 s. The command history gets the status
  ERROR with the same text, and the log gets a warning and no error. The SEVERE entry "Failed to
  process command ... - timed out" does not change: the JavaScript plugin writes it, and the IDE
  names IdeSense as the plugin to blame because the call of IdeSense is on the stack (#333).
- `ide_sync_files` no longer logs two SEVERE entries ("Cannot run synchronous
  submitTransactionAndWait" and "Write-unsafe context!") that name IdeSense as the plugin to blame.
  Each request ran with the modality `ModalityState.any()`, and the platform permits no document
  commit in that modality. Each request now runs with `ModalityState.nonModal()`. The same commit
  also runs after a rename of `ide_refactor_rename`, and before a tool call when the setting "Sync
  external file changes before operations" is on. While a modal dialog is open in the IDE, a tool
  step that writes (for example this commit) waits until the dialog closes. The searches and
  `ide_diagnostics` do not wait, unless the setting "Sync external file changes before operations"
  is on: then each of these tools commits the documents first, and that step waits (#145).
- `ide_restart` no longer logs SEVERE entries "Write-unsafe context!" when the IDE saves the
  documents and the projects before the restart. The restart request ran with
  `ModalityState.any()`, and it now runs with `ModalityState.nonModal()`. While a modal dialog is
  open, the restart waits until the dialog closes (#147).
- `ide_find_super_methods` no longer returns an empty `hierarchy` when a write action interrupts
  the search of the super methods. The provider of the language took the cancellation for a
  failure, so the IDE did not run the search again. `ide_find_usages` and `ide_explain_symbol` take
  their base declarations from the same search. The search now starts again, in Go, JavaScript,
  Kotlin, PHP, Python, Rust and TypeScript (#210).
- The toolbar actions Clear History, Export History and Refresh of the IdeSense tool window update
  on a background thread. They updated on the EDT, so each update of the toolbar waited for the
  EDT. The IDE logged `to grab EDT for` lines for them (#128).
- A Rust module file as a result gets the module path of RustRover as its `qualifiedName`, and the
  `kind` `MODULE`. For example, `ide_find_definition` at `mod pathutil;` gave `crate::pathutil.rs`
  and `SYMBOL`. It now gives `globset::pathutil` and `MODULE`, the name that Copy Reference gives.
  When RustRover gives no module path, `qualifiedName` is `null`. A file as a result now also goes
  to the qualified-name providers of the other languages. In IntelliJ IDEA, a Gradle build script
  can now get the Gradle path of its project (#187).
- `ide_type_hierarchy` in RustRover no longer stops the subtypes of a trait at 100 types. It also
  no longer stops the supertypes of a type at 100 traits. For example, the trait `Flag` of
  ripgrep now gives all 104 types that implement it, as `ide_find_implementations` does (#185).
- A PHP class constant gets the `kind` `CONSTANT`, as a PHP constant outside a class. It had the
  `kind` `CLASS`, because the type name "Class constant" of PhpStorm contains "class" (#180).
- The `qualifiedName` of a Go struct field holds the name of its struct: `package.Struct.field`.
  It was `package.field`, so the fields of one name in two structs of one package had one name.
  For example, `ide_find_symbol` with the query `handler` on caddy gave `reverseproxy.handler` for
  two fields. They are now `reverseproxy.metricsUpstreamsHealthyUpdater.handler` and
  `reverseproxy.handleResponseContext.handler`. An embedded field gets the same form. A field of an
  anonymous struct gets the name of the nearest enclosing type declaration, and `package.field`
  when it has none. GoLand gives `package.field`: this name differs from GoLand on purpose (#136).
  The new name is no `symbol` anchor, as the name of a Go method (#139): use a position for a field.
- The warning of `ide_find_file` for a file contributor that failed names an anonymous contributor
  class by its class name without the package. The name was empty before.
- `ide_file_structure` passes a cancellation on when the read of the modifiers of a node is
  cancelled. Before, the walk went on with empty modifiers for that node.
- The signature of a node of `ide_file_structure` is one line, as the name. Each run of white space
  becomes one space. A signature that had a line break and is longer than 80 characters is cut and
  ends with `…`, as a name; a signature with no line break stays complete. In WebStorm, the
  signature of a node of an OpenAPI YAML file is the description of the node, which can have many
  lines. The outline had lines that were no nodes (#335).
- `ide_file_structure` returns `index_not_ready` in dumb mode, as the other tools that need the
  index. It returned the outline that the structure view of the language gives in dumb mode, with
  no error: in IntelliJ IDEA a Java outline with no types and no initializers, with the same lines
  as the full outline. In RustRover the call failed with `internal_error` (#174).
- `ide_file_structure` no longer starts a synchronous refresh of the file system inside its read
  action. For a file that was on the disk but not yet known to the IDE, for example after a
  `git pull`, the IDE logged the SEVERE entry "Do not perform a synchronous refresh under read
  lock" and did not refresh, and the tool answered `File not found: <path>` with no hint.
  `ide_type_hierarchy` with a position and `ide_refactor_rename` had the same refresh. These tools
  now do no refresh there. For a file of the project that is on the disk and that the IDE does not
  know yet, `ide_file_structure`, `ide_read_file` and `ide_refactor_rename` answer
  `File not found: <path>. The file is on the disk, but the IDE does not know it yet: call
  ide_sync_files, then call again.` Each other "File not found" answer does not change (#314).
- `ide_find_usages` no longer returns an empty or partial list of usages, and `ide_explain_symbol`
  no longer returns a `usageCount` and `topUsages` that are too low, when the IDE enters dumb mode
  during the search. The result had the warning "Find-usages handler ... threw on
  findReferencesToHighlight; skipped a search target — usages may be incomplete", or the same
  warning with `processElementUsages`. The search now waits for smart mode (no dumb mode and no
  scan of the files) and returns the full result. The wait of a call is at most 10 seconds in
  total; after that, the call gets `index_not_ready` (#195).
- `ide_find_implementations`, `ide_type_hierarchy` and `ide_call_hierarchy` no longer return an
  empty list with no error when the IDE enters dumb mode after the dumb mode check of the tool.
  `ide_find_definition` gave `internal_error` with the text of the platform `IndexNotReadyException`
  in the same case. After the dumb mode check at the start, the search of a tool now starts, and
  starts again, only in smart mode, with no dumb mode and no scan of the files: when dumb mode or a
  scan starts, the call waits for its end and returns the full result. During a scan with no dumb
  mode, the Java search of lambdas and method references gave no result before. The wait of a call
  is at most 10 seconds in total; after that, the call gets `index_not_ready`, also while
  `ide_index_status` shows `isDumbMode: false` during a scan. A call that starts in dumb mode still
  gets `index_not_ready` at once, a call that starts during a scan waits, and a tool that does not
  need the index does not wait. A call with a `cursor` has no dumb mode check at the start: when it
  must search again for its page in dumb mode, it gets `index_not_ready` at once, and it waits for a
  dumb mode or a scan that starts after that, with the same limit. Such a call gave the error
  "Search context invalidated due to file changes. Please re-search." or a short page before. The
  analysis of `ide_diagnostics` does not wait (#267).
- `ide_refactor_rename` and `ide_move_file` no longer return `success: true` with a "Successfully
  renamed" or "Successfully moved" message when the IDE enters dumb mode after the dumb mode check
  of the tool. The refactoring of the IDE then shows its dumb mode notification and makes no change.
  The rename or move now starts only after the end of a dumb mode (a scan of the files does not stop
  it), within the wait of a call of 10 seconds in total. When the wait comes to its limit, or when
  the IDE enters dumb mode during the rename or move and the element keeps its old name or the file
  does not move, the call gets `index_not_ready` with the message "The IDE went into dumb mode
  before the rename ran, and nothing changed. Wait for the end of the indexing (ide_index_status
  shows isDumbMode: false), then call again." For `ide_move_file` the message starts with "The IDE
  went into dumb mode before the move ran, and the file did not move." A rename or move with no
  change and no dumb mode gets the `tool_error` "Rename failed: the element still has its old name."
  or "Move failed: the file did not move." The rename of a file to its name with no extension, for
  example of `notes.txt` to `notes`, gets the `tool_error` "New name is the same as the current
  name", as the rename to `notes.txt` does (#295).
- The SSE transport no longer logs a cancellation at ERROR when the channel of a session closes
  between the check and the send of an event. The cancellation now ends the sending coroutine with
  no log entry, as in the request handlers (#283).
- `ide_find_symbol` and the name anchors in GoLand order a Go embedded field (kind
  `ANONYMOUS_FIELD`) as a value, after the declarations of the same name. It could come before the
  type that it embeds when its file sorted first (#286).
- The tools that give a kind, for example `ide_find_definition`, `ide_find_class` and
  `ide_find_symbol`, give the kind `TYPE_ALIAS` to a Kotlin type alias, as for a Rust or a
  TypeScript type alias. It was `SYMBOL`. The `qualifiedName` of a Kotlin type alias does not
  change. Part of #278.
- `ide_find_definition`, `ide_find_class` and `ide_find_symbol` give a Kotlin type alias the fully
  qualified name (the package and the name, with the class in front for a nested alias). The IDE gives
  no name for it, so this is a deviation on purpose (#278).
- A file or a directory node (for example a caller that is a file) has `enclosingScope: []`. The list
  held the absolute directories of the file, from `/` down (#285).
- The tools that take a `file`/`line`/`column` position (`ide_find_usages`, `ide_find_definition`,
  `ide_call_hierarchy`, `ide_find_implementations`, `ide_find_super_methods`, `ide_explain_symbol`,
  `ide_type_hierarchy` and the rename of a symbol with `ide_refactor_rename`) tell a file that the IDE
  does not find from a position with no element. For a file of the project that is on the disk and
  that the IDE does not know yet, they answer `File not found: <path>. The file is on the disk, but
  the IDE does not know it yet: call ide_sync_files, then call again.`, as `ide_file_structure` does.
  For a path that is not on the disk, and for a file outside the project and its libraries, they
  answer `File not found: <path>`. They answered "No element found at position ...", "No element
  found at the specified position" or "No class found at the specified file/line/column position."
  in each case, so the caller could not see that the file was the problem. For a file that the tool
  finds, the "no element" answers do not change (#354).
- `ide_find_usages`, `ide_find_definition`, `ide_call_hierarchy`, `ide_find_implementations`,
  `ide_find_super_methods`, `ide_explain_symbol` and `ide_read_file` find a file below a module
  content root outside the project base folder by its path relative to that content root, the path
  that the tools give for such a file. The position tools answered "No element found at position
  ...", and `ide_read_file` answered `File not found` with a false hint to call `ide_sync_files`. A
  relative path tries the base folder first, then each content root, as `ide_file_structure` does
  (#357).
- The `context` filter of `ide_search_text` keeps the matches of the three context filters of Find
  in Files: `"comments"` is "In Comments", `"strings"` is "In String Literals" and `"code"` is
  "Except Comments and String Literals". The `contextType` label is `COMMENT` when "In Comments"
  finds the match, else `STRING_LITERAL` when "In String Literals" finds it, else `CODE`. The tool
  asks the matcher of Find in Files. The label came from substrings of the names of the element
  types, and the filter compared the label, so a number literal got `STRING_LITERAL` and was absent
  from the result of `context: "code"`. Each line of a Markdown code fence now gets
  `STRING_LITERAL` and is in the result of `"strings"`, also with no info string, as the IDE
  highlights it as a string; it had `CODE`. A backtick span stays `CODE`. A match that is in a
  comment and in a string literal for the IDE, for example in a Python docstring, comes with
  `"comments"` and with `"strings"`, and its label is `COMMENT`. The matches of `context: "all"` do
  not change (#144). In a PHP file, `context: "code"` no longer returns the lines that have the word
  only in a comment or in a string literal: the label of a match no longer depends on the PSI root
  of the file that the search visits (#181).

## [2.1.0] - 2026-11-09

### Added
- New `ide_explain_symbol` tool (#41): fused one-round-trip symbol overview — declaration +
  signature + quick documentation (plain text) + supers + implementations + usage summary,
  with optional declaration diagnostics via `includeDiagnostics`. Anchors on a symbol name /
  qualified name (an ambiguous name returns a candidates list instead of guessing) or an
  exact file position, so agents can skip the find-coordinates-first step.

### Changed
- `ide_call_hierarchy`: the default `maxDepth` is 3 (was 7), and the tree holds at most 200 nodes,
  filled depth-first. A new `truncated` field is `true` when the walk stopped at this limit.
  Callers trees of frequently called functions were 60K–250K characters before and failed in
  clients (#116).
- `project_production_files` / `project_test_files` in a project without production (or test)
  source roots now return a `scope_matches_no_files` error instead of an empty list, in
  `ide_find_usages`, `ide_find_symbol`, `ide_find_file`, `ide_find_class` and
  `ide_find_implementations`. The scope itself keeps the IDE's semantics (the IDE's
  "Project Production Files" scope is also empty there); the error only makes the empty scope
  visible, because `[]` read as "no usages" (#116).
- `ide_find_symbol` and `ide_explain_symbol` order same-name symbols: declarations (class,
  function, …) before values (field, variable, …), then a symbol declared in a file of its own
  name. The Go to Symbol popup sorts same-name items by proximity to the file open in the
  editor; a headless call has no editor, so the old order was arbitrary and could put attribute
  assignments above the declaration. Remaining ties sort by file, line and column, so the order
  is the same in every IDE session. Names keep the popup's match order (#116).
- `ide_index_status` without `project_path` while several projects are open returns the status
  of every open project (`projects: [{name, path, isDumbMode}]`) instead of
  `multiple_projects_open` (#116).
- `ide_diagnostics`: `problems` and `problemCount` are `null` when the file analysis timed out,
  instead of an empty list that read as a clean file (#116).
- Paginated tools echo the page size of the call in `pageSize`; it was `0` on an empty page and
  the item count on a short page (#116).

### Fixed
- Source-line text is bounded: `preview` (`ide_find_usages`, `ide_find_definition`,
  `ide_explain_symbol`) and `ide_search_text` match `context` hold at most 200 characters of
  the line, cut to a window around the match with `…` at each cut end. One match on a minified
  line was 1.66M characters before, and a smaller `pageSize` could not help (#116).
- `ide_search_text` reports `line` and `column` of the occurrence itself. A word inside a
  multi-line comment or string was reported on the comment's first line, or not at all. The
  search also no longer copies the whole line for every PSI ancestor of an occurrence (#116).
- Caret errors of `ide_find_usages`, `ide_call_hierarchy` and `ide_find_implementations` name up
  to 3 named elements of the requested line with their columns, or say that the line is blank
  (#116).
- A platform "PSI and index do not match" failure returns a retryable `index_out_of_sync` error
  instead of `internal_error` with the raw platform text, and is logged at WARN, not ERROR (#116).
- `ide_sync_files` names requested paths that are excluded from the project (and are not part
  of a library): the IDE refreshes them but does not index them (#116).
- `ide_find_file` no longer drops in-scope files on extension-only queries (`*.py`, `.py`, `py`).
  The default contributor enumerates the machine-global VFS name table in append order
  (scope and `IdFilter` are ignored on that path), so the old `limit*3` candidate-name cap
  filled up with library names matching the un-anchored pattern (typeshed stubs, SDK
  sources) and starved recently indexed project files. The name enumeration is no longer
  truncated; names are ranked by matching degree and the scope-filtered item phase stops at
  the collection limit instead. Was most visible on PyCharm, where `*.py` could collapse to
  a single file (#87).
- `ide_find_file` no longer swallows file-contributor failures at debug level: a contributor
  that throws mid-search is logged at WARN and reported through a `warnings` list on the first
  page (same contract as `ide_find_usages`), and cancellation exceptions are rethrown instead
  of being eaten, preserving the read-action retry contract (#87).
- `ide_find_usages` no longer degrades silently when a language's find-usages handler throws
  during target expansion: the response now carries a `warnings` list naming each failed
  stage (`primaryElements` / `secondaryElements` / `findReferencesToHighlight`), so agents
  can tell a partial result from a complete one. `ide_explain_symbol`'s usage facet reports
  the same degradation through its existing `warnings` field. `warnings` is `null` on
  complete searches (#81).
- `ide_find_definition` on a Kotlin constructor call now reports the class being constructed
  — kind `CLASS`/`DATA_CLASS` and class qualified name, matching the declaration-site result
  and Java's `new Foo()` behavior — instead of `STRUCT` with a member-style qualified name (#17).
- `ide_find_file` no longer doubles a leading `*` wildcard when building its match pattern,
  so queries like `*.java` and `*Test.kt` match exactly as written (#16).

## [2.0.0] - 2026-07-18

### Removed
- **Seven tools removed** in refocusing IdeSense on code analysis without human-in-the-IDE
  interaction: `ide_open_file` and `ide_get_active_file` (editor interaction),
  `ide_refactor_safe_delete`, `ide_optimize_imports`, `ide_convert_java_to_kotlin`, and
  `ide_reformat_code` (code mutation), `ide_build_project` (dev-loop driver). **Breaking** for
  MCP clients that call these tools. `ide_refactor_rename` and `ide_move_file` remain as the
  minimal retained refactorings.
- **`totalCount` removed from every paginated search result** (`ide_find_usages`, `ide_find_class`,
  `ide_find_symbol`, `ide_find_file`, `ide_find_implementations`, `ide_search_text`). It duplicated
  `totalCollected`, but the name implied a whole-project total, so an agent could stop paginating
  early and miss results. Completeness is signalled by `hasMore`/`nextCursor`; `totalCollected` (the
  collected count) remains. **Breaking** for clients that read `totalCount` (#30).
- **`isIndexing` and `indexingProgress` removed from `ide_index_status`.** `isIndexing` always
  mirrored `isDumbMode` and `indexingProgress` was always `null`; the result is now just
  `{ isDumbMode }`. **Breaking** for clients that read those fields (#31).

### Changed
- Mission statements (README/Marketplace description, CLAUDE.md, agent skill) rewritten to the
  analysis-first philosophy. `ide_diagnostics` still reports last-build errors via the passive
  build listener — only the ability to *trigger* builds is gone.
- **Error taxonomy unified** so agents parse one shape. `invalid_scope` is now built from the central
  `McpErrors` vocabulary — it gains a human-readable `message`; `error`/`parameter`/`provided`/
  `supportedValues` are unchanged — across all seven scope-taking tools (the five search tools plus
  `ide_type_hierarchy`/`ide_call_hierarchy`). A missing `query` on the search tools now returns the
  structured `invalid_arguments` shape (a `missing_required` violation) instead of a generic
  `tool_error` string. **Breaking** for clients that matched the old missing-`query` message (#39).
- **Analysis-only default tool set.** Fresh installs now enable every read-only analysis tool:
  `ide_find_symbol` and `ide_file_structure` leave the default-disabled set (#72). The retained
  refactorings `ide_refactor_rename` and `ide_move_file` become opt-in instead, joining
  `ide_install_plugin`, `ide_restart`, and `ide_read_file` (enable any tool under Settings →
  Tools → IdeSense). Installs that ever saved the tool toggles are unaffected — persisted
  settings replace the defaults entirely. **Breaking** for MCP clients on fresh installs that
  call the refactoring tools without opting in.

### Added
- **Security — non-loopback bind is now opt-in.** There is no authentication on any transport, so
  binding a non-loopback host (`0.0.0.0`, a LAN address, …) hands every enabled tool to any machine
  that can reach the port. A new **Allow non-loopback bind** setting (off by default) must be
  ticked for such a host to be honored; without it the server falls back to `127.0.0.1`, keeps
  running (local agents are unaffected), and warns via notification. URLs reported in the status
  panel and generated client configs now reflect the host actually bound, not the configured one
  (#25).

### Fixed
- **Security:** disabled tools are now refused at the `tools/call` dispatch site instead of only
  being hidden from `tools/list`; a client that already knows a disabled tool's name gets a
  clear "disabled by user settings" error (#23).
- **Security:** `ide_install_plugin` requires the source `.zip` to resolve (canonically, symlinks
  followed) inside the open project's roots, mirroring the containment other file-taking tools
  apply; out-of-root paths are rejected. For cross-project dev loops, copy the zip into the
  target project first (#24).

## [1.0.0] - 2026-06-25

### Changed
- **Renamed to IdeSense** and established as an independent project, forked from
  [`jetbrains-index-mcp-plugin`](https://github.com/hechtcarmel/jetbrains-index-mcp-plugin) by
  Carmel Hecht (MIT). New plugin id `com.github.vcth4nh.idesense`; MCP server ids renamed
  `<ide>-index` → `<ide>-idesense`. **Existing users must update their MCP client config to the new
  server name.**
