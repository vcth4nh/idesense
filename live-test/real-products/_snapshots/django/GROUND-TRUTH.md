# Captured ground truth: django

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.
The window observations are from PyCharm 2026.3.0.1 (PY-263.7307.329) on 2026-11-22.

- **django: no target for `objects` of a model.** `def-objects-dynamic-manager`
  (`tests/basic/tests.py:54:34`, `Article.objects`) gives the error "Could not resolve symbol
  definition". In PyCharm, Go to Declaration does nothing at that position, and the inspection
  says "Unresolved attribute reference `objects` for class `Article`". The log of that PyCharm
  lists the plugin `JetBrains Ultimate` (`com.intellij.modules.ultimate`) as disabled. The error
  row needs the two-step bless (see "Rows that pin an expected error" in
  `live-test/CONVENTIONS.md`).
- **django: no scope for Python subtypes.** `hier-sub-BaseCache-production-scope` gives the
  same 12 subtypes as a call with no scope, the classes in `tests/cache/` too.
  `PySubTypesHierarchyTreeStructure.buildChildren` calls
  `PyClassInheritorsSearch.search(PyClass, boolean)`, which takes no scope, and
  `HierarchyTreeStructure.getChildElements` adds no filter after `buildChildren` (bytecode of
  `intellij.python.community.impl.jar` and `intellij.platform.lang.impl.jar`, build 263.7307.329).
  The beets note on Python subtypes gives the same for build 262.8665.
- **django: two callees `str.format` of `duration_string`.** `hier-callee-duration_string-d1`
  gives 3 callees: `_get_duration_components` and two `str.format(self, *args, **kwargs)`, one
  for each overload of the stub that the three calls resolve to (`builtins.pyi` lines 524 and
  526; the snapshot keeps no line of a library file, so the two items are equal). The Hierarchy
  window (callee view) shows the same 3 rows, each `str.format` row with "(3 usages)".
- **django: test modules have no `tests.` prefix.** A qualified name in a test module starts at
  the module below `tests`, for example `cache.closeable_cache.CacheClass`. The cause is the
  test root `tests` of the project model (see "Setup" in
  [notes.md](../../_setup/django/notes.md)). The test runner of Django puts `tests` on
  `sys.path` in the same way.
- **django: no usage of `reset_cache`.** `usage-reset_cache-empty` gives 0 usages. The function
  is a signal receiver (`@receiver(setting_changed)` in
  `django/utils/translation/trans_real.py`), and no file names it.
- **django: `self` in the structure of `Operation` differs between IDE sessions.** The outline
  of `django/db/migrations/operations/base.py` lists `self (line 52)` under `Operation` in some
  PyCharm sessions and not in others. Line 52 is `self = object.__new__(cls)` in `__new__`. On
  the fleet: not in 2 sessions, in 2 sessions; the result stays the same inside one session. In
  a PyCharm with a window and plugin 2.1.1-dev.23 (3 sessions, 8 looks), the Structure window
  and `ide_file_structure` agreed at each look: `self` in sessions 1 and 2, no `self` in session
  3. The tool passes the structure model of the IDE, and `PyStructureViewElement` takes the
  attributes from `PyClass.getInstanceAttributes()` (bytecode of
  `intellij.python.community.impl.jar`, build 263.7307.329). The row
  `file-structure-operations.base.py` is not in the input files for this reason.
- **django: classes declared in a function (#176).** Such a class has `qualifiedName` null.
  `impls-Field` and `hier-sub-Field` give 122 classes, 16 of them declared in a test method.
  `hier-sub-BaseCommand-production-scope` gives 87, with 20. `find-class-Node` gives 8, with 2,
  and `find-class-QuSe-fuzzy` gives 28, with 2. The type hierarchy rows give the
  `enclosingScope` of such a class, for example `["SchemaEditorTests",
  "test_effective_default_callable"]`. `ide_find_class` and `ide_find_implementations` give no
  `enclosingScope`.
- **django: two rows with several targets.** `def-jQuery-into-vendored-js` gives the 2
  declarations of `jQuery` that the popup "Choose Declaration" lists (#178).
  `def-DEBUG-via-lazy-settings` (`settings.DEBUG`, `django/conf/urls/static.py` 23:23) gives 4
  targets: PyCharm has only results by name for this attribute, and the popup lists the same 4
  in the same order: the constant `DEBUG` of two selenium modules in `.venv`, and
  `re.RegexFlag.DEBUG` in the standard library and in the typeshed. None is the setting in
  `django/conf/global_settings.py`. The owner of the repository decided that the tool lists the
  targets by name as the popup does (#322). The popups are from a throwaway PyCharm 2026.3.0.1
  with no Django plugin; the IDE of the product runs has that plugin and gives the same lists.
- **django: parked rows.** `usage-get_valid_filename` is parked with #186: the usage in the doctest of
  `django/utils/text.py:271` comes with the path `/text.py` and line 1, and the snapshot form
  would keep only `text.py`.
