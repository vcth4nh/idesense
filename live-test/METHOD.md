# Method of the live tests

This file gives the method of the four instruments of `live-test/`: what each one measures, where
its truth comes from, and what a result can claim. The table of the instruments is in "The four
instruments" in [README.md](README.md). The commands and the file formats are in the README of
each instrument.

## 1. Two kinds of truth

- **Snapshot.** The blessed output of a tool: a bless (the option `--bless` of the suites) writes
  the output of a run as the expected result of a row. Before the bless, a person or an agent
  checks the output against the IDE. Its rule is "mirror the IDE" (the rule "Mimic the IDE" in the root
  [AGENTS.md](../AGENTS.md)). The fixture suite and the product suite use snapshots.
- **Key.** An answer that no IDE and no plugin made. It comes from the Go compiler library, from
  a Python scan, from reflection in the interpreter of the product or from a run-time trace. A key
  of the wide set comes from a maker: an agent that derives the key of one question one time. No
  tracked program makes such a key again (section 3.5).
  Each key source has a proof by a second method (section 3; for the wide set, section 3.5 tells
  where the second method is no run of the real code). The audit and the agent batch use keys.

A snapshot shows each change of the output: a field, an error text, a page limit. It cannot show
an error that the IDE and the tool share. A key shows such an error, but it covers only the lines
of an answer: it cannot show a changed field or a changed error text. So the instruments stay
separate. They use the same products and the same product table,
`real-products/products.json`.

## 2. The suites

- **A row** is one tool call (a line of `inputs/<tool>.jsonl`) and its blessed result (a line of
  `expected/<tool>.jsonl`). A run passes when the result of each row equals its expected row.
- **The fixture suite** runs the rows on small projects whose files were written for the probes,
  one project for each language. **The product suite** runs the rows on real products at a pinned
  release.
