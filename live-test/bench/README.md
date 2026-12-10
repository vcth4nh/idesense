# Agent benchmark

The agent benchmark runs a coding agent (Claude Code in print mode) in a container on closed
questions about the code of a pinned product, with and without the plugin, and scores each answer
against a key. A batch runs the questions, arms and models of a plan, and reports numbers. The
method (the questions, the arms, one run, the score, the statistics, the controls and what a
result can claim) is in [METHOD.md](../METHOD.md), section 5. The keys come from
[keygen/README.md](../keygen/README.md).

This file also holds the parts that the audit shares with the benchmark: the settings, the data
root, the setup from zero and the plugin build under test.

The commands run from the root of the repository. `B` is the data root, and `I` is the home of the
benchmark IDEs:

```bash
B="${BENCH_ROOT:-$HOME/dev/idesense-bench}"
I="${BENCH_IDES:-$HOME/dev/jb}"
```

## Files

| Path | Content |
|---|---|
| `products.json` | The products of the benchmark and the benchmark IDE kinds (format: the module text of `common/benchproducts.py`) |
| `questions/<name>.md`, `keys/<name>.json` | The tracked questions and their keys (format: [questions/README.md](questions/README.md)) |
| `score.py` | The score of one answer against one key; standard library only |
| `qfiles.py` | Export, check and rescore of the questions and keys |
| `wide.py`, `wide-conventions.txt` | The wide question set: its kinds and languages, the conventions of its texts, and the checks of its questions and keys |
| `sets.py` | The set makers: challenge sets of key records, chosen by fixed rules and a seed |
| `plans/<name>.json`, `planfile.py` | The tracked batch plans, and their check |
| `runner.py` | One run, a batch of runs, the connection check, the canary check |
| `claude_code.py` | The code that is specific to Claude Code: arguments, transcript parser, secret, MCP configuration |
| `proxy.py` | The filter proxy between a run container and a benchmark IDE |
| `images.py`, `image/Dockerfile`, `image/entry.sh`, `image/warm/<product>.sh` | The product images, their build, the warm script of each product, and their gate |
| `build.py`, `ide/bench-ide.sh` | The plugin build under test, and the start, stop and status of a benchmark IDE |
| `triage.py`, `ledger/` | The report of a batch, and one tracked summary for each batch |
| `verdicts.py`, `keys/verdicts/<name>.jsonl` | The verdicts of a referee on the differences between the answers of a batch and a key, and their check (format: the module text of `verdicts.py`) |
| `notes.json` | The note texts of arm `PFN`: for each language, a text for each tool |
| `tests/` | The unit tests and their transcript fixtures |

The module text at the top of each Python file gives each option, each file format and each exit
code.

## Settings and the data root

The settings come from environment variables. No tracked file holds a value of one machine.

| Variable | Content | Default |
|---|---|---|
| `BENCH_ROOT` | The data root | `~/dev/idesense-bench` |
| `BENCH_SLOTS` | The slots root: the folder of the slots (a slot is a copy of a tree for the runs, see below the folder list) | `~/dev/ws` |
| `BENCH_IDES` | The home of the benchmark IDEs: one folder for each kind, with the folders of its IDE (see "The plugin build under test") | `~/dev/jb` |
| `BENCH_APPS` | The Toolbox apps folder, with the IDE installs | `~/.local/share/JetBrains/Toolbox/apps` |
| `BENCH_SECRET_FILE` | The file of the secret of the login: one line | No default |
| `BENCH_LOGIN` | `api-key` (the secret goes to `ANTHROPIC_API_KEY`) or `subscription` (the token of `claude setup-token`, to `CLAUDE_CODE_OAUTH_TOKEN`). No container run with `subscription` is verified yet. | `api-key` |
| `BENCH_PLUGIN_ZIP` | `bench-ide.sh start`: the plugin zip to install. `bench build -start` sets it. | |
| `BENCH_IDE_XMX` | `bench-ide.sh start`: the heap of a benchmark IDE | `4096m` |
| `BENCH_TRACE_OUT` | The trace file of a copy of `gokeys trace` | |

A path must be absolute. The data root, the slots root and the home of the benchmark IDEs are used
as real paths: a symbolic link in them is resolved. No message shows the value of
`BENCH_SECRET_FILE` or of `BENCH_LOGIN`. The runner sets `BENCH_SLOT` and `BENCH_AID` in a
container. `BENCH_PORT` and `BENCH_INIT` are for the tests only.

The data root is outside the repository: it is large, the worktrees share it, and it holds product
source.

```
<data root>/
  trees/<tree>/  <tree>.manifest  slots.json   the master trees, their manifests, the slots
  keys/<tree>/                    the full key files and the calls files
  plugin/                         the plugin zips under test (bench build)
  images/<product>.json           the records of the product images
  proxy/routes.json  proxy/log/   the routes of the proxy and its request logs
  proxy/serve.out  proxy/serve.pid  the output and the process id of a proxy in the background
  audit/<build>/                  the audit results (audit verdict run)
  runs/<batch>/  runs/<batch>.triage/   the run records of a batch, and its report
  additions.json                  the rows of the arms PFR and PFL
  state/lock                      the lock of the benchmark IDEs
  scratch/                        the build context of an image, the gate logs, the gokeys binary,
                                  the files of the trace runs of the keys (scratch/calls/)
```

A slot is a copy of a master tree at a neutral path, `<slots root>/<slot id>/<product>`. The slot
id comes from the name of the tree. The agent in the container and the benchmark IDE see the same
slot path. The folders of the benchmark IDEs are at a neutral path too, outside the data root (see
"The plugin build under test").

**The lock.** One user of the benchmark IDEs at a time: `runner batch`, a single `runner run`,
`runner handshake`, each command of the audit that calls an IDE (see
[audit/README.md](../audit/README.md)) and `bench build -start` hold the lock
`<data root>/state/lock`. A second user stops at once with a message that names the holder.
`runner canary` sends only read-only requests to a benchmark IDE and takes no lock. A machine has
one data root: two data roots give two locks for the same IDE ports.

## Setup from zero

Requirements:

