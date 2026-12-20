# IdeSense - Tools Reference

This reference documents **return shapes and tool selection** for the IDE MCP tools enabled by
default. Parameters are provided by the live JSON schema in `tools/list` — consult that payload
for parameter names, types, defaults, and enum values. The remaining tools are listed under
**Other tools** at the end.

**Path conventions**: file paths for project files are relative to the project root;
library/dependency paths returned by the plugin (absolute paths or `jar://` URLs) must
be passed back unchanged. Line and column numbers are **1-based**.

**`stale`**: each paginated tool returns this field. `true` means that the code of the project changed in the IDE after the first call of this search. Then the results can differ from the current code: search again with no `cursor`.

---

## Navigation Tools

### ide_find_usages
Find semantic references to a symbol (not text search). Anchor by `symbol` (name or qualified name) or by `file`+`line`+`column`; an ambiguous `symbol` returns `{ candidates, message }`. Paginated; `totalCollected` is a collected count (a cursor stops its collection at 5,000 usages; see Pagination in SKILL.md), not a guaranteed whole-project total — page with `hasMore`/`nextCursor`.

**Returns**: `{ usages: [{ file, line, column, preview, usageType, enclosingScope, match? }], truncated, nextCursor?, hasMore, totalCollected, offset, pageSize, stale, warnings?, notes? }` — non-null `warnings` (first page) means that the find-usages code of the IDE for this language, or a usage searcher of a plugin, failed in a part of the search. The search skipped that part, so the list can be incomplete: check with a text search. `notes` (first page, absent when it has no entry) names the base declarations and gives the count of the `BASE` usages. An example: `'area' overrides or implements Shape.area (src/normal.js:16:5). The result also holds the usages of this base declaration, because a call through it can run 'area'. A usage with match BASE can also refer to another declaration that overrides or implements the base declaration. 1 of the 5 usages has match BASE.` After that entry, `notes` names the overriding declarations that the search also covers (for a PHP method), with the count of the `OVERRIDE` usages; each base method that the search does not search (`The base method <qualified name> is not searched: each class is a subclass of object.`, a method of the Python class `object`); and each kind of usage that the result leaves out, with the count (`<n> or more` when the search stopped after 5,000 usages):
- `<n> composite literal keys that name a struct field with the same name as this type are not in the list.` (Go, for a type: the key refers to the field. A key of an embedded field stays.)
- `<n> references to this class through $this, self or static inside the class are not in the list.` (PHP, for a class.)
- `<n> usages that plugins of the IDE add with no position in a file are not in the list.` (Each language: a plugin gave the usage with no file, line and column.)

**Usages from plugins**: the result also holds the usages that a plugin of the IDE adds to Find Usages, as the Find Usages window lists them, for example the string literals of the gate calls that the Laravel plugin of PhpStorm adds for a method of a policy class. They come for the symbol and for each base declaration (`match: BASE`). With the scope `project_files` or `project_and_libraries`, such a usage is listed also when its file is outside the scope (for example a library file), as in the Find Usages window.

For a method or a function, the last entry of `notes` names the string literals in the search scope whose whole text is its name, for example `'canAccess'` for a Laravel policy method `canAccess`. Only a literal of the language of the symbol counts (a dialect counts as its base language); for a JavaScript or TypeScript symbol, the script code of an HTML or Vue file counts too. The entry gives the count (`At least <n>` when the search stopped at 20 literals or after 100 parsed files; with no literal in these files there is no entry), the place of 3 of them (the values of a declaration first, then in the order of the paths; `<file name> (library)` outside the project), and the declaration (a constant, a field, a variable) whose value each one is, when there is one. Code can call the method through such a string (by reflection or through a framework), and the result does not hold these calls. Call `ide_find_usages` on that declaration to see where the string goes. An example: `1 string literal in the search scope holds exactly the name 'canAccess': app/Policies/AlbumPolicy.php:35:28 (the value of \App\Policies\AlbumPolicy::CAN_ACCESS). Code can call 'canAccess' through this string (for example by reflection or through a framework), and such calls are not in the result. ide_find_usages on \App\Policies\AlbumPolicy::CAN_ACCESS shows where its string goes.`

