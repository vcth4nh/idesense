# Captured ground truth: openrefine

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.

- **openrefine: no link from JavaScript to Java through Rhino.** The `controller.js` files
  call Java through `Packages.com.google.refine...` of Rhino. IntelliJ does not resolve
  these names: `def-RefineServlet.registerCommand-from-js` gives the error "Could not resolve
  symbol definition", and `usage-RefineServlet.registerCommand-from-js` gives no usage. In
  IntelliJ, Go to Declaration does nothing at that position, and Find Usages says "Nothing
  found". The error row needs the two-step bless (see "Rows that pin an expected error" in
  `live-test/CONVENTIONS.md`).
- **openrefine: Java usage rows with no `warnings` entry (#175).** The Java usage rows have
  no `warnings` entry: the tool searches the method itself and does not read
  `primaryElements` of the handler. Find Usages of `Row.getCellValue` shows 45 results, and
  the tool gives 20 production and 25 test usages.
  The row `usage-StandardReconConfig.batchRecon-override-mixed` (`StandardReconConfig.java:570:24`)
  gives 10 usages. 9 usages have no `match`: they are calls on a `StandardReconConfig`
  receiver. `ReconOperation.java:309:51` has `BASE`: the call `_reconConfig.batchRecon(...)`
  is on a field of the base type `ReconConfig`. The `notes` entry names
  `ReconConfig#batchRecon` (`ReconConfig.java:119:33`). That base declaration as an anchor
  gives the same 10 usages. This row has no window observation of its own; IntelliJ IDEA
  searches the deepest super methods of a Java method (see the note on Java and Kotlin
  `find_usages` in `live-test/fixtures/_snapshots/GROUND-TRUTH.md`).
- **openrefine: the data-flow rows.** Each `flow-` row was compared with the Dataflow window of
  IntelliJ IDEA 2026.3 (IU-263.7307.200) on 2026-12-19: the window showed the same rows with the
  same nesting and the same order. `flow-to-Column.getReconStats-_reconStats` has 6 rows with
  `duplicate: true`, and the row with the filter `null` has 1. The window shows such a row with
  no children and no mark. For these anchors, the window after Expand All gives the children
  to the same copies as the tool. This is not so for each anchor. For `from_here` at the return
  value of `ReconStats.create` (`ReconStats.java`, 69:30), the window after Expand All gave the
  children of the repeated rows to other copies than the tool. Both had the same 36 rows, and
  another order of clicks gave the tree of the tool. No row pins that anchor.
