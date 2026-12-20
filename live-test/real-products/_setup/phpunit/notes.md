# phpunit

- Repository: https://github.com/sebastianbergmann/phpunit
- Pin: tag `13.3.1`, commit `fc024931d6ad047404e9d86536735923fe63a06b`, committed 2026-08-13
- License: BSD-3-Clause
- IDE: PhpStorm (port 29175)
- PHP: `composer.json` needs PHP 8.4.1 or later and six extensions. The expected rows were
  blessed with PHP 8.2. PhpStorm needs no PHP interpreter to index the product.
- Autoload: `classmap` of `src/` and `tests/_files`, not PSR-4.

## Setup

Run `bootstrap.sh`. It needs `php` on the `PATH` and composer 2: `composer` on the `PATH`, or
else the `composer.phar` of the mise tool `github:composer/composer`. It runs `composer install`
in the checkout, and it writes `.idea/modules.xml`, `.idea/phpunit.iml` and `.idea/php.xml`
when they are absent. The product ignores `.idea` and `vendor` in its own `.gitignore`.

- `composer.lock` is committed, and `composer install` never writes it.
  `--ignore-platform-reqs` skips the check of the PHP version and the extensions of the
  machine. The packages go to `vendor/` in the checkout.
- The product has three composer roots: the root, `build/scripts/phar-set-timestamps` and
  `tools/.phpstan`. The packages of the last two are committed in their `vendor/` folders.
- PhpStorm restores a project at its start only when the folder has IDE project files.
- The module file is the model that PhpStorm writes at the first open of the folder: one
  module with no source root and no test root, and each package folder of the three composer
  roots excluded (36 folders, read from `vendor/composer/installed.json` of each root). A
  restore adds no exclusion by itself.
- At each open, the composer sync of PhpStorm puts the same package folders on the PHP
  include path (`IncludePathApplier` in `idea.log`, one line for each of the three composer
  roots). So they are library roots. In 1 of 20 opens of 2026-11-22 the line of the root
  `vendor` folder did not come. The three rows that expect a file below the root `vendor`
  then failed, and the canary rows passed. See "Troubleshooting" in `live-test/README.md`.
  The line of the root `vendor` folder did not come again in one open of 2026-12-19 (start of
  PhpStorm at 19:42:18), in a run of all products: only the lines of `tools/.phpstan` and of
  `build/scripts/phar-set-timestamps` came, 23 s after the start. This time the canary row
  `canary-def-Differ-into-dependency` answered "Could not resolve symbol definition" for the
  whole readiness time, and the product stopped with `MISCONFIGURED` after 301 s. In the run of
  phpunit alone after it, the three lines came, and the product passed.
  In one open of 2026-11-27 the three `IncludePathApplier` lines came, but the canary row
  `canary-def-Timestamps-into-vendored` answered "Could not resolve symbol definition" each
  time: the harness tried the row again for the full time that it gives the canary rows after
  a switch (862 s in that run), and then the product stopped with `MISCONFIGURED`. `idea.log`
  of that start has `ProjectIndexableFilesFilterHealthCheck` "Following files are NOT
  indexable but they were found in filter", and its examples have a folder of
  `build/scripts/phar-set-timestamps/vendor`. The canary row
  `canary-def-Differ-into-dependency`, which resolves into the root `vendor` folder, passed.
  The next two runs of the product, each with a new start of PhpStorm, passed.
  The same fault came in one open of 2026-12-11 (start of PhpStorm at 17:48:50): the three
  `IncludePathApplier` lines came, the canary row gave the same answer for the full time (904 s
  in that run), and `idea.log` has the same `ProjectIndexableFilesFilterHealthCheck` line, 5
  minutes after the start. In the next run of the product, with a new start of PhpStorm, the
  canary rows passed. So after this `MISCONFIGURED`, run the product one more time.
  A third open with the fault came on the same day (start of PhpStorm at 19:48:01). In these
  three opens the canary row failed from its first try, about 30 s after the start.
  A fourth open with the fault came on 2026-12-19 (start of PhpStorm at 18:45:15), in a run of
  all products. The canary row failed from its first try, and the product stopped after 302 s
  (the readiness time of phpunit is 300 s, see below). The harness then restarted PhpStorm for
  the next product, 5 minutes after the start and before the health check of that session ran.
  So `idea.log` has no `ProjectIndexableFilesFilterHealthCheck` line for it. The run of phpunit
  alone after it passed.
  A fifth open with the fault came on 2026-12-20 (start of PhpStorm at 07:57:48), in a run of
  all products: the product stopped after 308 s, and the run of phpunit alone after it passed.
  Two more came on the same day (starts of PhpStorm at 10:09:43 and 12:19:24), each in a run of
  all products. A run of all products between them (start of PhpStorm at 11:15:48) had no fault
  at phpunit.
  On 2026-12-11, 2026-12-19 and 2026-12-20, 10 runs of all products ran with the canary gate.
  In 7 of them phpunit stopped with `MISCONFIGURED`: 6 times with this fault, and 1 time with
  the absent line of the root `vendor` folder (see above). No run of phpunit alone on these
  days had one of the two. In a run of all products, phpunit is the first PHP product after
  the Python products. The harness restarts PyCharm, to close the last Python product, and
  then starts PhpStorm with phpunit: in these 7 opens, PyCharm started 31 to 37 s before
  PhpStorm. A run of phpunit alone restarts only PhpStorm. But in the run of 2026-12-20 with no
  fault, PyCharm also started 31 s before PhpStorm. So the start of PyCharm directly before
  the start of PhpStorm is not enough for the faults, and their cause is not established.