For a method or a function, the last entry of `notes` names the string literals in the search scope whose whole text is its name, for example `'canAccess'` for a Laravel policy method `canAccess`. Only a literal of the language of the symbol counts (a dialect counts as its base language); for a JavaScript or TypeScript symbol, the script code of an HTML or Vue file counts too. The entry gives the count (`At least <n>` when the search stopped at 20 literals or after 100 parsed files; with no literal in these files there is no entry), the place of 3 of them (the values of a declaration first, then in the order of the paths; `<file name> (library)` outside the project), and the declaration (a constant, a field, a variable) whose value each one is, when there is one. Code can call the method through such a string (by reflection or through a framework), and the result does not hold these calls. Call `ide_find_usages` on that declaration to see where the string goes. An example: `1 string literal in the search scope holds exactly the name 'canAccess': app/Policies/AlbumPolicy.php:35:28 (the value of \App\Policies\AlbumPolicy::CAN_ACCESS). Code can call 'canAccess' through this string (for example by reflection or through a framework), and such calls are not in the result. ide_find_usages on \App\Policies\AlbumPolicy::CAN_ACCESS shows where its string goes.`

**Base declarations**: a Go, Java, JavaScript, Kotlin, PHP, Python, Rust or TypeScript member can override or implement a base declaration. Then the result is the union of the usages of the member and the usages of each base declaration. The search collects the usages of the member itself before the usages of the base declarations. For a PHP method, the search of each base method also covers the other methods that override or implement that base method. For a PHP method, the result also holds the usages of each method that overrides or implements it, after the usages of the base declarations; the declarations of these methods are not in the result (`ide_find_implementations` lists them). `match` marks a usage that is not sure:
- no `match`: the usage refers to the symbol itself.
- `BASE`: the usage refers to a base declaration, or to another declaration that overrides or implements a base declaration. It is a call on a value of the base type, which can run this symbol or another implementation, or a call on a value of another type that implements the base declaration.
- `OVERRIDE`: the usage refers to a PHP method that overrides or implements this symbol. It is a call on a value whose type has that overriding method.
- `DYNAMIC`: only the name matches, and the type of the receiver is not known. In all languages, a reference that does not resolve to a declaration has this mark. In JavaScript and TypeScript, a reference that the language plugin cannot resolve to the symbol with certainty also has this mark. Examples are `s.area()` on a value with no known type, and a name in a string literal. A symbol name in a code span of a Markdown file also has this mark.

`usageType` values: `METHOD_CALL`, `FIELD_ACCESS`, `IMPORT`, `PARAMETER`, `VARIABLE`, `REFERENCE`, `COMMENT` (a usage inside a comment or a doc comment, in every language). Paginated (see Pagination in SKILL.md).

### ide_find_definition
Go to where a symbol is defined.

**Returns**: `{ definitions: [{file, line, column, name, kind, preview, qualifiedName?, enclosingScope?}] }`

One entry for each declaration that Go to Declaration offers at the position, in the order of the IDE; one declaration gives a list with one entry. Several entries come, for example, for a PHP function with a declaration in a stub and one in a polyfill, or for a call that matches several overloads. No declaration gives the error `Could not resolve symbol definition`.

Handles packages, compiled classes, and library sources (`jar://` URLs).

### ide_find_class
Search for class-like/type declarations by name using IDE's Go to Class index (Ctrl+N / Cmd+O equivalent): classes, interfaces, enums, records, structs, traits, objects, annotations, and similar type declarations. Not methods/fields/functions — use `ide_find_symbol` or a text search for those.

**Returns**: `{ classes: [{name, qualifiedName?, kind, file, line?, column?}], query, nextCursor?, hasMore, totalCollected, offset, pageSize, stale }`

`line` and `column` are `null` for a class with no position, for example a compiled class that the IDE cannot match to the decompiled text of its class file.

Project results use relative paths; dependency/library results may use absolute paths or `jar://` URLs.
Exact (case-insensitive) by default; with `fuzzySearch: true`, IDE camelCase/substring matching applies (`USvc` → `UserService`).

### ide_find_file
Search for files by name using IDE's file index (Ctrl+Shift+N / Cmd+Shift+O equivalent).

**Returns**: `{ files: [{name, path, directory}], query, nextCursor?, hasMore, totalCollected, offset, pageSize, stale, warnings? }`. Non-null `warnings` (first page) means a file contributor failed and the list may be incomplete.

Project results use relative paths; dependency/library results may use absolute paths or `jar://` URLs.

### ide_find_implementations
Find flat implementation, inheritor, and override locations for a class/interface/trait/protocol or method — anchored at a declaration or a resolvable reference. `ide_type_hierarchy` with `direction: "subtypes"` gives the subtypes, up to `maxDepth` levels, as a flat list with no parent links. A cursor stops its collection at 5,000 results; `totalCollected` is a collected count. An implementation whose element has no name, for example a Java anonymous class or a Kotlin object expression, is a row: its `name` is the text of the Go to Implementation list of the IDE (for example `Anonymous in make() in JHolder`), and it has no qualified name (`qualifiedName` is `null`). A PHP anonymous class is a row with an empty `name`, because the list of PhpStorm shows no name for it. A lambda or a method reference of a Java functional interface is a row with the kind `LAMBDA` or `METHOD_REFERENCE`, and its `name` is also the text of the Go to Implementation list (for example `x -> {...} in plain() in Lambdas`); the `qualifiedName` of a `METHOD_REFERENCE` row is the method that it refers to, when the reference resolves.

