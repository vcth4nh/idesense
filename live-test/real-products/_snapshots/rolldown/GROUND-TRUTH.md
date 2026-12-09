# Captured ground truth: rolldown

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.

- **rolldown: 57 implementations of the trait `Plugin`, where a popup says 53.**
  `impls-Plugin-trait` gives 57 `impl` blocks. The Code Vision hint of RustRover on the trait
  says "57 implementations". The popup "Choose Implementation of Plugin" says "53 found": it
  shows one row for each text of the form "name (in file name[line])". The 57 blocks have 53
  different texts. Three texts come from more than one block, each in test files named `mod.rs`
  at the same line: `TestPlugin` (2 blocks, line 10), `Test` (2 blocks, line 11) and
  `EmitChunkPlugin` (3 blocks, line 17). The popup shows one row
  `EmitChunkPlugin (in mod.rs[16])` for the 3 blocks.
- **rolldown: `explain-Plugin-rust-qualified-name` resolves the printed qualified name of the
  trait.** The printed `qualifiedName` of the trait, `rolldown_plugin::plugin::Plugin`,
  resolves to the trait `Plugin` (`crates/rolldown_plugin/src/plugin.rs`, line 32). Each of its
  10 `implementations` is a row of `impls-Plugin-trait`.
- **rolldown: items that a macro call makes (#188, #190).** `find-class-ModuleIdx-macro` gives
  the struct `ModuleIdx` that `oxc_index::define_index_type!` makes, at
  `crates/rolldown_common/src/ecmascript/module_idx.rs:3:16`, the name in the macro call. Go to
  Class of RustRover lists it and opens the same position. `def-ModuleIdx-via-reexport-macro`
  gives the same struct. `def-HookUsage-generated` gives the struct `HookUsage` that `bitflags!`
  makes (`crates/rolldown_plugin/src/generated/hook_usage.rs:7:14`), and
  `def-HookUsage.Transform-bitflags` its constant `Transform` (line 12, column 11, kind
  `CONSTANT`). The Structure tool window shows `HookUsage` as a struct.
  `file-structure-hook_usage.rs-generated` gives `pub HookUsage (line 7)` and `null: () (line
  5)`. The Structure tool window and the File Structure popup show the same two nodes.
- **rolldown: the outline nodes of a macro call.** In the Structure tool window of RustRover
  2026.3.1 (RR-263.7307.313, default view options, "Show Items from Macro Expansions" on), the
  nodes of a macro call have the same order as in the tool. For the two `bitflags!` calls of
  `crates/rolldown/src/module_finalizers/mod.rs` (lines 59 and 73), the window shows
  `TraverseState`, `null: ()`, `FinalizedExprProcessHint` and `null: ()` between the variant
  `Computed` and the enum `KeepNameId`, as `file-structure-module_finalizers-mod.rs-large` does.
  The window shows `pub` as an open lock icon. Return or a double-click on one of these four
  nodes does not move the caret. The tool gives the line of the name in the macro call (line 61
  for `TraverseState`) or the line of the macro call (line 59 for `null: ()`).
- **rolldown: `find-symbol-new-paged` has 13 methods that a macro call makes.** 13 of its 166
  symbols are `new` methods that `oxc_index::define_index_type!` makes. Each one is at the start
  of its macro call, for example `ModuleIdx::new` at `module_idx.rs:1:1`. Go to Symbol of
  RustRover with `new` (scope Project Files) lists this method as `new in <name>.rs`, a file of
  the macro expansions, and Enter opens `module_idx.rs` at 1:1.
- **rolldown: parked rows.** Each of these rows shows an open defect (see "Parked rows" in
  `live-test/CONVENTIONS.md`).

  | Row | Issue | Defect |
  |---|---|---|
  | `explain-Plugin-ambiguous`, `usage-Chunk-bysymbol` | #269 | a name that a Rust item and a TypeScript declaration share resolves to the TypeScript declaration with no `candidates` (`Plugin`: an interface and a trait; `Chunk`: a type alias and 3 structs) |

  `explain-Plugin-ambiguous` also shows #274: the first call in an IDE session gives the
  `signature` `export interface Plugin<A> extends OutputPlugin, Partial`, and each later call
  gives `interface Plugin<A = any>`. A row has one park number, so the row has #269.