- The same fault can also start later in a session (seen on 2026-12-11 with direct calls of the
  canary row `canary-def-Timestamps-into-vendored`). PhpStorm writes the line of
  `ProjectIndexableFilesFilterHealthCheck` 5 minutes after its start. In one session the row
  resolved 10 s after the start. The line of that session had "Errors count: 30" and an example
  below `build/scripts/phar-set-timestamps/vendor`. From then on the row answered "Could not
  resolve symbol definition" (9 calls in 3 minutes), and `canary-def-Differ-into-dependency`
  still resolved. An `--open-product phpunit` for a product that is open makes no restart, and
  it did not repair the session. In the next session, after a new start, the row resolved 22 s
  after the start. The line of that session had "Errors count: 4" and no file of the product,
  and the row still resolved after it. Why a start gets the line with the folder is not
  established. In no observation did a wait repair the session. For this reason
  `readyTimeoutSeconds` of phpunit is 300 in `products.json`, not the 900 of the other
  products: the product stops with `MISCONFIGURED` after 5 minutes, and the next run of the
  product makes a new start.
- The composer sync sets the language level from `composer.json` (8.4). At a first open, the
  check of the used language features of PhpStorm can set 8.5 before the sync, because one
  test file uses the pipe operator. `php.xml` fixes 8.4 and turns that check off.

Times on 2026-11-12: the first `composer install` took 29 s with the downloads. With a warm
composer cache the bootstrap runs in 4 s, and a second run takes 2 s.

## Library files in the expected rows

A file of `vendor/` is a file of the checkout, so a row keeps its path and its line. A
bundled stub file keeps only its base name.