- **The bless rule** decides when an output becomes the expected result: see "Bless" in
  [AGENTS.md](AGENTS.md#bless).
- **Compare modes.** A product row compares the whole result, the result in its order, or only
  the counts of a cut result: see "Compare modes" in
  [CONVENTIONS.md](CONVENTIONS.md#compare-modes).
- **Canary rows** pin the project model of a product. When one differs, the other rows of the
  product do not run (see "Canary rows" in [CONVENTIONS.md](CONVENTIONS.md#canary-rows)).

**Limit.** An error that the IDE and the tool share passes: the bless made it the expected
result. The keys of the audit and of the agent batch exist for this reason.

## 3. The keys

Rule: a key never comes from the plugin or from an IDE. Each key source has a proof, and the proof
uses a second method. The commands are in [keygen/README.md](keygen/README.md). A proof with no
tracked command is made by hand when the key is made.

| Key | Source | Proof |
|---|---|---|
| Go symbols: uses, families, implementers | The name resolution of the Go compiler library (`go/types`), one load for each build configuration (Linux, Windows, macOS), test code included | `gokeys accept` renames the key lines of each chosen record (`-ids` or `-sample`) in a copy of the tree, and each configuration must type-check. A unit test (`TestAcceptFailsWhenOneRequiredSiteIsAbsent`) shows that the check fails when one line is absent. |
| Python uses | A token scan, only for a function or a method whose name has one definition and no other meaning in the tree (the unique-name rules of `pykeys unique`) | A second scan with a different method, and a run-time trace of the test suite, give the same lines. Made by hand when the key was made; no tracked command. |
| Python subclasses | Reflection in the interpreter of the product | Two runs give equal files. Made by hand when the key was made; no tracked command. |
| Planted trees | A copy of a tree in which 4 methods with unique names, on 4 unrelated types, get one shared name. The key is the state before the rename. | Go: the key equals the compiler key of the planted tree. Python: the test suite gives the result of the base tree, and the call sites that a run-time trace logs are compared with the key. Both made by hand when the key was made; no tracked command. `plant make` checks only the rename. |
| Go callers | `gokeys calls`: each use of a function declaration, with the declaration that holds it and whether it is a call | `gokeys calls -check`: the static calls of the SSA form of the program (`go/ssa`) must give the same pairs of caller and callee in each configuration. |
| Python callers | `callkeys pycalls`: the uses of the unique-name keys, with the outermost `def` that holds each use (from the syntax tree) | `callkeys tracecheck`: each call site that a trace of the test suite logs for the target and for its direct callers must be in a function of the key. |
| Go callers through an interface value | `callkeys dynmake`: the static callers, and the callers that a run-time trace of the test suite logs (`gokeys trace` makes a copy of the tree in which each target logs its call stack; no line of a file moves) | Each traced caller must be a static caller, or it must hold a call site of an interface method that the target implements. A target that breaks this rule gets no key. |
| Go call traces | `gokeys graph`: the call graph of the Linux build from the Go compiler library (`go/types`), with the calls through an embedded field and the calls through an interface of the tree. `tracekeys make` makes the trace key of a target from it. | Three proofs (section 3.4): `gokeys graph -check` compares the graph with the SSA form of the same build; each call that a run-time trace of the test suite logs into a function of the key must be a step of the graph or no step by the rule (for a key of the complete form, a step of the graph must also be a step of the key), and a reader checks the listed lines of the verdicts `key-line`, `package-level` and `dynamic` in the source (section 3.4); for four targets, a second, independent derivation of the keys gives the same lines (section 3.4). |
| Wide set: the lines of one question | A maker (an agent) derives the key of one question one time, with a program of its own on a copy of the tree at the pin (section 3.5) | A second, independent method (a run of the real code for most keys; section 3.5 tells the other cases), a check of the tracked form (`qfiles check`), a blind answer and a referee (section 3.5). No tracked command makes the second method, the blind answers or the verdicts of the referees again. |

A planted tree exists because a Python method with a common name has no key that a scan can prove.
The plant makes a common name whose key is known. In such a tree a text search finds the uses of
all four methods, and only the key knows which use belongs to which method.

### 3.1 Line classes

Each line of a key has one class:

- `required`: an exact answer has the line.
- `forbidden`: an exact answer does not have the line (for example a line with the same name that
  is a different symbol).
- `dnc` (the name in a tracked key of `bench/keys/` is `not_counted`): the key does not decide
  if an answer has the line, and the score does not count it.
  Examples: the declaration of the symbol itself, a comment, a use that a rename can change and
  need not change.

An answer line that the key does not hold is a false line, as a `forbidden` line is.

### 3.2 Caller keys are exact keys

A caller key holds the functions that call the target (level 1) and the functions that call these
callers (level 2). A target gets a key only when each call in the chain is certain:

- each use of the target, and of each level-1 caller, is a call inside a function;
- none of these functions is used as a value, implements an interface method (Go), or has another
  open cause of `callkeys make` (the module text of
  [`keygen/callkeys.py`](keygen/callkeys.py) lists them).

So such a caller key has no chain through an interface value, a function value or a call by a
computed name.

A call inside a function literal, a lambda or a nested function counts for the outermost function
declaration that holds it. The text of the question says so, and the caller audit maps a node of
the IDE to that function in the same way.

### 3.3 Caller keys through an interface value

A Go method that implements an interface method can get a call through an interface value. No
compiler fact names the callers. The key of such a method has three classes of callers:

- `required`: a function with a call that the compiler resolves to the method, and a function that
  the run-time trace shows as the direct caller of the method;
- `dnc`: a function with a call site of an interface method that the method implements, when no
  trace proves the call, and a function of the tree that reaches the method only through library
  code;
- each other function is a false line.

The trace is a lower limit: it proves only the calls that the test suite makes. So the questions
take methods with few callers that are not decided. The question asks for one level of callers.

The traced calls can change from run to run: the timing of the tests and the state that the tests
of the product keep can change which calls a run makes. So the `proof` of a caller can change, and
a caller with the proof `trace` only can come or go. A second run does not always give a key file
that is equal byte for byte. The repeat check of "Caller keys through an interface value" in
[keygen/README.md](keygen/README.md#caller-keys-through-an-interface-value) says which difference
changes an answer.

### 3.4 Trace keys

A trace key holds each call step on each way to a target function, at any depth. A key has one
of two forms. The complete form holds each step on each way to the target. The start-set form
starts from each method that implements one interface method, and holds each step on a way from
one of these methods to the target.

The rule of a call step for Go:

1. A call counts for the function or method that the Go compiler selects. A method that a struct
   gets from an embedded struct is the method of the embedded struct.
2. A call of a method of an interface that the repository declares counts for the method of each
   type of the repository that implements the interface (no type of a test file).
3. A call of a function value, and a call of a method of an interface that a library declares,
   count for nothing.
4. A function literal is a part of the function that holds it. A call after `go` or `defer`
   counts.
5. A call outside a function body is no step. A line that names a function and does not call it
   is no step. A declaration line is no step.
6. Conditions do not count: a call that the code holds is a step, also when no run can take it.
7. Only the build for Linux (amd64) counts, and no file whose name ends with `_test.go`.
8. A call inside the target itself is no step. A way ends where it enters the target: the key
   does not follow the calls that the target makes, also a call of the target to itself.

The graph has two limits that the rule does not name:

- A generic type is no implementer. A call of an interface method gives no step to a method of a
  generic type.
- A call of an interface method through a type that mentions a type parameter is no step, for
  example a call on a value of a type parameter.

The output of `gokeys graph` counts both. For a product with such code, the eight rules are not
complete. A text that states the rule of a call step for that product must also name these two
limits.

So the key tells which code can call the target by the types. It does not tell which code ran in
a test.

**The required lines.** The key has one required line for each step: the line that holds the name
of the called function in the call expression. A line with two steps counts one time, for example
a call through an interface with two implementations on a way. The key record keeps each step with
its caller, its callee and its kind. A step has one of three kinds: `direct` (a direct call),
`embedded` (a call of a method that comes from an embedded field) and `iface` (a call through an
interface of the repository). The record also marks a step that is in a function literal. A call
that gives no step (the kind `other` of the graph) is not in a record.

**The `dnc` lines.** The key does not count these lines: the declaration line of the target and
of each function on a way, a line that uses such a function as a value, and a call of such a
function outside a function body, in a test file, or in a file that the Linux build does not
compile. A step line wins over a `dnc` line.

**The three proofs.**

- `gokeys graph -check` compares the graph with the SSA form of the same build (`go/ssa`). The
  SSA form must give the same pairs of a call line and a callee. Equal pairs prove the call lines,
  the static callees and the interface of each call of an interface method. They do not prove the
  implementers of that interface: both sides take them from one type list, the types that can
  implement an interface. The types that the SSA form converts to an interface value are a second
  source of the implementers. Such a type must be in the type list when it is a type of the
  module, implements an interface of the interface table of the graph that has a method, and is no
  instance of a generic type. (The interface table is a part of `graph.jsonl`: one row for each
  method of each named interface of the module, with the implementing types and the method that
  each type selects. See "The key files" in [keygen/README.md](keygen/README.md).) Each method of
  the graph that a converted type selects for a method
  of a module interface must be in the interface table. A method that only an instance of a
  generic type selects is counted apart and gives no failure, because the graph gives a generic
  type no step. This part does not see a type that the code converts to an interface only in a
  generic function. The check fails for a pair on one side only, for a call with a step and no
  position (for example the call of the function of a range-over-func loop, which the rule does
  not decide), for a module type outside the type list, and for a selected method that the table
  lacks.
- A run-time trace of the test suite: each call that the trace logs into a function of the key
  must be a step of the graph, or a call that is no step by the rule. For a key of the complete
  form, a call that is a step of the graph must also be a step of the key. For a call that the
  graph has only on another line of the same caller, the caller must be the target or a function
  of the key. For a key of the start-set form, a correct call can come from a function outside the
  key, so the graph judges the call. A reader checks three kinds of listed lines in the source: a
  call that the graph has only on another line of the same caller (verdict `key-line`; a deferred
  call that a return runs gives such a line), a call from a line of the tree in no function of the
  graph, which must be in a package-level declaration (verdict `package-level`), and a call from a
  line with a call that gives no step, which must be that call (verdict `dynamic`): a call of a
  function value, of a method of a library interface, or of an
  interface method through a type that mentions a type parameter (for example on a value of a type
  parameter). The first frame of a call after `go` (`go T()`) and of a deferred call that a panic
  runs is in the Go runtime, so the check does not judge such a call. A step that no test takes
  stays in the key, so this check works in one direction only.
- By hand, when the key was made: the keys of four targets existed from an earlier, separate
  program that shared no code with `gokeys graph`, and agents that got only the question and the
  source had derived the same lines for each of the four. The trace records of these targets give
  the same required lines and the same lines that do not count. The README names the four targets
  ([keygen/README.md](keygen/README.md), "The key files"). For a new product, a maintainer takes
  two targets of each form and derives their keys in a second, independent way.

### 3.5 Keys of the wide set: a closed case by hand

A key of the wide set (section 5.1) is a closed case: it gives the answer of one question, and no
tracked program makes it again. The kind `trace` of the wide set is a question of an agent with a
key of this section, not a trace key of section 3.4.

**The truth of a key** is the real behaviour of the language, its run time, the libraries and the
configuration of the checkout. The conventions (section 5.1) tell how to read it. It is not a
private rule of the maker.

**The line classes.** Such a key uses the classes of section 3.1 in this way:

- `required`: a line that is in the answer for certain, by the real behaviour.
- `forbidden`: a near miss that is wrong for certain, never a line that a careful reader can
  defend.
- `not_counted`: a line that the text and the conventions do not decide.

A key has at most one quarter as many `not_counted` lines as `required` lines. Two keys have more.
Java `wrapper` has 14 `not_counted` lines and 53 `required` lines: 13 of its 14 `not_counted`
lines are code that runs only to load a class. The conventions decide that such code does not
count, and the key does not make such a line a false line of an answer. TypeScript `config`
(`backstage-config-mcp.tools`) has 4 `not_counted` lines and 13 `required` lines: each of the 4
lines runs for each call of a tool, and its chain says that the task has two readings for it.
The size rule: a key has 10 to 80 required lines in 3 files or more, and fewer
lines or files only where the kind cannot give more on the product. Seven keys are below the rule
(see the weak points below). Each line of the three lists has a chain (the field `chains`): a
short text that says why the line has its class.

**The proof.** Each key comes from these six steps:

1. A maker (an agent) picks the target and writes the task. It derives the key with a program on
   a copy of the tree at the pin.
2. A second, independent method checks the key. In most cases it is a run-time witness: a run of
   the real code that records the lines that it reaches. A witness must not reach the network. In
   the other cases it is a second program, a raw-text scan or a run of another release of the
   product (see the weak points below). For some keys it saw only a part of the required lines.
   `source` of the key names both methods and the count of required lines that the second method
   saw.
3. `qfiles check` checks the tracked form of each question and each key (the module text of
   [`bench/wide.py`](bench/wide.py)).
4. A blind answer: an agent gets only the text and the tree, with a shell. Its model is the model
   that the plans of the wide set name. For a new or changed text, the blind answer is one run of
   arm `C` (section 6.1). A question that replaces another question has three such runs (section
   5.6). The first blind answers of the other 59 questions are no records of the harness: agents
   outside the harness made them. Those agents had the text, a copy of the tree, a shell and the
   toolchains of the languages (for example Go, Python, a JDK, Node, PHP and Rust with cargo). They could not
   build the whole product or install all its dependencies. A run of arm `C` in an image can do
   more.
5. A referee (an agent of a maintainer) decides each line where the blind answer and the key
   differ: an error of the agent, an error of the key, or open. The referee reads the source. The
   key and the notes of the maker are evidence, not authority.
6. An open line goes back to the maker. A rule in the task text never repairs an unclear case. The
   line becomes `not_counted`, or the task gets a plainer text, or the target changes, or the
   conventions change for all questions. A changed text gets a new blind answer (step 4).

The blind answer and the referee are other agents than the maker. They can find an error that the
derivation of the key and the second method share, because one maker made both.

**The known weak points of the proof.**

- The maker, the blind solver and the referee are models of one provider. They can share an
  error.
- One model made each blind answer: the model that the plans of the wide set name. The set is fitted
  to this one model. Each line that its blind answers left open is resolved in the set (step 6):
  by a plainer task text, a new target, new sentences of the conventions, or more `not_counted`
  lines. An open line of another model shows only in the review of a batch (section 6.1). This model is also the model of arm
  `C` in each plan of the wide set. So the control level of this model does not carry over to
  another model: it can be too low or too high for that model.
- Rust has no compiler proof on the real code. The Rust product of the set is ruff, and its pin in
  the product table (`real-products/products.json`) is 0.16.3. The second method of a Rust key is
  a raw-text scan with no parser (the kinds `origins`, `overrides` and `writers`), or a run of the
  released ruff 0.16.0, as a command or as a language server (the five other kinds). So such a run
  shows the behaviour of another release than the pin. Two of these runs show an effect and not a
  line, and the maker ties the effect to the lines (Rust `dispatch` and Rust `wrapper`).
- The second method of seven keys saw only a part of the required lines (`source` gives each
  count). For example, the 4 required lines of `ty_server` in the Rust `taint` key have no second
  method.
- Seven keys are below the size rule. Six keys have 4 to 9 required lines: TypeScript
  `overrides`, `origins` and `taint`, Kotlin `taint` (`jitsi-videobridge-taint-export-source-names`),
  Rust `taint` and JavaScript `origins`. The lines of TypeScript `taint` are in 2 files. Go
  `config` has 14 required lines in 1 file. A small key gives a coarse score.
- Some required lines count only by the convention "A thing counts when the code permits it", and
  no real run reaches them. Some PHP witnesses run the real framework with a fake database.

## 4. The audit

The audit asks: what do the tools of the plugin answer for each symbol of a key file, with no
agent? It calls the tools on a benchmark IDE that has the tree open, and compares each answer with
the key. [audit/README.md](audit/README.md) has the commands. `audit/audits.json` lists the audits
of a full run.

| Kind | Tools | The answer lines |
|---|---|---|
| `symbols` | `ide_find_usages` at the declaration, all pages | the usage lines, against the usages view of the key (below) |
| | `ide_find_implementations` at an interface or a class | the declaration lines of the implementers |
| | `ide_find_definition` at up to 5 required sites | correct when a line of the result list in the tree is a declaration line of the family; each other line of the list in the tree is a false line |
| `callers` | `ide_call_hierarchy`, callers, depth 2 | each node mapped to the outermost function that holds its line |
| `dyn` | `ide_call_hierarchy`, depth 1, and `ide_find_usages` | each node or row as the outermost function that holds its line |

**The usages view.** A key line of a symbols key has the meaning of a rename: each use of each
member of the family is `required`. Find Usages lists the uses of the symbol itself and, for a
method, the uses of the interface methods that it implements. So the usages view counts a required
line of another relation (a subtype, a sibling, an embedded field) as `dnc`, and the audit counts
these lines apart.

**Marks.** A usage row can have the field `match`: `BASE` (the row refers to a base declaration)
or `DYNAMIC` (only the name matches). An answer line whose rows all have `match` is marked. A
marked line that the key does not hold is no false line: the audit lists it apart (`marked`), and
it is in no precision.

**The verdict.** One disagreement line holds one symbol and one tool: the missed lines, the false
lines, the marked false lines and the error texts. A tool error is a disagreement, as a missed line
is. The accepted list of a product (`audit/accepted/<product>.jsonl`) holds the disagreements that
a maintainer accepts. Each accepted line names a cause of `audit/accepted/causes.json`: a known
reason, for example a behaviour that the IDE shows too, or an open defect with its issue. The
owner of the repository permits each cause. Then for each audit:

- `fail`: the audit found a line that the accepted list does not hold. A changed line is a new
  line.
- `wait`: no new line, but an accepted line that stays has no cause, or its cause has no
  permission, or an accepted line is of a symbol that the audit did not ask about (`not audited`,
  for example a symbol that a sample run did not pick).
- `pass`: each found line is on the list with a permitted cause, and the audit asked about each
  symbol of the list.

An accepted line of a symbol that the audit asked about, and that the audit no longer finds, is
reported as `gone`, and it does not change the result. The total of a full run is `fail` when an
audit fails, else `wait` when an audit waits, else `pass`. The verdict needs no earlier build: it
compares one build with the keys and the list.

When the IDE is not in smart mode at the start, the audit waits for it. When the IDE is not ready
for a call during a `symbols` audit, that audit gets `wait`, not `fail`: run it again. When the
server version differs between the start and the end of an audit, the audit gives no verdict:
another build ran in between.

**Limit.** The audit sees only the lines of an answer. A changed field, a changed note or a
changed error text that keeps the lines passes. The suites see these changes.

## 5. The agent batch

The batch asks: does a coding agent give a more correct answer about code when it has the tools
of the plugin? It runs the same agent on the same question with the tools and without them, and it
scores each answer against a key. [bench/README.md](bench/README.md) has the commands.

### 5.1 Questions

Each question is a closed list question about the tree of a product at its pin. The agent answers
with the JSON object `{"sites": ["<path>:<line>", ...]}`. The questions form two sets: the first
set and the wide set.

A plan (`bench/plans/<name>.json`) names the questions, the arms, the models and the runs of each
cell of a batch. It has a `rule` sentence of its own, which says how the questions of the plan
were chosen (it is not the `pick.rule` of a key). Each tracked plan names the questions of one set
(the plan table of [bench/README.md](bench/README.md)).

**The first set.** Each question is about one symbol of a tree of the product caddy (Go) or beets
(Python). Its family says what it asks for:

| Family | The answer lines |
|---|---|
| `refs` | Each line that calls or names the symbol |
| `impls` | The declaration line of each type that implements the interface, or of each subclass |
| `rename` | Each line that a rename of the method must change |
| `callers` | The declaration line of each function that calls the function, and of each function that calls one of these callers |
| `dyncallers` | The declaration line of each function that calls the method, directly or through an interface value |

The set makers of [`bench/sets.py`](bench/sets.py) chose the questions by fixed rules and a seed.
A question has a `hard`, `random` or `control` pick, and the key holds the rule of its pick
(`pick.rule`). A hard pick has a class, and its rule is written
before the first run. A random pick and a control pick are seeded choices among the records that
fit a size condition, and the rule gives the seed and the number of candidates. Examples of classes: types that get a method from an embedded type, many
lines with the same name, lines in a file that the build of the machine does not compile, a planted
name, a long list, a call inside a function literal, a property.

**The wide set.** It has one product for each of eight languages: the products of
[`bench/products.json`](bench/products.json) other than caddy and beets. It has 64 questions, 8 for
each language, but not one for each language and each kind (see "The count of each kind" below).
The kind is the field `family` of the key:

| Kind | The subject of the question |
|---|---|
| `trace` | What can run: each function or method that one call can reach, directly or through other calls, at any depth. The call is a call of one method on an object of exactly one type. So the type decides which methods run: its own methods, the methods that it inherits, or the nearest means of the language (for example the default methods of a Rust trait). |
| `overrides` | Which implementation runs: one method name that many types define, and the objects that one place of the program handles. The code (a registration, a construction, a default) gives the types. |
| `writers` | Where a field gets its value: one field or property of one type and its subtypes. A field with the same name in another type is the near miss. |
| `origins` | Where a value comes from (a backward data flow): one parameter or field, backward through calls, fields, containers and defaults, as far as the code goes. |
| `wrapper` | A function value: a call or a value that passes through a function that the code passes on or keeps and calls later (a closure, a callback, a decorator, a function in a field). |
| `dispatch` | A target that the code selects at run time: a name in a string, an entry of a table of functions, a registry that other code fills, or reflection with a name from a finite set. |
| `taint` | A forward data flow from an input: the calls that its value reaches, through at least one store that outlives a function call and at least three variables or fields. |
| `config` | Code that a configuration names: code that runs, or that the application selects, because a file that is no program code or a declarative table of the framework names it. The agent must read the configuration. |

In `wrapper` the code passes on or keeps a function value; in `dispatch` a name or a key selects
the target from a table.

**The count of each kind.** `trace` has 5 questions, `overrides` 7, `origins` 9 and `taint` 11.
`writers`, `wrapper`, `dispatch` and `config` have 8 each. Of the eight languages, only Java, Kotlin
and PHP have a data-flow analysis in their IDEs, which the plugin gives as the tool
`ide_data_flow`. So in spring-framework (Java), jitsi-videobridge (Kotlin) and lychee (PHP), five
questions of the kinds `origins` and `taint` replace five questions that arm `C` answered with a
mean F1 of 0.96 or more over the nine runs of the batches `wide-dev-20261202`, `wide-dev-20261209`
and `wide-skill-20261209` (`bench/ledger/`): there, a plugin arm had almost no room for a gain
(section 8). Thus spring-framework and lychee have no `trace` question, and
jitsi-videobridge has no `trace` and no `overrides` question. A batch before this replacement and
a batch after it do not compare for the replaced questions and the new questions (section 6).

A question text of the wide set has five paragraphs: the first sentence, the task, the conventions
paragraph, one answer sentence and the answer format. The first sentence names the root of the
checkout and the product, and it tells the agent to work only with this checkout (`HEAD` in
[`bench/sets.py`](bench/sets.py)). An example is
[`bench/questions/vitess-trace-utf8mb4-0900-ai-ci.collate.md`](bench/questions/vitess-trace-utf8mb4-0900-ai-ci.collate.md).
The task asks for one list, in plain sentences, with at most `MAX_TASK_WORDS` words
(`bench/wide.py`). The task names no mechanism: no word says that a configuration file, a name in
a string, a table, a registry, reflection, an override, a closure, a callback, a store or a cache
is on the way. It names a file or a line only for a subject with no other unique name. It has no
rule for a particular construct, no count, no hint of the answer and no source text. One task
gives the names of the methods of its answer: Rust `dispatch` asks for the methods named `render`
or `emit`, because without these names its answer set is open.

**The test of the task.** A reader of the task cannot tell from the text which analysis the
question needs. A text search for the names of the task must miss required lines or give
forbidden lines. So must a plain Find Usages or call hierarchy of the named subject. The key
records the mechanism that the text does not name (`hidden`). It also records what the maker
expects a text search, Find Usages and a call hierarchy to give (`naive`). No maker called an
IDE: `naive` is a prediction, not an observation.

**The conventions.** The conventions paragraph is the same in each question of the wide set: its
rules say what counts as a part of the answer and how to read the task. An answer sentence says
which line the answer gives for each thing of the list. The paragraph and the answer sentences are
the file [`bench/wide-conventions.txt`](bench/wide-conventions.txt), with a version. `qfiles check`
checks each question against this file, word for word, and the field `conventions` of each key
against its version.

A maker chose each target by hand (section 3.5): `pick.sample` of the key is `hand`, and
`pick.rule` says in one sentence what makes the question hard.

### 5.2 Arms

| Arm | Content |
|---|---|
| `C` | No MCP server (the control) |
| `P` | The MCP server of the IDE of the product, through the filter proxy, with no hint |
| `PS` | `P`, plus an aid that the plugin can install: the skill or the rule file |
| `PF` | `P`, plus one sentence in the task that tells the agent to use the IDE tools |
| Test arms | `PF`, plus one change: a note in a tool result (`PFN`, `PFI`), more rows in a usage result (`PFR`, `PFL`), one more sentence in the task (`PFG`, `PFS`), the skill of the plugin in the tree (`PFK`, the aid `skill` of `PS`) |

The variants of `P`, `PS` and `PF` change the server instructions (`instructions`, `guide`) or
turn off the tool search of the agent (`no-tool-search`). The module text of
[`bench/runner.py`](bench/runner.py) gives each arm and each variant exactly. A test arm measures
the effect of a possible plugin change before the plugin changes.

`PF` against `C` measures the value of the tools when the agent uses them. `P` against `C`
measures the plugin as a user gets it, and that result depends on whether the agent calls the
tools at all.

### 5.3 One run

The harness tells the agent nothing about the run, because each such fact can change a result.
Apart from the content of its arm (section 5.2), the agent gets only the task and the tree.

- **Isolation.** One container, one question, one new agent. The container has no mount, no host
  network mode and no Docker socket. No key file goes into an image or a container.
- **Tools.** The agent has each normal tool of Claude Code: the shell, the file tools and the
  search tools. No arm takes a tool away. Only the memory probe (section 5.6) runs with no tools.
- **Tree.** The tree is at a neutral path, the slot path. The path has no word that tells the
  agent of a benchmark. The benchmark IDE has the same tree open at the same path. The folders of
  each benchmark IDE are at a neutral path too, because a tool result can hold such a path.
- **Proxy.** The container reaches the IDE only through a filter proxy. The proxy passes the
  tools that the plugin enables by default. So the plugin arm has no rename, no file move, no
  plugin install, no restart and no file read through the IDE.
- **Limits.** A wall-clock limit of 30 minutes (`WALL_LIMIT` in `bench/runner.py`) for each run.
  The runner applies it from outside the container, and no text tells the agent of it. The
  container has 6 GB of memory, 4 CPUs and 1,024 processes (`CONTAINER_FLAGS` in
  `bench/runner.py`), the same for each product. When the machine has swap, Docker gives the
  container as much swap as its memory (the option `--memory` with no `--memory-swap`). So a run
  can use more than 6 GB before the kernel ends a process of the container. The swap of the
  machine bounds this. `oom_killed` of `run.json` shows a run in which the kernel ended a process
  of the container for memory (`State.OOMKilled` of Docker). The report of the batch
  (`summary.md`) counts such runs for each product in its section "Memory limit". A
  run has no cost limit: Claude Code tells the model of such a limit, and with it the small model
  stopped long tasks after some seconds. The cost of a run is a result (section 5.4). The agent
  version and the effort are fixed.
- **Record.** Each run keeps its transcript, the log of its IDE calls, its cost, its answer and its
  score, and the SHA-256 of its question file and its key file.

### 5.4 Score

- **Exact.** An answer is exact when it has each required line, no forbidden line and no false
  line. Lines of the class `dnc` are not counted.
- **Other measures.** Precision, recall and F1 over the lines, the cost, the time, the turns and
  the tool calls of the run. An answer line whose path is no file of the tree is not scored
  (`outside`). An entry that cannot be read counts as `invalid`.
- **A run with no usable answer** (a time-out, no answer, an error of the agent)
  has F1 0 and is not exact.

### 5.5 Statistics

- **Unit.** The unit is the question. Each question has some runs for each model and each arm.
  The value of a question is the mean of its runs.
- **Comparison.** The paired difference of two arms for each question: each plugin arm against
  `C`, and each test arm against `PF`. The batch gives the mean of the differences over the
  questions, with a 95 % bootstrap interval (`bootstrap` in [`bench/triage.py`](bench/triage.py)).
- **Tables by language and by kind.** The report also groups the questions of each set by the
  language and by the kind of their key (the fields `lang` and `family`; in the first set, the
  kind is the family), for each model and arm. The value of a group is the mean over its
  questions. A paired difference of a group has its bootstrap interval over the questions of the
  group.
- **Adoption.** For each plugin arm, the share of the runs that call an IDE tool in their first
  five tool calls.
- **Excluded runs.** A run with the outcome `invalid`, `api_error` or `key_leak` is no
  measurement. It is counted, and it is in no mean.

### 5.6 Controls

- **Memory probe.** The question runs in arm `C` with no tools. A question for which a model gives
  more than half of the required lines from memory is replaced.
- **A replacement question (the wide set).** A new question that replaces a question that arm `C`
  already answers needs two results before a plan names it. First, three runs of arm `C` with the model
  of the plans of the wide set have no exact run and a mean F1 below 0.90, after the review of
  the differences (section 6.1). Second, the memory probe above.
- **Audit.** The audit (section 4) shows what the IDE returns before an agent reads it, and each
  difference has a cause. The wide set has no audit.
- **Review of the differences (the wide set).** After a batch of the wide set, a referee decides
  each difference between an answer and the key that has no verdict (section 6.1).
- **Smoke batch.** A smoke plan runs first: `smoke` for the first set; the plan table of
  [bench/README.md](bench/README.md) names the smoke plans of the wide set. It proves the chain of
  the arms of its plan (image, proxy, IDE, agent, score) at a low cost. Read one of its
  transcripts before a larger batch.
- **Plugin version.** The runner reads the version of the plugin at the start and at the end of
  each run of a plugin arm. A run whose version differs, or whose IDE left smart mode, is
  `invalid`. A run of arm `C` calls no IDE, and its record holds no plugin version. A batch reads
  the version of an IDE only for a product with a run of a plugin arm to do.
- **Project model.** Before its first run, a batch sends the canary rows (section 2) for the tree
  of each product with a run of a plugin arm to do, until each row gives its expected result; else
  no run starts, and the message names the two causes: a project model that is not right, or a plugin
  build that changes these rows. Smart mode alone does not prove the model: after a start of the IDE, a build tool
  can still load the model, and a tool then gives an error or a wrong result. A batch with
  `-no-model-check` sends no canary row, and its recorded manifest says so.
- **MCP connection.** A plugin arm needs its server with the status connected, and arm `C` needs
  no server. Else the run is `invalid`.
- **Secret scan.** The runner searches each output file of a run for the secret of the login. A
  hit deletes the files of the run and stops the batch.
- **Leak words and repository access.** The runner counts the words that name the benchmark in
  the transcript, and the triage flags a run with such a word (`leak_words`). The triage also
  flags a run whose shell or web tool names the folder `bench/keys` or this repository: such a run
  can read its key.
- **Invalid runs.** A run with the outcome `invalid` is set aside and runs again one time.

## 6. The manifest, and the comparison of two batches

**Tracked.** [`manifest.json`](manifest.json) holds the versions that a result depends on: the
IDE builds of the fleet (the benchmark IDEs use the same installs), the version of Claude Code,
the base image and the tool chains of the product images, and the models of the tracked plans. It
holds no plugin version: the plugin build is the input under test. The product pins are in
`real-products/products.json`.

**Check.** At its start, a live suite run, an audit and a batch compare the IDEs of the machine
with the manifest. A difference prints a line `manifest: ...`. The manifest is a reference: no
instrument stops for a difference.

**Recorded.** Each batch folder and each audit result gets a `manifest.json` with the real values:
the fields of the tracked file, the IDEs of the machine, the commit of the repository (and whether
a tracked file differed from it), and the plugin version (for a batch, null when no run to do of
the start uses an IDE). A batch also records the models of its
plan, the image ids, the slots root, the login kind, and the SHA-256 of the question file and the
key file of each question of its plan, and `model_check` (`canary`, or `none` after
`-no-model-check`). The summary of a batch in `bench/ledger/` shows the
versions of this record: the plugin, the agent, the models, the image ids, the commit, the login
kind and the benchmark IDEs. The SHA-256 values of the questions and the keys stay in the batch
folder of the data root.

**The batch reports; it does not judge.** A batch gives numbers for its own arms: the measures of
each arm and the difference of each plugin arm from the control of the same batch. It makes no
judgement of improvement or regression, and it does not compare itself with an earlier batch.
This is a rule of the owner of the repository.

**A comparison of two batches** is the work of a maintainer, who reads their two summaries in
`bench/ledger/`. The comparison is fair when only the plugin build differs. These values must be
equal:

| Value | Where to read it |
|---|---|
| The plan: questions, arms, models, runs | the section "Plan" of the summary |
| The question files and the key files | `questions` (SHA-256 values) of `manifest.json` in the batch folder; the summary has a note when a stored score differs from the score with the present key |
| The models | the section "Versions" of the summary |
| The version of Claude Code | the section "Versions" of the summary |
| The product images | the image ids of the section "Versions" of the summary |
| The IDE builds | the section "Versions" of the summary |

When another value differs too, a difference of the numbers has more than one cause. No tool
decides whether two batches are comparable.

A key can change: a key maker that changes the answer of a question changes its key file in a
commit that a maintainer reviews, and the question keeps its name. The recorded SHA-256 values
then show that a later batch used another key. `bench qfiles rescore` scores the stored answers
again with the present keys.

A question text can change in the same way: in a commit that a maintainer reviews, and the
question keeps its name. A changed text of the wide set gets a new blind answer (section 3.5,
step 4) before a batch uses it. A question can also leave the set, and a new question with a new
name takes its place (section 5.1). A batch before such a change and a batch after it do not
compare for this question. The report of a batch leaves out each run whose question file changed
after the run or no longer exists (`question_sha256` of `run.json`), and it names the question.

### 6.1 The review of the differences (the wide set)

The wide set has no audit. Each key of the wide set had one or more blind answers, all of one
model with no IDE (section 3.5, step 4). So a key error that this model shares stays in the key,
and it counts against a correct answer of another arm or another model. The review has five
steps:

1. Before the report of a batch of the wide set, `triage diffs` lists each distinct difference of
   each question. A difference is a required line that an answer lacks, a forbidden line that an
   answer has, or an answer line in no class of the key. For each difference, the list gives the
   count of the runs and the arms that have it, and the chain of the line when the key holds the
   line.
2. A referee decides each difference that has no verdict of the present key, with the method of
   section 3.5, step 5. The verdict file `bench/keys/verdicts/<name>.jsonl` keeps each verdict
   with the SHA-256 of the key file that the verdict judged, so that a later batch does not ask
   again. A verdict of another state of the key is old, and the referee decides again.
3. After a key error, a key maker changes the key in a commit that a maintainer reviews (the
   paragraph "A key can change" of section 6, and step 4 of "After a batch of the wide set" in
   [bench/README.md](bench/README.md)). The report uses the present keys
   (`triage report -rescore`).
4. After an open line, the rule for an unclear case applies (section 3.5, step 6).
5. A new blind answer is one run of arm `C` with the model that the plans of the wide set name, in
   a batch of its own, which no report uses. The exception is the batch of the three runs of a
   replacement question (section 5.6): the ledger keeps its summary.

The review judges a key, not an arm: the batch still reports and does not judge. The commands are
in "After a batch of the wide set" of [bench/README.md](bench/README.md).

## 7. Limits

- An arm with a sentence in the task (`PF`) does not measure adoption. The arm `P` does.
- The intervals are wide: a plan has few questions of each family, and a cell has few runs. A row
  of a table by language or by kind has few questions (section 8). The few runs of a plan give a
  coarse exact rate for one question, so a claim is for a language, a kind or the set.
- The first set has a Go product (caddy) and a Python product (beets). The wide set has one product
  for each of eight languages, so Go and Python have a second product there. A result for a
  language of a set comes from one product at one pin.
- Each run is one closed question in print mode. The batch has no bug correction and no long task.
- A Python key of the first set covers only a unique name. A common name has a key only in a
  planted tree.
- A caller key of the first set covers only chains of calls that are certain (section 3.2), or one
  level of calls through an interface value that the tests run (section 3.3). In the first set, a
  call through a function value or by a computed name has no key. The kinds `wrapper` and
  `dispatch` of the wide set ask about such calls (section 5.1).
- The questions and the keys are public. A model can learn them. The keys are in git on purpose,
  so a person outside the project can score an agent. The memory probe and the flag `repo_access`
  are the controls.
- The suites pass an error that the IDE and the tool share (section 2). The audit passes a changed
  field or error text (section 4).
- The targets of the wide set are no sample: no program and no seed picked them. A maker picked
  each target so that its key is exact. A result does not tell how often such a question comes up
  in real work.
- A key of the wide set is a closed case by hand (section 3.5). The makers, the blind solvers and
  the referees are models, and a key can hold an error that each of them shares. The review of the
  differences finds such an error only where an answer differs from the key (section 6.1).
- A kind can have more than one answer sentence: for example, the questions of the kind `origins`
  use three of the answer sentences. So a row of a kind can mix questions that ask for different
  lines.
- Three questions have a weaker form of their kind. Rust `dispatch` is a `match` on a closed
  enumeration. Python `config` and JavaScript `config` rest on declarative tables in program code,
  not on a file that is no program code.
- The memory limit is the same for each product (section 5.3), so a run on a large product can
  reach it where a run on a small product does not.
- The network of a run container is open, so an agent can install a package or a tool or read the
  web. The gate of an image (`bench images gate`, the checks of an image after its build:
  [`bench/images.py`](bench/images.py)) looks for the language servers of a fixed list
  (`LANGUAGE_SERVERS`) only on the path and in `.venv/bin`. A dependency can hold a language server
  in another place, for example `tsserver` of the package `typescript`. An agent of arm `C` can
  start such a server, so arm `C` is not always an agent with no code-analysis engine.

## 8. What a result can claim

- **A suite run that passes:** each row gives its blessed result. Under the bless rule, that
  result is what the IDE showed at the bless. The run claims no correctness beyond the IDE.
- **An audit with the verdict `pass`:** for the trees, the keys and the tools of
  `audit/audits.json`, each difference between a tool answer and the key is on the accepted list,
  with a cause that the owner of the repository permitted. It claims nothing about a symbol with
  no key, and nothing about the fields of a result other than its lines.
- **A batch:** the measures of each arm and the paired differences with their intervals, for the
  questions of its plan, its models and its recorded versions. A difference whose interval holds 0
  shows no difference. A batch of a plan with only arm `C` gives the level of the control arm for
  each question, language and kind, and its cost. It gives no paired difference, and it says
  nothing about the effect of the plugin. A result does not extend to other questions, other
  products or other agents.
- **A batch of the wide set:** the measures of each arm for each language and each kind, and the
  paired differences with their intervals over the questions of a language or a kind, for the
  questions of its plan, at the pins of its products. A question with one correct answer is
  narrower than open work on a code base. Before the review of the differences between the
  answers and the keys (section 6.1), a line that counts against an arm can be an error of the
  key.
- **A group by language or by kind (the wide set):** a group of a language has 8 questions, and a
  group of a kind has 5 to 11 (section 5.1). An interval over so few questions is inexact: the
  percentile bootstrap (`bootstrap` in `bench/triage.py`) is too narrow for a small group, so it
  excludes 0 more often than one time in 20 when the group has
  no real difference. The tables of the paired differences by language and by kind have up to 16
  groups (8 languages and 8 kinds) for each model and pair of arms. Each group has an interval for
  each of the five measures of `PAIRED` (a list in `bench/triage.py`: F1, exact, cost in USD, seconds
  and tool calls). So some intervals exclude 0 by chance. A group value is a
  hint for where to look, not a proof.
- **Two kinds (the wide set):** two kinds can have a different mix of languages (section 5.1).
  For example, `trace` has no Java, Kotlin or PHP question, and 6 of the 11 `taint` questions are
  of these languages. So a difference between two kinds can come from the languages and the
  products of their questions, not only from the kinds. A result for a kind holds only for the
  questions of that kind.
- **A gain needs room.** When the control is already exact, a plugin arm cannot show a gain. In
  the batch `calls2` (`bench/ledger/2026-11-20-calls2.md`), arm `C` has the mean exact 1.000 for
  both models.