**Returns**: `{ implementations: [{name, qualifiedName?, file, line, column, kind}], nextCursor?, hasMore, totalCollected, offset, pageSize, stale, warnings? }` — `warnings` (first page of a fresh search, absent when no searcher failed) names each searcher of the implementation search that threw mid-search: `Implementation searcher <Searcher> threw <Exception>; its remaining results were skipped — implementations may be incomplete. Try again later.` The list then holds the rows of the other searchers and can be incomplete. Such a failure can end by itself after some minutes. No entry comes for a failure in a search that a searcher runs inside itself, in the search for lambdas and method references, on a later page that searches again, or for a cancellation, so an absent `warnings` key does not prove a complete list. A searcher that finds the index not ready gives the error `index_not_ready`.

**Languages**: Java, Kotlin, Python, JS/TS, Go, PHP, Rust.

### ide_find_super_methods
Find IDE Go-to-Super targets for one anchor: methods/functions that override or implement a member; classes/interfaces/structs/traits and their direct supertypes; lambdas/SAMs; and overridden fields/properties/constants (plus Go interface satisfaction and Rust trait fn/const/type aliases).

**Returns**: `{ method: {name, qualifiedName?, kind, file, line, column}, hierarchy: [{name, qualifiedName?, kind, file?, line?, column?}] }`

**Languages**: Java, Kotlin, Python, JS/TS, PHP. Go returns interface methods a type satisfies. Rust returns trait fn/const/type alias the impl satisfies.

### ide_type_hierarchy
Get a depth-limited type inheritance hierarchy (supertypes and subtypes), up to `maxDepth` (default 5, max 20).

**Returns**: `{ element: {name, qualifiedName?, enclosingScope?, kind, file?, line?, column?, supertypes?}, supertypes: [{name, qualifiedName?, enclosingScope?, kind, file?, line?, column?, supertypes?}], subtypes: [{name, qualifiedName?, enclosingScope?, kind, file?, line?, column?, supertypes?}], truncated }`

`supertypes` is a tree. Each entry holds its own `supertypes`, down to `maxDepth` levels. A supertype that two branches share has its own `supertypes` in each branch. The tree holds at most 200 nodes below the root. `truncated: true` means that this limit cut the tree: the nodes after the cut show no `supertypes`, even if they have some. `subtypes` is a flat list with no node limit. Its entries have no `supertypes` and no link to their parent. Each subtype is in the list one time, also when the type hierarchy of the IDE shows it below more than one branch. A class with no name and no text in the IDE hierarchy, for example a TypeScript class expression, has the `name` `anonymous`. A class with no qualified name of its own, for example an anonymous class or a class in a function, has `qualifiedName` `null` and an `enclosingScope`, not the name of a parent element.

Provide either `className` (name or qualified name; works on every language, an ambiguous name returns `{ candidates, message }`) or `file`+`line`+`column`. **Rust:** the tool returns one level only, whatever `maxDepth` is. For a trait, `supertypes` has the supertraits from the bounds of the trait declaration (`SuperA` and `SuperB` for `trait Sub: SuperA + SuperB`), and `subtypes` has the types that implement it. A supertrait from a `where Self: Trait` clause is not in `supertypes`. For a struct or an enum, `supertypes` has the traits of its `impl <Trait> for <Type>` blocks. Like `ide_file_structure`, file mode accepts project files only.
**Languages**: Java, Kotlin, Python, JS/TS, Go, PHP, Rust.

### ide_call_hierarchy
Build call tree showing who calls a method or what a method calls. Anchor by `symbol` (name or qualified name) or by the declaration position `file`+`line`+`column`; an ambiguous `symbol` returns `{ candidates, message }`.

**Returns**: `{ element: {name, qualifiedName?, enclosingScope?, kind, file, line, column}, calls: [{name, qualifiedName?, enclosingScope?, kind, file, line, column, children?: [...]}], truncated }`

The walk stops at `maxDepth` (default 3). To continue from a node at that depth, call again at the method's declaration with the same `direction` and `scope`. A recursion stops at the first repeat: a node whose method is already on its own path from the root has `children: null`. Only the limit of 200 nodes below the root sets `truncated: true`. Then the nodes after that point show no children, even if they have some.