| Row | File | Decided by |
|---|---|---|
| `canary-def-Differ-into-dependency` | `vendor/sebastian/diff/src/Differ.php` | `composer.lock`: sebastian/diff 9.0.0 |
| `def-OriginalExporter-via-alias` | `vendor/sebastian/exporter/src/Exporter.php` | `composer.lock`: sebastian/exporter 8.2.1 |
| `find-class-Version-libraries-scope` | `vendor/sebastian/version/src/Version.php`, `vendor/phar-io/version/src/Version.php`, `vendor/phpunit/php-code-coverage/src/Version.php` | `composer.lock`: sebastian/version 7.0.0, phar-io/version 3.2.1, phpunit/php-code-coverage 14.3.0 |
| `find-file-Facade.php-libraries-scope` | `vendor/phpunit/php-file-iterator/src/Facade.php` and three `Facade.php` below `vendor/phpunit/php-code-coverage/src/Report` | `composer.lock`: phpunit/php-file-iterator 7.0.1, phpunit/php-code-coverage 14.3.0 |
| `canary-def-Timestamps-into-vendored` | `build/scripts/phar-set-timestamps/vendor/seld/phar-utils/src/Timestamps.php` | the pin: the folder is committed (seld/phar-utils 1.2.2 in the `composer.lock` of that root) |
| `def-count-into-stubs` | `standard_8.php` | the PHP stubs that the PhpStorm build bundles |
| `hier-super-MockObjectTest`, `super-UnaryOperator.count` | `Core_c.php` | the PHP stubs that the PhpStorm build bundles |

The language level is in `.idea/php.xml` of the bootstrap: `php_language_level="8.4"` and
`suggestChangeDefaultLanguageLevel` false.

## Measured

PhpStorm 2026.2 (PS-262.8665.325), `-Xmx2048m`, plugin 2.1.1-dev.12, 2026-11-12.

| Item | Value |
|---|---|
| Switch: stop PhpStorm, mark the projects, start, all projects listed | 11 s |
| Ready after the switch, first open | 20 s |
| First indexing: 4,803, 834, 21, 334 and 6,806 files | 23 s |
| PHP fixture rows while `phpunit` is open | 116 passed (116 before the open) |
| Resident memory of PhpStorm, `php` fixture plus `phpunit` | 2832 MB |
| Used heap after a full collection, after the open | 276 MB |

The used heap stays far below 1200 MB (60% of the limit), so PhpStorm keeps `-Xmx2048m`.

A next open takes 11 s for the switch and 0 s to readiness.

## Import check

Done on 2026-11-12 with plugin 2.1.1-dev.12. The product is accepted.

| Call | Result |
|---|---|
| `ide_find_class`, query `TestResult` | 2 classes |
| `ide_find_definition`, `src/Util/DifferBuilder.php:31:20` | the constructor of `Differ`, `vendor/sebastian/diff/src/Differ.php:38` |
| `ide_find_usages` of `TestCase`, `pageSize` 100 | 100 usages, `totalCollected` 500, `truncated` true |
| `ide_type_hierarchy`, subtypes of `TestCase` | 1,429 subtypes on the first open |
| `ide_file_structure`, `src/Runner/TestResult/TestResult.php` | a structure of 136 lines |

Comparison with PhpStorm itself. A second PhpStorm with a window opened a copy of the pin
with no `.idea` folder, so that PhpStorm made the project model by itself:

- The model of PhpStorm is the model of the bootstrap: the same module file and the same 36
  excluded folders. A restore of the bootstrap files gives the same model.
- Go to Declaration at `src/Util/DifferBuilder.php:31:20` opens the constructor of `Differ` in
  `vendor/sebastian/diff/src/Differ.php`. The tool gives the same.

Project model facts that the probe rows rely on:

- `vendor/` itself is no excluded folder: only its package folders and `vendor/composer` are.
- Canary rows: 4. `canary-def-Differ-into-dependency` pins the include path of the root
  composer packages, `canary-find-class-TestFinishedSubscriber` the project index, and
  `canary-find-file-Differ.php` the excluded package folders (no `vendor/` file in the
  project scope). `canary-def-Timestamps-into-vendored` pins the nested composer root
  `build/scripts/phar-set-timestamps`: PhpStorm attaches it about 5 s after it reports smart
  mode, so the gate waits for it.
- The PHP outline shows the default values of properties and parameters, the values of
  constants and of enum cases, and no attribute. Only the structure row of a file with no such
  value is an `exact` row.

The notes on the results of the rows, the phar files and the parked rows are in
[../../_snapshots/phpunit/GROUND-TRUTH.md](../../_snapshots/phpunit/GROUND-TRUTH.md).