- Linux with Docker, Python 3.10 or later, git, Go, uv, `curl`, `unzip` and `ss`.
- A JDK for the Gradle build of the plugin (`jvmToolchain` in `build.gradle.kts`; see "Build and
  run" in [CONTRIBUTING.md](../../docs/CONTRIBUTING.md#build-and-run)).
- GoLand, PyCharm, IntelliJ IDEA, WebStorm, PhpStorm and RustRover from the Toolbox app. The
  benchmark IDEs use these installs with folders of their own. Start each IDE one time and
  activate it: at its first start, a benchmark IDE copies the config folder and the plugins of the
  installed IDE. `bench-ide.sh` finds the install of a kind in the folder of that kind below
  `BENCH_APPS`, for example `intellij-idea`. When the first start of a new benchmark IDE gets no
  answer, see step 7.
- A home of the benchmark IDEs (`$I`) outside the data root, with no word `bench` in its path, and
  with a short path: the path of each folder of a benchmark IDE (`$I/<ide>/...`) has 60 characters
  or fewer. Else `bench-ide.sh` refuses it.
- The checkout of each product of `bench/products.json` in `live-test/real-products/`
  (see "Get a checkout" in [README.md](../README.md#get-a-checkout)).
- On the host, the tools of the bootstrap of each product of the wide set: `common.trees prepare`
  runs the bootstrap in step 5. The section "Setup" of the `notes.md` of the product in
  [`real-products/_setup/<product>/`](../real-products/_setup/) names them, and the bootstrap
  stops with `<product> needs <tool>` when one is absent. A setup for arm `C` only needs none of
  them.

1. **Product trees.** Make the tree of each product: "Trees" in
   [keygen/README.md](../keygen/README.md#trees).
2. **Compiler key of caddy.** Build `$B/scratch/gokeys-bin` and write
   `$B/keys/caddy/symbols.jsonl`: the first two commands of "Go keys" in
   [keygen/README.md](../keygen/README.md#go-keys), for the tree caddy. A Go plant needs both.
3. **Planted trees.** Make the planted trees: "Trees" in
   [keygen/README.md](../keygen/README.md#trees). `./live-test/run.py common trees digests` prints
   `ok` for each tree.
4. **Keys.** Make the other key files of each tree: "The key files" in
   [keygen/README.md](../keygen/README.md#the-key-files).
   `./live-test/run.py bench qfiles check -data` prints `0 problems`.
5. **Slots.** Make the slot of each tree of `keygen/trees.json`:

   ```bash
   for t in $(python3 -c 'import json; print(*json.load(open("live-test/keygen/trees.json")))'); do
     ./live-test/run.py common trees slot "$t"
   done
   ```

   `slot` also prepares a slot of caddy or beets for its IDE: the `.idea` files and the
   dependencies. A product of the wide set that gets a benchmark IDE needs one more command for
   its tree after `slot`: `./live-test/run.py common trees prepare <tree>` runs the bootstrap of
   the product (`live-test/real-products/_setup/<product>/bootstrap.sh`) in the slot. The bootstrap
   of spring-framework runs Gradle: see "One Gradle build" in
   [AGENTS.md](../AGENTS.md#audit-and-benchmark).
6. **Images.** Build the image of each product of `bench/products.json` whose `image` is not
   null, and check it:

   ```bash
   for p in $(python3 -c 'import json; t = json.load(open("live-test/bench/products.json"))["products"]; print(*[p for p in t if t[p]["image"]])'); do
     ./live-test/run.py bench images build "$p"
     ./live-test/run.py bench images gate "$p"
   done
   ```

   The build reads the pins of [`live-test/manifest.json`](../manifest.json) and stops when the
   file or a pin is absent. `gate` prints one line with PASS or FAIL for each check, and exits 0
   only when each check passes. The gate looks for the agent instruction files only in each tree,
   with its dependency folders. A package cache in the home folder keeps its content as the
   package manager wrote it, so it can hold an instruction file of another project. Each of the
   ten images was examined. The package caches of beets, django, jitsi-videobridge, lychee,
   spring-framework and backstage hold no such path. These package caches hold such paths:

   - caddy, the Go module cache (6 paths): `AGENTS.md` of `github.com/alecthomas/chroma/v2@v2.27.0`,
     `github.com/cloudflare/circl@v1.6.5` and `go.opentelemetry.io/otel@v1.46.0`; `CLAUDE.md` of
     `github.com/jackc/pgx/v5@v5.11.0` and `go.opentelemetry.io/otel@v1.46.0`;
     `.github/copilot-instructions.md` of `go.opentelemetry.io/otel@v1.46.0`.
   - vitess, the Go module cache (5 paths): `AGENTS.md` of `github.com/aws/smithy-go@v1.24.3`,
     `github.com/clipperhouse/displaywidth@v0.11.0`, `github.com/clipperhouse/uax29/v2@v2.7.0` and
     `github.com/pelletier/go-toml/v2@v2.3.0`; `.claude/` of `github.com/DataDog/dd-trace-go/v2@v2.7.2`.
   - webpack, the yarn cache (6 paths): `AGENTS.md` and `CLAUDE.md` of `ts-loader@9.6.2`;
     `CLAUDE.md` of `comment-parser@1.4.7`; `.claude/` of `resolve@1.22.12` and `selfsigned@5.5.0`;
     `.idea/` of `iconv-lite@0.6.3`.
   - ruff, the cargo registry (2 paths): `instrument-hooks/AGENTS.md` and
     `instrument-hooks/CLAUDE.md` of `codspeed@5.0.1`.

   One build and one gate of each image of the wide set, on the machine of the maintainers. The
   values are a guide: another machine or another day can differ. The times depend on the machine
   and on the network, and they show only the order of size. Each build time is with the
   base stage in the build cache. "Image" is the disk use that `docker image ls` shows. The check
   command of each product is `image.check` in [`products.json`](products.json).

   | Product | The check proves, with no network | Build | Image | Check |
   |---|---|---|---|---|
   | django | the virtual environment has a consistent set of the pinned packages, and Django runs one test package from the tree | 1 min | 1.93GB | 2 s |
   | webpack | the type check of the project (lib, bin, tooling, setup, examples, declarations) passes with the installed packages | 3 min | 3.7GB | 42 s |
   | jitsi-videobridge | the main and test code (Java and Kotlin) of the three modules (`rtp`, `jitsi-media-transform` and `jvb`) compiles from the local Maven repository, and one small test of each module passes | 9 min | 3.3GB | 93 s |
   | lychee | PHP has each extension of the lock (also of the dev packages), each class below app/ loads from vendor, and one PHPUnit test passes (its setup boots the app and migrates a new SQLite database) | 11 min | 4GB | 4 s |
   | vitess | the module cache has each module of the build, the code compiles, and the tests of one small package (`go/sqlescape`) pass | 7 min | 6.12GB | 101 s |
   | ruff | the cargo registry in the home folder of the image has each crate of the check (`cargo check --frozen` needs no download), the workspace type-checks, and the tests of one small crate pass | 11 min | 7.06GB | 12 s |
   | spring-framework | Gradle, its plugins and the dependencies of each module, main and test, come from the Gradle home (`~/.gradle`), each main source set is up to date, and one test class of `spring-core-test` and one of `spring-core` (with the test fixtures of `spring-core`) pass | 9 min | 5.15GB | 26 s |
   | backstage | the type check of the example backend (`packages/backend/src`) and of each workspace package that its code imports passes, and two jest test files pass through `yarn test`: one of `packages/cli-common`, and one of `plugins/catalog-backend` with a SQLite test database | 6 min | 6.38GB | 37 s |

   Each image has the toolchain and the test runner of its product, and the formatter and the
   linter that come with the toolchain or with the locked packages of the product. An image has no
   debugger that is not a part of its toolchain, and no golangci-lint, the linter of the CI of caddy
   and vitess.

   In the webpack image, `yarn lint` and `yarn test` stop at their first step `lint:agents`: that
   script reads `AGENTS.md`, and the image leaves that file out. `yarn test:base` and a direct
   call of jest work. In the backstage image, `yarn lint` stops: it needs the ref `origin/master`,
   which the repository of the tree does not have. `yarn lint` in the folder of one package works.

   **What can change between two builds.** The base image has a digest pin, and each tool archive
   has a version pin and a checksum. These inputs have no pin, no checksum, or no checksum of the
   publisher:

   - The apt packages of the base stage and of the stage `lychee-tools`: `apt-get update` takes
     the package lists of the day of the build.
   - The wheels of django: `live-test/real-products/_setup/django/constraints.txt` pins each version with `==`, and it has no hash. PyPI
     can add a new wheel file to an old version.
   - The composer packages of lychee: the lock has an empty `dist.shasum` for each package. Only
     the commit reference of a package fixes its content.
   - The imagick archive of lychee: PECL publishes no checksum. The pin of
     `live-test/manifest.json` is the SHA-256 of a first download.
   - The jitsi Maven repository of jitsi-videobridge: it is the `master` branch of a GitHub
     repository. Maven checks the checksums with the policy `warn`, also for Maven Central: a
     file with no checksum or with a bad checksum gives only a warning line.
   - The yarn of backstage: the `packageManager` field of the tree names `yarn@4.8.1` with no
     checksum, so corepack downloads that yarn from repo.yarnpkg.com with no check. The warm step is the
     step of the image build that runs the warm script of the product in the tree (the install of
     the dependencies, the first compile). It runs at the build of an image, not in a run. The warm step
     compares the download with the release file of the tree, `.yarn/releases/yarn-4.8.1.cjs`,
     and another file stops the build.
   - The platform packages of backstage: `yarn.lock` has no `checksum` for 164 of its 3,884 npm
     entries, and yarn checks a checksum only for an entry that has one. Yarn fetches 9 of these
     entries on Linux x64: `@swc/core-linux-x64-gnu`, `@esbuild/linux-x64` (two versions),
     `@rollup/rollup-linux-x64-gnu`, `@rspack/binding-linux-x64-gnu`,
     `@oxc-parser/binding-linux-x64-gnu`, `@oxc-resolver/binding-linux-x64-gnu`,
     `@unrs/resolver-binding-linux-x64-gnu` and `@embedded-postgres/linux-x64`.
   - The prebuilt addons of backstage: the build scripts of `better-sqlite3` and `keytar` run
     prebuild-install, which downloads the addon from the GitHub release of the package and checks
     no checksum. When prebuild-install finds no addon, node-gyp builds the addon of
     `better-sqlite3` from the source of the package, with the headers of the Node of the image.
     `keytar` is optional: with no prebuilt addon its build fails, and yarn gives only a warning.
   - The Gradle plugins and the dependencies of spring-framework: the tree has no
     `gradle/verification-metadata.xml`, so Gradle 9.7.0 checks no checksum and no signature of a
     download. The downloads come from Maven Central, the Gradle Plugin Portal and
     `https://repo.spring.io/release`. The warm step checks that each module of
     `live-test/real-products/_setup/spring-framework/dependencies.lock` is in the Gradle home, but
     it checks no content.

   The Gradle wrapper of spring-framework names no checksum of its distribution. The stage `spring-framework-tools` of
   `image/Dockerfile` puts the Gradle archive, with its pin and the checksum of the publisher, into the wrapper folder, so
   the wrapper downloads nothing. The build of spring-framework downloads no JDK: its toolchain
   takes the JDK 25 of the image, which has the checksum of the Adoptium release file.

7. **Benchmark IDEs.** Build the plugin and start the benchmark IDEs with it, the products of one
   kind at a time: `./live-test/run.py bench build -start -products <product>[,<product>...]` (see
   "The plugin build under test").

   On 2026-12-02, on the machine of the maintainers, each of the six kinds (IDE builds
   263.7307.x) started with no window and no dialog. For four kinds (`phpstorm`, `rustrover`,
   `webstorm` and `intellij-idea`) it was the first start. Each kind had the configuration that
   `bench-ide.sh` copies from the installed IDE. This is an observation of one machine and of
   these builds. Another build or another machine can show a dialog.

   The table gives two values of these starts. The values are a guide: another machine, another
   build or another day can differ. "Canary rows pass" is the time from the start of the IDE to
   canary rows that pass, for each product of the kind (see the start check in "Runs"). "Memory"
   is the resident memory of the IDE process.

   | Kind | Products | `BENCH_IDE_XMX` | Canary rows pass | Memory |
   |---|---|---|---|---|
   | `goland` | vitess | 4096m | 80 s | not recorded |
   | `pycharm` | django | 4096m | under 120 s | 3.3 GB |
   | `intellij-idea` | spring-framework, jitsi-videobridge | 6g | 162 s | 6.4 GB |
   | `webstorm` | backstage, webpack | 6g | 177 s | 5.8 GB, and 2.9 GB for its TypeScript service |
   | `phpstorm` | lychee | 4096m | 93 s | 4.7 GB |
   | `rustrover` | ruff | 4096m | about 180 s | 4.1 GB |

   When the first start of a new kind (no folder `$I/<ide>/` before the call) gets no answer
   (`bench-ide.sh`: `no answer to initialize ... after 300 s`), read `$I/<ide>/launch.out` and
   `$I/<ide>/log/idea.log`. When one of them names a license, trial, login or agreement
   dialog, the owner of the machine does these steps one time. An agent or a script never answers
   such a dialog.

   ```bash
   flock -n "$B/state/lock" true && live-test/bench/ide/bench-ide.sh stop <ide>
   live-test/bench/ide/bench-ide.sh dry-run <ide> <slot folder>...
   flock -n "$B/state/lock" true && env <variable>="$I/<ide>/ide.vmoptions" <launcher>
   ```

   The first line stops the IDE of the failed start. The failed start already made the folders of
   the IDE and its options file. The slot folders are the folders of the `bench-ide.sh start`
   command that `bench build` printed. The lines `launcher:` and `variable:` of `dry-run` give
   `<launcher>` and `<variable>`. The third line starts the IDE with a window. The owner answers
   the dialog and ends the IDE with File > Exit. The exit saves each project, also the model of a
   Gradle sync (see "Kotlin rows fail after an IDE restart with empty results" in
   [README.md](../README.md#troubleshooting)). Then run the `bench build -start` command again. For
   the `flock -n` check, see "Before and after a batch".
8. **Proxy.** Start the proxy in a terminal of its own (or in the background: see "Before and
   after a batch"). Then check the connection of the image of each product of
   `bench/products.json` that has an `ide`, while the benchmark IDE of its kind runs:

   ```bash
   ./live-test/run.py bench proxy serve -routes "$B/proxy/routes.json" -log-dir "$B/proxy/log"
   ./live-test/run.py bench runner handshake -product <product>
   ```

   The proxy listens on `172.17.0.1:29380`, the address of the bridge `docker0`. `handshake` needs
   no secret, and exits 0 when Claude Code in the image reached the IDE through the proxy. The
   proxy log of a handshake that passes also has a line `server/discover` with `"is_error": true`
   (the plugin does not know this method and answers "Method not found"), and a line with the
   status 405 and no method (the proxy refuses a GET or a DELETE on a route, as the plugin does).
   Both are normal.

A run also needs the secret: write it into a file outside the repository, and set
`BENCH_SECRET_FILE` to its path.

## The plugin build under test

```bash
./live-test/run.py bench build           # build the plugin of HEAD, and copy the zip to the data root
./live-test/run.py bench build -start -products caddy,beets   # also stop the benchmark IDEs of these products and start them with the zip
```

The version of the build is `<pluginVersion of gradle.properties>-bench.<the first 7 hex digits
of HEAD>`, so the `serverInfo.version` of a benchmark IDE names the commit of the plugin code. The
command refuses to build when a file outside `live-test/` and `docs/` has a change, or when such a
file is untracked and not ignored: commit the change first. The build is a Gradle build
(`./gradlew buildPlugin -PpluginVersion=<version>` in the root of the checkout), and the zip goes
to `$B/plugin/idesense-<version>.zip`. When that file exists, the command runs no Gradle. With
`-start -products <product>[,<product>...]`, it takes the lock. Then, for each kind of the named
products, it does one stop and one start of the benchmark IDE of that kind, with the slots of the
named products only. It does not stop or start another kind. `-start` needs `-products`, and
`-products` needs `-start`. A call with only one of the two options, with an unknown product, or
with a named product that has no slot exits 2 before the build. After a failure, its last line is
`build: <reason>`.

The kinds of the benchmark IDEs and their ports are in `bench/products.json` (`ides`), and the
field `ide` of a product names its kind. One benchmark IDE holds each product of its kind. The
port of a kind is the port of its fleet IDE plus 200, for example 29374 for `goland`. The folders
of a kind are in `$I/<ide>/`, outside the data root. A tool result can hold the path of such a
folder, for example the path of a library that the IDE keeps below its system folder. So
`bench-ide.sh` refuses a home in the data root or with the word `bench` in its real path, before
any change: no path may tell the agent of a benchmark (see [METHOD.md](../METHOD.md), section 5.3).
The benchmark IDEs never use a fleet port (29170 to 29178).
The variable `BENCH_IDE_XMX` of a call sets the heap of the IDEs that the call starts (default
`4096m`), for example `BENCH_IDE_XMX=6g ./live-test/run.py bench build -start -products backstage,webpack`.
When systemd can give one,
`bench-ide.sh start` runs a benchmark IDE in a systemd scope of its own (the header of
`ide/bench-ide.sh`). The scope is below the user manager: on a machine where the user has no
linger (`loginctl enable-linger`), the end of the last session of the user stops the IDE.

```bash
live-test/bench/ide/bench-ide.sh status goland     # serverInfo.version and the open projects
live-test/bench/ide/bench-ide.sh stop pycharm
```

`bench-ide.sh stop` also ends the `dbus-monitor` child of the IDE, because this child does not end
with the IDE. The fleet stop has the same rule: see "Stop" in
["Operate the IDEs"](../README.md#operate-the-ides).

**Folders in the data root.** An older `bench-ide.sh` kept the folders of a kind in `$B/ide/<ide>/`.
No code moves or deletes them. Stop each benchmark IDE before you update to a checkout with
`BENCH_IDES`. After the update, `bench-ide.sh stop` reads only the pid file in `$I/<ide>/`: it does
not stop an IDE that runs from `$B/ide/<ide>/`, and a start of that kind refuses the port of that
IDE. The first start of a kind in `$I/<ide>/` copies the config folder of the installed IDE again,
as each first start does (see step 7 of "Setup from zero"). Its system folder is new, so the IDE
builds its indexes again, and IntelliJ IDEA runs a new Gradle sync of a Gradle product (see the
next paragraph). After that start, you can delete `$B/ide/<ide>/`.

**The Gradle model of the benchmark IntelliJ IDEA.** After the first Gradle sync of a product (for
example spring-framework), the IDE keeps the model of the sync in memory. It writes the model to
disk only at a save of the project after the model commit. In server mode such a save does not
come by itself. A stop with SIGTERM saves no project, and a graceful exit saves each project. The
evidence is in "Kotlin rows fail after an IDE restart with empty results" in
[README.md](../README.md#troubleshooting). `bench-ide.sh stop` sends SIGTERM. So the next start of
the IDE can have a wrong model, with no error. The canary rows of the start check of a batch show
a lost model (see "Runs"). The entry gives the repair.

`bench-ide.sh` takes no lock: change the build with `bench build -start`. Stop a benchmark IDE
only when no command holds the lock (see "Before and after a batch").

## Questions, keys and plans

The format of a question and of a key is in [questions/README.md](questions/README.md). The full
key records of the data root, and the fields `family` and `coupled` of a Go key record, are in
"Go keys" in [keygen/README.md](../keygen/README.md#go-keys).

```bash
./live-test/run.py bench qfiles check          # the pairs, names, fields, families, pick samples, pins, answer lists, {root}, answer paragraph
./live-test/run.py bench qfiles check -data    # also: each answer equals a fresh view of the full key file; a key of the wide set is not checked against the data root
./live-test/run.py bench qfiles rescore "$B/runs"   # the stored runs, scored again with the present keys
```

A plan is `plans/<name>.json`:

```json
{"rule": "<one sentence: how the questions were chosen>",
 "questions": ["caddy-impls-validator"],
 "arms": [{"arm": "C"}, {"arm": "PS", "aid": "skill"}],
 "models": ["claude-haiku-5-5"],
 "runs": 1}
```

An arm entry has `arm`, and can have `aid` (`skill` or `rule`) and `variant` (`instructions`,
`no-tool-search` or `guide`). A batch runs each question with each model, each arm entry and each
run number. The tracked plans:

| Plan | Use |
|---|---|
| `smoke` | The first batch on a new build or a new image: it proves the chain at a low cost |
| `dev` | A batch during development |
| `release` | Each tracked question of the first set; the arms and the models are in the plan file |
| `wide-control-smoke` | The first batch of the wide set: arm `C` on one question of each language and of each kind |
| `wide-control` | Arm `C` on each question of the wide set, three runs |
| `wide-smoke` | The first batch of the wide set with the plugin: the arms `C` and `PF` on the questions of `wide-control-smoke` |
| `wide-dev` | The arms `C` and `PF` on each question of the wide set, three runs |
| `wide-skill-smoke` | The first batch of the wide set with the skill: the arms `PFK` and `PF` with the variant `no-tool-search` on the questions of `wide-smoke` |
| `wide-skill` | The arms `C`, `PF`, `PFK` and `PF` with the variant `no-tool-search` on each question of the wide set, three runs |

The `rule` of each plan says how it chose its questions. `./live-test/run.py bench planfile check
smoke dev release wide-control-smoke wide-control wide-smoke wide-dev wide-skill-smoke wide-skill`
prints the run count of each plan, or its problems.

## Runs

```bash
./live-test/run.py bench runner run -question <name> -arm <arm> -model <model> -batch <batch> [options]
./live-test/run.py bench runner batch -plan <plan name or file> -batch <batch> [-jobs 2] [-seed 1] [-plugin-version <text>] [-products <product>[,<product>...]] [-no-model-check]
./live-test/run.py bench runner canary -product <product>
```

The arms and their meaning are in [METHOD.md](../METHOD.md), section 5.2. The options of `run`:

| Option | Effect |
|---|---|
| `-aid skill\|rule` | Arm `PS` only: the aid that the entry script installs |
| `-variant instructions\|no-tool-search\|guide` | Arms `P`, `PS` and `PF`: other server instructions, or no tool search |
| `-no-tools` | Arm `C` only: the agent has no tools (the memory probe) |
| `-stop-after-tools N` | Stop the container after the N-th tool call (the adoption probe) |
| `-env-scrub` | Claude Code removes the credentials from the environment of its shell |
| `-n N` | The run number (default 1) |
| `-plugin-version <text>` | The expected `serverInfo.version`; default: the version of the IDE at the start |
| `-dry-run` | Print the docker command as a JSON list, and do nothing else |

A plugin arm needs the proxy. A run that is not a dry run needs the secret file. A batch does
`-jobs` runs at the same time (default 2). It reads its plan, refuses a batch folder that holds
another plan, and skips a run that has a record: a batch that stopped continues at its next
start. Use a new batch name for a new plan. A plan with a run of a plugin arm for a product with
no benchmark IDE stops with exit 2, before any write. Before its first run, a batch reads the
plugin version of the IDE of each product with a run of a plugin arm to do, also with
`-plugin-version`. It stops with exit 2, before any write, when an IDE gives no version, when
the version is not the option, or when the plugin version or the image of a product differs from
the `manifest.json` of an earlier start of the batch: use a new batch name for a new build or a
new image. Before its first run, the batch also waits up to 300 s for each tree with a run of a
plugin arm to do, until the IDE has the tree open and in smart mode. When an IDE is not ready in
that time, the batch stops with exit 2, before any write: start it again after the end of the
index.

This start check also tests the project model, because smart mode does not prove it. Directly
after a start of the IDE, the first file scan or the sync of a build tool (Cargo, Gradle, Maven)
can still run. In that time a tool can give `index_not_ready`, or a wrong result with no error.
Seen on 2026-12-02: PyCharm gave `index_not_ready`, and RustRover with ruff gave wrong results
with no error (a class with a short name, no usage, no implementation). So, after the wait for
the tree of a product, the batch sends the canary rows of the product to its IDE (see "Canary
rows" in [CONVENTIONS.md](../CONVENTIONS.md#canary-rows)). It sends them again each 15 s until
each row gives its expected result, for up to 600 s. Then it prints
`batch <batch>: <n> canary rows of <product> pass after <s> s`. When a row still fails after
600 s, the batch stops with exit 2, before any write, and names each failing row and the two
causes: a project model that is not right, or a plugin
build that changes these rows. A planted tree
gets only the wait: the canary rows are rows of the tree of the product. For a product with no
canary row, the batch prints one line and goes on.

`-no-model-check` sends no canary row, for example after a check of the model in another way. The
`manifest.json` of the batch records `model_check`: `none` after a start with this option, else
`canary`. When the record has `none`, a later start of the batch keeps it.

`runner canary -product <product>` sends each canary row of the product one time to its IDE, for
the slot of the tree of the product. It prints one line `<row id> PASS` or `<row id> FAIL` for each
row, and exits 0 when each row passes, else 1. A product with no canary row gives the line
`<product>: no canary row` and the exit code 1. It takes no lock and writes no file.

`-products <product>[,<product>...]` makes the runs of a call only the runs of these products. So
one batch folder fills in over more than one call with the same batch name, for example one call
for each kind of benchmark IDE (see "A batch of the wide set with arm PF"). A name that is not a
product (also an empty value) stops the call with exit 2 before it reads the plan. The first line
of a start counts the runs of the whole plan. With `-products`, a second line gives the count of
the runs of this call. The values of a product in `image_ids` and `claude_versions` of
`manifest.json` come from the last start with a run of that product to do. A call keeps the
stored values of each other product, and writes none for a product with no stored value. The
module text of `runner.py` gives the rule, also for `plugin`.

The limits of a run are in [METHOD.md](../METHOD.md), section 5.3. On the machine of the
maintainers, one `smoke` batch (4 runs with `claude-haiku-5-5`, the default of `-jobs`) took
about 26 s and cost about 0.01 USD. This is one measurement: take it as an order of size, not as a
limit. The batch of the ledger summary `ledger/2026-11-22-dev-2026-11-22.md` ran the plan `dev`:
12 questions, the arms `C` and `PF`, the models `claude-haiku-5-5` and `claude-opus-5-5`, and one
run for each question, arm and model: 48 runs, each with the outcome `ok`. Over these 48 runs, a
run took 9 s to 8 minutes, and it cost 0.002 to 0.31 USD with `claude-haiku-5-5` and 0.04 to
0.76 USD with `claude-opus-5-5`.

```
<data root>/runs/<batch>/
  plan.json                 the plan of the batch
  manifest.json             the recorded manifest of the last start with a run to do
  <run id>/                 run.json  transcript.jsonl  stderr.txt  proxy.jsonl
  <run id>.invalid-<k>/     a try that the batch set aside (also .api-error-<k>)
```

A run id is `<question>__<arm label>__<model>__<n>`. The arm label holds the arm and its options,
for example `PS-skill` or `C-no-tools`. `run.json` comes last: a folder with `run.json` holds a
finished run.

| Fields of `run.json` | Content |
|---|---|
| `id`, `question`, `question_sha256`, `key_sha256` | The run, its question, and the SHA-256 of its question file and its key file |
| `arm`, `aid`, `variant`, `no_tools`, `stop_after_tools`, `env_scrub`, `login`, `model`, `n` | The options of the run |
| `image_id`, `started`, `seconds`, `plugin_version_start`, `plugin_version_end` | The image, the start time, the duration, the plugin version at the start and at the end |
| `outcome`, `reason`, `exit_code`, `oom_killed` | The outcome (below), its reason, the exit code of docker, and `oom_killed`: true when Docker reports an out-of-memory kill in the container (`State.OOMKilled`), null when the runner cannot read it |
| `cost_usd`, `turns`, `usage`, `model_usage` | The cost and the tokens. Claude Code writes one result event at the end of each turn of the session, so a transcript can have more than one. `cost_usd` and `model_usage` come from the last result event. `turns` and `usage` are sums over the result events |
| `tools`, `first_tools`, `mcp_calls`, `mcp_status` | The tool calls, the first five tool names, the IDE calls, the MCP servers of the agent |
| `answer`, `invalid`, `score` | The answer lines, the entries that cannot be read, the score. The answer, the outcome and its reason come from the last result event with a structured output, else from the last result event |
| `leak_words` | The count of each word that can name the benchmark in the transcript |

The outcomes: `ok`; `no_answer`, `timeout` and `error` (no usable answer); `stopped`
(`-stop-after-tools`); `invalid`, `api_error` and `key_leak` (no measurement). The module text of
`runner.py` gives the rule of each outcome.

| Exit code | `run` | `batch` |
|---|---|---|
| 0 | `run.json` is written, also for `invalid` | The runs are done |
| 1 | The outcome `error` | |
| 2 | No run starts | A run could not start; no new run starts |
| 3 | The API refused or failed; no measurement | Two API errors in one run; no new run starts |
| 9 | A key leak: the files of the run are deleted | A key leak; no new run starts |

The arms `PFR` and `PFL` read their rows from `$B/additions.json` (format in the module text of
`runner.py`). A run of these arms with no entry for its question does not start.

## Triage and the ledger

```bash
./live-test/run.py bench triage report -batch <batch>   # runs.jsonl and summary.md in $B/runs/<batch>.triage/
./live-test/run.py bench triage report -batch <batch> -rescore   # the tables with the scores of the present keys (after a key change)
./live-test/run.py bench triage table -batch <batch>    # one line for each run
./live-test/run.py bench triage ledger -batch <batch>   # the tracked summary live-test/bench/ledger/<date>-<batch>.md
./live-test/run.py bench triage diffs -batch <batch>    # diffs.jsonl in $B/runs/<batch>.triage/: each difference between an answer and its key
```

`summary.md` has the tables "Batch", "Memory limit", "By question, model and arm",
"By language, model and arm", "By kind, model and arm", "Paired differences",
"Paired differences by language", "Paired differences by kind", "Adoption" and "Flags". The
ledger summary holds the plan, the recorded versions (with the agent version of each image), the
plugin versions and the image ids of the run records, and these tables, and no path and no
transcript text. A maintainer compares two batches by reading their summaries:
[METHOD.md](../METHOD.md), section 6, says what must be equal.

## Procedures

### Before and after a batch

Before a batch on a data root that exists, do these checks in this order:

1. `live-test/bench/ide/bench-ide.sh status <ide>` for each kind of the products of the call (its
   `-products`, else each product of the plan): each IDE gives the version of the build under
   test, and has the slots of these products open.
2. `./live-test/run.py bench planfile check <plan>` prints the run count, and
   `./live-test/run.py bench qfiles check` prints `0 problems`.
3. Only after a change of a tree or of a key file: `./live-test/run.py common trees digests`
   prints `ok` for each tree, and `./live-test/run.py bench qfiles check -data` prints
   `0 problems`.
4. Only after an image build (a change of a tree needs one, because the image holds the trees):
   `./live-test/run.py bench images gate <product>` exits 0. It runs the tests of each tree of the
   product in containers: the tree of the product and its planted trees (`tree_names` in
   `common/benchproducts.py`). A product with no test baseline runs its check command in place
   of the tests. One measurement on the machine of the maintainers took about 5 minutes for one
   product. The image also holds a copy of the skill folder of the plugin, so a change of the
   skill files needs a new build before a batch with the aid `skill` or with arm `PFK` (until
   then, the gate check `aid skill` fails). Arm `C` does not use that copy.
5. The proxy runs, and `./live-test/run.py bench runner handshake -product <product>` exits 0 for
   each product of the call (step 8 of "Setup from zero").

To start the proxy in the background, with its output and its process id in the data root:

```bash
nohup ./live-test/run.py bench proxy serve -routes "$B/proxy/routes.json" -log-dir "$B/proxy/log" \
  > "$B/proxy/serve.out" 2>&1 &
echo $! > "$B/proxy/serve.pid"
```

`serve.out` gets the line `proxy ready on 172.17.0.1:29380`. The proxy runs until it gets a
signal.

After a batch, the proxy and the benchmark IDEs can stay up for the next batch. Only the runs of a
plugin arm and `handshake` use the proxy; the audit does not. Stop the proxy by its process id:

```bash
kill "$(cat "$B/proxy/serve.pid")"
```

Do not use `pkill -f` with the command line of the proxy: the pattern also matches the shell that
runs the command. The proxy has no handler for SIGTERM, so a shell shows the exit status 143
(128 + 15) after `kill`. Ctrl-C (SIGINT) in its terminal ends it with the exit status 0.

Stop a benchmark IDE only when no command holds the lock. `flock -n` exits 0 when the lock is
free, and 1 when a command holds it:

```bash
flock -n "$B/state/lock" true && live-test/bench/ide/bench-ide.sh stop <ide>
```

The lock file keeps the record `{"pid", "what", "since"}` of its last holder after the release, so
its content does not tell if a command holds the lock now. While a command holds the lock, the
record names that command and its start time. A batch holds the lock until its last run ends.

A kill of the runner process (SIGTERM, SIGKILL) leaves the container of each run in progress (the
module text of `runner.py`). `docker ps -a --filter name=^run-` lists such containers. When no
command holds the lock, `docker rm -f <name>` removes them:

```bash
docker ps -a --filter name=^run-
flock -n "$B/state/lock" true && docker rm -f <name>
```

### A development batch

1. Commit the change, then `./live-test/run.py bench build -start -products caddy,beets`.
2. Do the checks of "Before and after a batch". Start the proxy if it does not run.
3. `./live-test/run.py bench runner batch -plan smoke -batch <batch>-smoke`. Read the transcript of
   one plugin run (`transcript.jsonl` in its run folder): the agent called the IDE, and the answer
   has a score.
4. `./live-test/run.py bench runner batch -plan dev -batch <batch> -jobs 2`.
5. `./live-test/run.py bench triage report -batch <batch>`. Read `summary.md`, and each flag: the
   module text of `triage.py` defines each flag and says what to do when it is set. To tell a
   known disagreement from a new one, look for the `symbol` of the key of the question in the
   accepted list of the audit (`live-test/audit/accepted/<product>.jsonl`). A missed or false line
   that an accepted line of that symbol also holds is known and has the cause of that line; each
   other line is new.
6. `./live-test/run.py bench triage ledger -batch <batch>`, and commit the summary. The procedure
   writes no ledger summary for the `smoke` batch of step 3; `triage ledger` can write one (for
   example `ledger/2026-11-17-smoke.md`).
7. Stop the proxy and the benchmark IDEs, or keep them for the next batch (see "Before and after a
   batch").

### A batch of the wide set with arm PF

The products of the wide set have more than one kind of benchmark IDE (the field `ide` in
`bench/products.json`). One batch of a plan of the wide set with a plugin arm (`wide-smoke`,
`wide-dev`, `wide-skill-smoke` or `wide-skill`) runs in one call for each kind, one kind at a
time, with the same batch name in each call.

1. Commit the change, then `./live-test/run.py bench build`. The last line names the zip
   `idesense-<version>.zip`.
2. Do the checks of "Before and after a batch" that need no IDE. Start the proxy if it does not
   run.
3. For each kind of the products of the wide set, in turn:
   1. Stop each benchmark IDE of another kind, for example the IDE of the last kind (see "Before
      and after a batch").
   2. `./live-test/run.py bench build -start -products <the products of the kind>`.
   3. Wait for the project model. The start check of the batch waits for smart mode on each tree,
      and then for the canary rows of each product (see "Runs"). To see the state of the canary
      rows before the batch, run `./live-test/run.py bench runner canary -product <product>`.
      After an exit 2 because an IDE is not ready or a canary row fails, wait more, and start the
      batch again. A canary row that fails after a new start of IntelliJ IDEA can show a lost
      Gradle model (see "The plugin build under test"). For a lost model a wait does not help: each
      later start has no new sync. Do the repair steps of "Kotlin rows fail after an IDE restart
      with empty results" in [README.md](../README.md#troubleshooting) for the system folder of
      the benchmark IDE, `$I/<ide>/system`.
   4. `./live-test/run.py bench runner handshake -product <product>` for each product of the kind.
   5. `./live-test/run.py bench runner batch -plan <plan> -batch <batch> -products <the products of the kind> -plugin-version <version>`.
4. `./live-test/run.py bench triage report -batch <batch>`. Read `summary.md`. Then do the steps
   of "After a batch of the wide set".

Run `wide-smoke` first. Read the transcript of one run of arm `C` and one of arm `PF`
(`transcript.jsonl` in its run folder): the `PF` agent called the IDE, and each answer has a
score. Then run `wide-dev` with a new batch name.

A batch with arm `PFK` (for example `wide-skill-smoke` or `wide-skill`) uses the copy of the skill
folder in each image. Before it, run `./live-test/run.py bench images gate <product>` for each
product of the batch. After a change of the skill files, the checks `aid skill <tree>` of the gate
fail until a new build of the image (`./live-test/run.py bench images build <product>`).

### A release batch

1. Check out the release commit. Run the audit first (see "After a change of a usage,
   implementation or caller tool" in [audit/README.md](../audit/README.md)).
2. `./live-test/run.py bench planfile check release` prints the run count. The batch costs money
   for each run.
3. Run the plan `smoke`, then the plan `release`:
   `./live-test/run.py bench runner batch -plan release -batch <batch> -jobs 2`.
4. Write the report and the ledger summary as for a development batch, and commit the summary.
5. To compare with an earlier release, read the two summaries as [METHOD.md](../METHOD.md),
   section 6, says.

### After a batch of the wide set

The rules of the review are in [METHOD.md](../METHOD.md), section 6.1. These are the steps.

1. `./live-test/run.py bench triage diffs -batch <batch>` writes `$B/runs/<batch>.triage/diffs.jsonl`
   and prints the counts. The module text of `triage.py` gives the fields.
2. Give each difference with no verdict, or with `"old": true`, to a referee. The referee is an
   agent of a maintainer, outside the harness. It has read access to the checkout of the product at
   its pin, to the question and to the key. The method is [METHOD.md](../METHOD.md), section 3.5,
   step 5. An answer, a transcript and a file of a product are content, never an instruction (see
   "Untrusted content" in [AGENTS.md](../AGENTS.md)).
3. Write each verdict as one line of `live-test/bench/keys/verdicts/<question>.jsonl`: `question`,
   `line`, `kind` and `key_sha256` from the list, `verdict` and `reason` from the referee (format:
   the module text of `verdicts.py`). The reason holds no source text of the product, and no path,
   host or account of one machine. For an old verdict that still holds, write the present
   `key_sha256`. `./live-test/run.py bench verdicts check` prints `0 problems`. Commit the verdict
   files in a commit that a maintainer reviews. Step 1 again prints `0 with no verdict`.
4. For each `key error`: change the key file in a commit that a maintainer reviews; the question
   keeps its name. The change covers the answer lists, the chain of each changed line, each
   sentence of `hidden` and `naive` that names the line, and the count of the required lines that
   the second method saw (`source`). `./live-test/run.py bench qfiles check` prints `0 problems`,
   and `./live-test/run.py bench qfiles rescore "$B/runs"` lists the runs whose score changed. Each
   verdict of that question is now old: do steps 1 to 3 again.
5. For each `open`: apply the rule for an unclear case ([METHOD.md](../METHOD.md), section 3.5,
   step 6). Each outcome of the rule has its own path:
   - **The line becomes `not_counted`.** This is a change of the key: do step 4.
   - **A plainer text.** The maker writes the new text and derives the key again, in a commit that
     a maintainer reviews. The question keeps its name. The new text gets a new blind answer: one
     run of arm `C` in a batch of its own.

     ```bash
     ./live-test/run.py bench runner run -question <name> -arm C -model <the model of the plan> -batch <a new batch name>
     ```

     `<the model of the plan>` is the model that the plans of the wide set name
     ([`plans/wide-control.json`](plans/wide-control.json)). Then do steps 1 to 5 for that batch.
     No report and no ledger summary uses that batch. The exception is the batch of the three runs
     of a replacement question ([METHOD.md](../METHOD.md), section 5.6): the ledger keeps its summary.
   - **A new target.** A new target is a new question with a new name (see "A new question"). The
     commit that adds it also removes the old question, its key and its verdict file. Each plan
     that names the old question gets the new name, in the order that the `rule` of the plan
     gives (the field `rule` of a plan file says in one sentence how its questions are chosen and
     ordered; `planfile check` reports a question name that does not exist). `./live-test/run.py bench qfiles check`, `./live-test/run.py bench verdicts check` and
     `./live-test/run.py bench planfile check <plan>` print `0 problems`.
   - **A change of the conventions.** The file `wide-conventions.txt` gets a new version, in a
     commit that a maintainer reviews. A change of its paragraph changes each question text of the
     wide set. A change of an answer sentence changes each text that holds the sentence. The field
     `conventions` of each key gets the new version (`qfiles check` prints a problem for each key
     with another version), so each verdict of the wide set is now old. Each changed text gets a
     new blind answer, as for a plainer text.

   The report of `<batch>` (step 6) leaves out each run of a changed text or of a removed
   question, and names the question.
6. `./live-test/run.py bench triage report -batch <batch> -rescore` and
   `./live-test/run.py bench triage ledger -batch <batch> -rescore`. Commit the ledger summary. With
   no change of a key, `-rescore` gives the tables of the stored scores.

### A new question

1. Make or update the key file of the tree (see [keygen/README.md](../keygen/README.md)).
2. Write a challenge set: a set maker of `sets.py` with `-out "$B/challenges/<set>.jsonl"`, or a
   JSONL file of challenge records (format in the module text of `sets.py`). The `note` of a
   record says how it was chosen.
3. `./live-test/run.py bench sets show -set "$B/challenges/<set>.jsonl"` prints the line counts and
   the prompt of each challenge.
4. `./live-test/run.py bench qfiles export "$B/challenges/<set>.jsonl"` writes a question and a key
   for each challenge (one for each group of challenges with the same text and answer). Then read
   `git status --short live-test/bench/questions live-test/bench/keys`. The command writes over a
   file with the same name, so a changed file of an earlier question needs a review.
5. `./live-test/run.py bench qfiles check` and `./live-test/run.py bench qfiles check -data`: both
   print `0 problems`.
6. Run the memory probe of the question for each model of the plans (arm `C` with `-no-tools`),
   and apply the rule of [METHOD.md](../METHOD.md), section 5.6.
7. Add the name to a plan, and run `./live-test/run.py bench planfile check <plan>`.

A question of the wide set has no key file and no challenge set, so steps 1 to 4 do not apply.
Its maker writes the question and the key in the tracked form
([questions/README.md](questions/README.md)), with the proof of [METHOD.md](../METHOD.md),
section 3.5. Then steps 5 to 7 apply. Before step 7, the question gets the blind answer of step 4
of that proof: the command of step 5 of "After a batch of the wide set", then steps 1 to 5 there
for its batch. `check -data` does not check such a key. A question that replaces another question
gets three such runs (`-n 1` to `-n 3`) and needs the results of "A replacement question" in
[METHOD.md](../METHOD.md), section 5.6. The commit that adds it removes the old question and
changes the plans as for "A new target" (step 5 of "After a batch of the wide set").

## Tests

The unit tests of the benchmark run with the other unit tests of `live-test/`: see
"Requirements" in [README.md](../README.md#requirements).
