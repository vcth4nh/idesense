# Captured ground truth: lychee

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.

- **lychee: the `configs()` macro has no declaration.** The product adds the method `configs()`
  to `Request` with `Request::macro('configs', ...)` (`app/Providers/AppServiceProvider.php:151`).
  PhpStorm does not resolve a call of it. Go to Declaration (Ctrl+B) on `configs` at
  `app/View/Components/Webshop.php:35:48` does not move the caret (PhpStorm 2026.3, window
  observation). `def-configs-macro` gives the error "Could not resolve symbol definition". It
  is an expected-error row: it needs the two-step bless with
  `--bless-errors --tool ide_find_definition`.
- **lychee: the usages of `ConfigManager::getValueAsBool`.** `usage-getValueAsBool-page1` and
  `-page2` (`app/Repositories/ConfigManager.php:108:18`) have `totalCollected` 263: 262 code
  usages on 259 lines and 1 `DYNAMIC` text match in `docs/`. Find Usages of PhpStorm shows
  "259 usages": the window shows one entry for each line, and 3 lines have 2 usages. Both miss
  the 201 calls on the result of the `configs()` macro (for example
  `request()->configs()->getValueAsBool(...)`), because the macro has no declaration (see the
  item above). The usage in `resources/views/vueapp.blade.php` has a wrong path (#186); it is
  in the count.
- **lychee: anonymous classes.** `hier-sub-BaseApiRequest` has 198 subtypes, as the inlay
  "198 inheritors" of PhpStorm says. Two of them are anonymous classes in `tests/`, each with
  an empty `name` and the namespace with a trailing `\` as its `qualifiedName`. The Type
  Hierarchy window shows them with no name, only the file. The same as in phpunit.
- **lychee: the PHP outline shows an initializer.** `file-structure-ConfigManager.php` has the
  line `protected cache: string[] = [...] (line 25)`. The Structure window of PhpStorm shows
  `cache: string[] = [...]` too.
- **lychee: a `@property` field.** `def-size_variants-magic-property` resolves to a
  `@property` tag of the class doc comment of `app/Models/Photo.php` (line 90), with the kind
  FIELD and the `qualifiedName` `\App\Models\Photo::@$size_variants`. The name comes from the
  `QualifiedNameProvider` of PHP, the same source as the names in phpunit.
- **lychee: the data-flow rows.** Each `flow-` row was compared with the Dataflow window of
  PhpStorm 2026.3 (PS-263.7307.215) on 2026-12-19: the window showed the same rows with the same
  nesting.
  - `flow-to-Create.create-parent_album-no-tests` has `includeTests: false`. The window gives
    these 8 rows when "Include test sources" is off in the dialog of the action. With the
    default of the dialog, the window and the tool give 33 rows.
  - `flow-from-ImportDTO.root_folder-bysymbol-no-dereferences` has `showDereferences: false`. In
    the window, that is the checkbox "Show method calls and field accesses on variable being
    analyzed" of the dialog, off.
  - `flow-to-v3.sql-lychee_albums.title` is an SQL row. The IDE showed the dialect "Generic
    SQL" for the file. The flow goes from a column in the column list of an `INSERT` to the
    definition of the column, and from there to its default and to the inserted value.
- **lychee: parked rows.** Each of these rows shows an open defect (see "Parked rows" in
  `live-test/CONVENTIONS.md`).

  | Row | Issue | Defect |
  |---|---|---|
  | `explain-Album-name`, `usage-Album-bysymbol`, `hier-super-Album-byname` | #269 | the name `Album` (3 PHP classes, 2 TypeScript types) resolves to the TypeScript interface, with no candidates |
  | `hier-caller-getValueAsBool-d1` | #186 | the caller in the Blade template has the path `/vueapp.blade.php` |