**Languages**: Java, Kotlin, Python, JS/TS, Go, PHP, Rust.

### ide_data_flow
Trace a value through assignments, call arguments, return values and fields. `direction: "to_here"` gives where the value at the anchor can come from, and the sources of those values in turn. `direction: "from_here"` gives where the value goes, and the method calls and field accesses on it. Anchor by `symbol` (a field, a variable or a method) or by `file`+`line`+`column` (an expression, a variable, a method parameter or a method); an ambiguous `symbol` returns `{ candidates, message }`. Java and Kotlin take a method, and it stands for its return value; Groovy and PHP take no method. With `to_here`, a Java method gives the method row alone: anchor on the returned expression instead.

**Returns**: `{ direction, root: {file, line, column, text, expression, remark?, duplicate?, truncated?, children?: [...]}, nodeCount, truncated, notes? }` — `root` is the analysed element, and each row of `children` has the same fields. `text` is the source line and the location of the row (`return d; in WW.x(String)`). `expression` is the part of the line that holds the value. `remark` explains a row: `Variable dereferenced` is a method call or a field access on the value. `duplicate: true` means that another row with the same file, line and column holds the children of the row: the first such row in breadth-first order, which can come later in the result. The flow goes on there, so the row is not an end of the flow. The Dataflow window of the IDE can show the children below another copy. `truncated: true` on a row means that its children are not computed, or only some of them are in the result (after `maxNodes` rows, default 200, at most 1000; at `maxDepth`; after 45 seconds; or when the analysis of the row failed). The note gives the advice for each limit: raise `maxNodes` (while it is below the maximum), raise or omit `maxDepth`, or call the tool at the file, line and column of the row. Such a call starts a new analysis, so its tree can differ from the children of the row. The rows are filled breadth first. The children of a row are in the order of the IDE: by position in one file, else by file name. `notes` (absent when it has no entry) give the counts of the marked rows, and say when the IDE updated its index during the analysis (then call again).

**Languages**: Java, Kotlin, Groovy and SQL in IntelliJ IDEA; PHP and SQL in PhpStorm; SQL in PyCharm, WebStorm, GoLand and RustRover. The tool description names the languages of the current IDE. A file of another language (Python, JavaScript, TypeScript, Go, Rust) gives an error. Only Java takes a `filter`.

### ide_find_symbol
Search for methods, fields, functions, and other symbols by name (IDE Go to Symbol).

**Returns**: `{ symbols: [{name, qualifiedName?, kind, file, line, column}], query, nextCursor?, hasMore, totalCollected, offset, pageSize, stale }`

### ide_file_structure
Get the IDE Structure-view outline for a source file.

**Returns**: `{ file, language, structure, truncated }` — `structure` is a two-space-indented text tree beginning with the file name; each node renders modifiers, name, optional signature, and line number. Empty or no-structure files return a plain-text success message instead. The tree holds at most 1000 nodes, read level by level: the upper levels are complete, and the limit cuts the deepest levels first. `truncated: true` means that the limit cut the tree: each node whose children the limit cut ends its line with `[children cut]` (the first line, the file name, when the limit cuts the top level). Then read the file at the line of a marked node, or, for a language that has `show` categories, pass a `show` list with fewer categories.

A name is one line: each run of white space becomes one space. A name that had a line break (source text of several lines) and is longer than 80 characters is cut at 80 characters and ends with `…`; a name with no line break stays complete, so a long signature stays whole. A JavaScript/TypeScript object literal with no text in the IDE (for example an object in an array) has the name `{}`. A signature is also one line: the white space at its two ends goes away, and then the rule of a name applies (a signature that had a line break and is longer than 80 characters is cut at 80 characters and ends with `…`; a signature with no line break stays complete).

**Go note**: defaults include `package_structure`, so output can include declarations from other files in the same package; pass an explicit `show` list that omits `package_structure` to scope to the single file.

---

## Intelligence Tools

### ide_diagnostics
Unified diagnostics from any combination of per-file IDE analysis, cached last-build errors/warnings, and open test-run results. At least one of `file`, `includeBuildErrors`, or `includeTestResults` is required. Test results come from the first open test-run tab (see `testSummary.runConfigName`).

**Returns** (fields present depend on which sources were requested): `{ problems: [{message, severity, file, line, column, endLine?, endColumn?}], intentions: [{name, description?}], problemCount, intentionCount, analysisFresh, analysisTimedOut, analysisMessage, buildErrors?, buildErrorCount?, buildWarningCount?, buildErrorsTruncated?, buildTimestamp?, testResults?, testSummary?, testResultsTruncated? }`

