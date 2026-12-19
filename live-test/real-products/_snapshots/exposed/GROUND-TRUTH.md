# Captured ground truth: exposed

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.

- **exposed: a library item is a source file in a definition and a `.class` file in a
  hierarchy.** `ide_find_definition` into a library gives the file in the sources jar:
  `LoggerFactory.java` (`canary-def-LoggerFactory.getLogger-into-dependency`),
  `Builders.common.kt` (`def-withContext-into-kotlin-dependency`) and `UUID.java` of the JDK
  (`def-JavaUUID-via-import-alias`). `ide_type_hierarchy`, `ide_find_super_methods` and
  `ide_call_hierarchy` give the `.class` file of the same libraries, for example
  `AbstractPlatformTransactionManager.class` in `canary-hier-super-SpringTransactionManager`,
  also when the sources jar is there. The product `openrefine` shows the same (see
  `live-test/real-products/_setup/openrefine/notes.md`, "Setup").
- **exposed: files of `samples/` and `documentation-website/` are in the results.** These
  folders hold separate Gradle builds with their own settings files, and IntelliJ does not
  import them as modules. Their files are still project files under the project root. So
  `find-file-EntityClass.kt` gives `BaseEntityClass.kt` of
  `documentation-website/Writerside/snippets/`, and `find-file-CommentRepository.kt` gives a
  file of `samples/`.
- **exposed: `hier-callee-JdbcPreparedStatementImpl.executeMultiple-java` has two callees
  only.** The tool gives `execute()` and `getMoreResults(int)` of `java.sql`. The body of the
  method also reads `statement.resultSet` and `statement.updateCount` (Java getters as Kotlin
  properties), and calls constructors and `listOf`. The Callees view of IntelliJ IDEA
  2026.3 (IU-263.7307.200) shows the same two callees. For constructor callees in Kotlin, see
  the note on `hier-callee-makeDefault` in `live-test/fixtures/_snapshots/GROUND-TRUTH.md`.
- **exposed: `hier-caller-ExposedSQLException.causedByQueries-bysymbol` has `maxDepth` 1.**
  The first level has two callers, `logSQLException` and `ExposedSQLException.toString()`, as
  in the Callers view of IntelliJ IDEA. At depth 2, the callers of `toString()` are the calls
  of `toString()` on any receiver: files of the Kotlin standard library and many project
  files. That result was cut at 200 nodes, its children differed between two equal runs, a
  warm call took 43 s, and one call of a product run hit the request timeout of 60 s. The
  Callers view of IntelliJ IDEA did not load the callers of `toString()` in 38 s either. Do
  not make the row deeper.
- **exposed: `def-Select-via-typealias` goes to the type alias.** `Queries.kt:47` calls
  `Select(...)`, and `Select` is the type alias of `Table.kt:29` (`typealias Select = Slice`).
  Go to Declaration of IntelliJ IDEA lands on the name of the alias at 29:11, as the tool does.
  The `qualifiedName` `org.jetbrains.exposed.v1.core.Select` is an approved deviation: the IDE
  gives no qualified name for a Kotlin type alias (see "The qualified name of a Kotlin type
  alias" in `docs/ARCHITECTURE.md`).
- **exposed: `impls-IColumnType` has an object expression with the name `IdTable.kt`.** The
  tool gives 71 implementations: the 71 entries of Go to Implementation ("Choose
  Implementation of IColumnType (71 found)", IntelliJ IDEA IU-263.7307.200). Each name is equal
  to the left text of its entry. The object expression in `CompositeIdTable`
  (`exposed-core/src/main/kotlin/org/jetbrains/exposed/v1/core/dao/id/IdTable.kt`, line 163)
  has the name `IdTable.kt`, the kind `OBJECT` and no `qualifiedName`. The list shows it as
  `IdTable.kt` with the location "(in placeholder)".
- **exposed: `impls-Expression-paged` has 3 implementations more than the popup counts.** The
  tool gives 189 implementations, 100 on the first page: the 189 results of Go to Implementation
  in the Find tool window (IntelliJ IDEA IU-263.7307.200). The popup of the same action says
  "Choose Implementation of Expression (186 found)". It shows one row for two entries that have
  the same name, the same location and the same module. `exposed-r2dbc-tests` has two copies of
  `DefaultsTest.kt` and of `SQLServerDefaultsTest.kt`, below `javatime/` and below
  `kotlindatetime/`. So 3 pairs of object expressions have equal texts, in the functions `abs`,
  `nowExpression` and `databaseGeneratedTimestamp`. The tool keeps each row on purpose (see "Each
  implementation where the Go to Implementation popup joins rows" in `docs/ARCHITECTURE.md`).
  When the Kotlin search of the IDE fails, the IDE and the tool give a short list: 58 in place
  of 189, and "55 found" in the popup (#387).
- **exposed: the data-flow rows.** Each `flow-` row was compared with the Dataflow window of
  IntelliJ IDEA 2026.3 (IU-263.7307.200) on 2026-12-19: the window showed the same rows with the
  same nesting. The order of the children of a row was not the same in two calls of the tool
  and in two runs of the window, so these rows have the compare mode `exact`, which sorts the
  lists.
  - `flow-to-ResultRowCache.cached-columnTypes` has 8 rows with `duplicate: true`. The window
    shows such a row with no children and no mark, and after Expand All it gives the children
    to the same copies as the tool. The row also has one row in the sources of the Kotlin
    standard library (`Library.kt`, `kotlin-stdlib` 2.3.20). A library row keeps only the base
    name of its file. Without the sources jar, the result changes: run `bootstrap.sh`.
  - `from_here` at the return value of `ResultRow.columnTypesOf` (`ResultRow.kt`, 203:13) is no
    row. The window after Expand All gave the children of a repeated row to another copy than
    the tool. Both had the same 42 rows, and another order of clicks gave the tree of the tool.