`analysisFresh` is `true` when the tool analyzed the current file text in this call. When it is `false`, the tool has no analysis result for the file, so an empty `problems` list does not mean a clean file. `analysisMessage` is `null` when the file result is complete; else it says which results are absent or incomplete, and why. When `analysisTimedOut` is `true`, `problems` and `problemCount` are `null` (the file is not known to be clean). `severity` values: `ERROR`, `WARNING`, `WEAK_WARNING`. `problems` holds at most 100 entries and has no truncation flag. `problemCount` is the size of that list. If it is 100, call again with `startLine`/`endLine` or `severity`, because these filters apply before the limit. For a file that is open in an IDE editor, the tool runs the highlighting of that editor again and returns its problems. For a file that is not open in an IDE editor, the tool runs a batch analysis. Then `intentions` is empty, the result has no weak warnings, and `analysisMessage` says which results need the file open in an editor (intentions, and also weak warnings unless `severity` is `errors`).

### ide_explain_symbol
Fused symbol overview in one call: declaration + signature + quick documentation + supers + implementations + usage summary. Anchor with `symbol` (name or qualified name) OR `file`+`line`+`column`; an ambiguous name returns `candidates` instead of guessing. `includeDiagnostics: true` adds problems overlapping the declaration (slower — runs a file analysis pass).

**Returns**: `{ symbol: {file, line, column, name, kind, preview, qualifiedName?, enclosingScope?}, candidates?, message?, signature?, documentation?, documentationTruncated?, supers?, implementations? (≤10), implementationsTruncated?, usageCount? (project files, counted to 200), usagesTruncated?, topUsages? (≤5), problems? (≤50), warnings?, notes? }`

Facets are capped summaries — page through `ide_find_implementations` / `ide_find_usages` for full sets. Degraded facets are named in `warnings`; a `null` facet means not applicable, not requested or failed, `[]` means searched-and-empty. If a searcher of the implementation search throws, `implementations` keeps the rows of the other searchers, and `warnings` has the entry of `ide_find_implementations` for it, with the same limits.

`usageCount` and `topUsages` come from the same search as `ide_find_usages`. For a Go, Java, JavaScript, Kotlin, PHP, Python, Rust or TypeScript member with base declarations, `usageCount` counts the same union. For a PHP method, `usageCount` also counts the usages of the methods that override or implement it. `topUsages` lists the code usages with no `match` first, then the `BASE` usages, then the `OVERRIDE` usages, then the `DYNAMIC` usages, then the `COMMENT` usages. A `topUsages` row can have `match` (`BASE`, `OVERRIDE` or `DYNAMIC`). `usageCount` and `topUsages` do not hold a usage that `ide_find_usages` leaves out; `notes` (absent when it has no entry) has the same entries as `ide_find_usages` for the base methods that the search does not search and for the usages that it leaves out, but its count is `<n> or more` when the search stopped after 200 usages. It has no entry for the string literals that hold the name of the symbol.

---

## Refactoring Tools

### ide_refactor_rename
Rename a symbol and update ALL references (semantic rename, not find-replace). Works across ALL languages. Disabled by default; enable in Settings → Tools → IdeSense.

**Returns**: `{ success, affectedFiles: [paths], changesCount, message }`

Auto-renames getters/setters, overriding methods, constructor params ↔ fields, test classes. Supports IDE undo (Ctrl+Z).

### ide_move_file
Move a file to a new directory. Language-aware reference, import, and package/namespace updates when the IDE provides a semantic move backend for that file type. Disabled by default; enable in Settings → Tools → IdeSense.

**Returns**: `{ success, affectedFiles: [paths], changesCount, message }`

Supports IDE undo (Ctrl+Z).

---

## Project Tools

### ide_index_status
Check whether the IDE is in dumb mode.

**Returns**: `{ isDumbMode }` — `true` while the IDE is indexing (most tools fail); poll until `false`. A file scan can cause `index_not_ready` even when `isDumbMode` is `false`. Without `project_path` while several projects are open: `{ isDumbMode, projects: [{name, path, isDumbMode}] }`, where the top-level value is `true` when any project is indexing.

### ide_sync_files
Force sync IDE's virtual file system with external file changes.

**Returns**: `{ syncedPaths, syncedAll, message }`

Call when files were created or modified outside the IDE and search tools miss them.

---

## Other tools

The full tool set also includes `ide_read_file`,
`ide_install_plugin`, and `ide_restart`. If a tool is missing from `tools/list`, see Tool Availability in SKILL.md.
