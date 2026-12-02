---
name: jetbrain-headless
description: Use when a JetBrains IDE (IntelliJ IDEA, GoLand, PyCharm, WebStorm, PhpStorm, RustRover) must run on a machine with no display or with no person at it, for example as the backend of an MCP server plugin such as IdeSense; when a project must open, index or get its SDK, interpreter, source roots, Gradle JVM or Maven model with no settings dialog; when a second IDE instance must not touch the first one; or when an IDE started with serverMode opens nothing, opens the wrong project, or does not stop.
---

# JetBrains IDE with no display

## Overview

A JetBrains IDE runs with no display in `serverMode`, the host mode of remote development.
No person clicks in the IDE. So each setting that a dialog gives comes from a file: the
`.idea/` folder of the project, or the config folder of the IDE.

`serverMode` is not "headless" for the platform: the IDE still checks the trust of a project.
Write each setting before the start.

The values in this skill come from the 2026.x IDEs on Linux.

## Quick reference

| Task | Action |
|---|---|
| Start | `systemd-run --user --scope --quiet --collect -- setsid --fork <app>/bin/<ide>.sh serverMode` |
| Choose the projects | `opened="true"` in `<config dir>/options/recentProjects.xml`, while the IDE is down |
| Trust a project | An entry in `<config dir>/options/trusted-paths.xml`, while the IDE is down |
| Know that the index is ready | 5 answers in a row with `isDumbMode: false` from `ide_index_status` (IdeSense) |
| Stop | SIGTERM to the JVM, never to the launcher, never SIGKILL |
| Save the project model | A graceful exit (`ide_restart` of IdeSense), not SIGTERM |
| Second instance | `<PRODUCT>_VM_OPTIONS=<file>` with four `-Didea.*.path` lines |
| Project settings | Files in `<project>/.idea/`, written before the first open |
| JDK by name | The JDK table of the IDE: `<config dir>/options/jdk.table.xml` |

The folders on Linux:
- `<config dir>` is `~/.config/JetBrains/<Product><version>`, for example `GoLand2026.3`.
- `<system dir>` is `~/.cache/JetBrains/<Product><version>`. The log is `<system dir>/log/idea.log`.
- `<app>` is the install folder. Toolbox installs go below `~/.local/share/JetBrains/Toolbox/apps/`.

## 1. Start the IDE

```bash
systemd-run --user --scope --quiet --collect -- setsid --fork <app>/bin/<ide>.sh serverMode
```

- `<ide>.sh` is `idea.sh`, `pycharm.sh`, `webstorm.sh`, `goland.sh`, `phpstorm.sh` or
  `rustrover.sh`.
- `setsid --fork` makes the IDE independent of the shell.
- `setsid` does not leave the cgroup of the shell. If systemd-oomd kills the unit of the shell,
  the IDE dies with it. The scope of `systemd-run` takes the IDE out of that unit. Use the
  scope on each machine with systemd.

**Projects.** A bare `serverMode` start opens each project that has `opened="true"` in
`<config dir>/options/recentProjects.xml`. To change the set, stop the IDE, change the marks,
and start it. A project path after `serverMode` opens only that project when no instance runs.
The IDE then restores no other project, and it ignores a second path.

**Trust.** The IDE checks the trust of each project. Add the project to
`<config dir>/options/trusted-paths.xml` while the IDE is down:

```xml
<application>
  <component name="Trusted.Paths">
    <option name="TRUSTED_PROJECT_PATHS">
      <map>
        <entry key="$USER_HOME$/src/myproject" value="true" />
      </map>
    </option>
  </component>
</application>
```

**The process.** The JVM is `<app>/jbr/bin/java`. Its command line has
`-Didea.paths.selector=<Product><version>` and `serverMode`. Find it with a pattern that does
not match your own shell: `pgrep -af 'paths\.selector=[G]oLand'`.

## 2. Wait for the index

With the IdeSense plugin, call `ide_index_status` with no `project_path` each 5 s. The index
is ready after 5 answers in a row with `isDumbMode: false`. One answer is not enough: the IDE
leaves dumb mode and enters it again between the passes of an open. An error or no answer
sets the count back to 0. With no project argument, `isDumbMode` is true when one open project
indexes.

Do not stop the IDE while it indexes. A stop then can damage the index.

## 3. Stop the IDE

1. Find the JVM (see "The process"). Note the PID of its child: `pgrep -P <JVM PID> -x dbus-monitor`.
2. Send SIGTERM to the JVM, and wait until the process is gone (allow 90 s).
3. Send SIGTERM to the noted `dbus-monitor` PID. This child does not end with the JVM.

- Never use SIGKILL on the JVM: the IDE saves its state at the shutdown.
- Do not stop only the launcher. The JVM can stay alive. A start after that only gives its
  arguments to the running JVM and opens nothing.
- Do not use `pkill -f` with a pattern that your own shell line holds: it can stop that shell.

**SIGTERM saves no project.** The project model of a Gradle or Maven import (the module files
in the system folder) gets written only at a project save. In `serverMode` a save can come
minutes after the sync, or never. A graceful exit saves each project: `ide_restart` of IdeSense
does it. After the first sync of a Gradle project, restart the IDE one time with `ide_restart`.
Else the next start can load an empty model, and the tools give empty results.

## 4. A second, isolated instance

Use it for a probe that can harm an IDE, for a check of the first-run defaults, or next to an
instance that does other work.

1. **Root.** Use a root folder with a short absolute path. The IDE opens a unix socket below
   its folders, and Linux limits a socket path to about 108 bytes.
2. **VM options.** Write `<root>/ide.vmoptions`:
   ```
   -Didea.config.path=<root>/config
   -Didea.system.path=<root>/system
   -Didea.plugins.path=<root>/plugins
   -Didea.log.path=<root>/log
   ```
   The launcher adds the file that `<PRODUCT>_VM_OPTIONS` names. Read the variable name from
   the launcher: `grep -o '\$[A-Z_]*_VM_OPTIONS' <app>/bin/<ide>.sh`. It is `IDEA_VM_OPTIONS`
   for IntelliJ IDEA, `WEBIDE_VM_OPTIONS` for WebStorm, and the product name for the others
   (`GOLAND_VM_OPTIONS`). A `<PRODUCT>_PROPERTIES` file does not set these paths.
3. **Config.** `cp -a <config dir> <root>/config`. In the copy:
   - Remove `.lock`.
   - Remove `options/recentProjects.xml`, else the instance opens the projects of the first one.
   - Add the new project to `options/trusted-paths.xml`.
   - For IdeSense: change `serverPort` in `options/mcp-plugin.xml` to a free port. With the
     same port the new server cannot bind, and each call goes to the first IDE.
4. **Plugins.** Unzip each custom plugin into `<root>/plugins`. The bundled plugins come from
   the install.
5. **Start:** `<PRODUCT>_VM_OPTIONS=<root>/ide.vmoptions setsid --fork <app>/bin/<ide>.sh serverMode <project>`.
6. **Prove it.** `pgrep -af 'idea.config.path=<root>/[c]onfig'` must find the new JVM, and
   `<root>/log/idea.log` must exist. Else stop the new process at once.
7. **Stop.** Find the JVM by its config path, never by the product name. Stop it as in
   section 3, and delete `<root>`.

**Trap: a wrong variable name.** With no path override, the new process uses the default
folders. It finds the first instance and hands the project to it. The first IDE then opens the
project or stalls on it. To repair, stop the new process (SIGKILL is safe here: it has no
state), delete the project folder, and restart the first IDE.

## 5. Set up a project through `.idea/`

Rules:
- Write the files before the first open, while no IDE has the project open. Never open one
  folder in two IDEs: both then write its `.idea/`.
- Write a file only when it is absent. Keep what the IDE wrote.
- GoLand, PyCharm, WebStorm and RustRover restore a project at the start only when the folder
  has `.idea/` with a module file. So write `modules.xml` and one `.iml` file.
- For exact content, open a copy of the project with no `.idea/` one time in an IDE with a
  window. Copy the files that the IDE writes.
- `$PROJECT_DIR$` is the project folder. `$MODULE_DIR$` is the folder that holds the `.idea/`
  of the module file, in these examples the project folder.

`.idea/modules.xml` (the same for each language):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="ProjectModuleManager">
    <modules>
      <module fileurl="file://$PROJECT_DIR$/.idea/myproject.iml" filepath="$PROJECT_DIR$/.idea/myproject.iml" />
    </modules>
  </component>
</project>
```

### Go (GoLand)

`.idea/myproject.iml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<module type="WEB_MODULE" version="4">
  <component name="Go" enabled="true" />
  <component name="NewModuleRootManager">
    <content url="file://$MODULE_DIR$" />
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
  </component>
</module>
```

`.idea/workspace.xml` sets the Go SDK. Put the output of `go env GOROOT` in the URL:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="GOROOT" url="file:///usr/local/go" />
</project>
```

GoLand indexes each module of the module graph that has a folder in the shared module cache.
Run `go mod download all` before the open, or the index misses modules.

### Rust (RustRover)

`.idea/workspace.xml` attaches the root `Cargo.toml` and names the folder of `cargo`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="CargoProjects">
    <cargoProject FILE="$PROJECT_DIR$/Cargo.toml" />
  </component>
  <component name="RustProjectSettings">
    <option name="toolchainHomeDirectory" value="/home/me/.cargo/bin" />
  </component>
</project>
```

- The module file (`type="EMPTY_MODULE"`) must list the source and test folders that
  RustRover writes at a first open. At a later open RustRover applies the module file after the
  Cargo sync. A module file with no source folder removes all roots.
- Install the `rust-src` component (`rustup component add rust-src`). RustRover resolves the
  standard library from it.
- `RUSTUP_TOOLCHAIN` in the environment of the IDE wins over `rust-toolchain.toml`.

### Python (PyCharm)

`.idea/myproject.iml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<module external.system.id="pyproject.toml" type="PYTHON_MODULE" version="4">
  <component name="NewModuleRootManager">
    <content url="file://$MODULE_DIR$">
      <sourceFolder url="file://$MODULE_DIR$/src" isTestSource="false" />
      <sourceFolder url="file://$MODULE_DIR$/tests" isTestSource="true" />
      <excludeFolder url="file://$MODULE_DIR$/.venv" />
    </content>
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
  </component>
</module>
```

- Make the environment at `<project>/.venv` before the first open (`uv sync`). PyCharm gives a
  module with no SDK the environment in `.venv`. Without `.venv`, the project has no
  interpreter.
- At each open PyCharm rebuilds the module from `pyproject.toml`. The attribute
  `external.system.id="pyproject.toml"` makes the rebuild keep the roots of this file.
- At the first open PyCharm writes the interpreter name, a path of the machine, to `misc.xml`
  and to the module file. Do not commit these files.

### JavaScript and TypeScript (WebStorm)

`.idea/myproject.iml`: one content root, with no source, test or excluded folder. WebStorm adds
`node_modules/` as a library root by itself.

```xml
<?xml version="1.0" encoding="UTF-8"?>
<module type="WEB_MODULE" version="4">
  <component name="NewModuleRootManager">
    <content url="file://$MODULE_DIR$" />
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
  </component>
</module>
```

Install the dependencies before the open. `npm ci --ignore-scripts` runs no script of the
project and no install script of a package.

### Java and Kotlin with Gradle (IntelliJ IDEA)

No module file is necessary: the Gradle sync makes the modules. `.idea/gradle.xml` links the
build:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="GradleMigrationSettings" migrationVersion="1" />
  <component name="GradleSettings">
    <option name="linkedExternalProjectsSettings">
      <GradleProjectSettings>
        <option name="externalProjectPath" value="$PROJECT_DIR$" />
        <option name="gradleJvm" value="#GRADLE_LOCAL_JAVA_HOME" />
        <option name="modules">
          <set>
            <option value="$PROJECT_DIR$" />
          </set>
        </option>
      </GradleProjectSettings>
    </option>
  </component>
</project>
```

- `#GRADLE_LOCAL_JAVA_HOME` takes the JDK from `java.home=<path>` in
  `<project>/.gradle/config.properties`. Write that file too. The Gradle import then adds the
  JDKs that the modules need to the JDK table by itself.
- A `gradleJvm` with a JDK name (for example `jbr-21`) needs a JDK with that name in the JDK
  table before the first open. Else the first sync fails, and the project has no module.
  For the name `jbr-21`, IntelliJ IDEA finds a JetBrains Runtime 21 in `~/.jdks/` by itself and
  adds it with that name.
- `.idea/misc.xml` with
  `<component name="ExternalStorageConfigurationManager" enabled="true" />` keeps the module
  files in the system folder, not in the project.
- After the first sync, restart one time with `ide_restart` (see section 3).

### Java with Maven (IntelliJ IDEA)

`.idea/misc.xml` names the root POM and the project JDK. IntelliJ IDEA starts a Maven sync at
the first open:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="ExternalStorageConfigurationManager" enabled="true" />
  <component name="MavenProjectsManager">
    <option name="originalFiles">
      <list>
        <option value="$PROJECT_DIR$/pom.xml" />
      </list>
    </option>
  </component>
  <component name="ProjectRootManager" version="2" project-jdk-name="21" project-jdk-type="JavaSDK" />
</project>
```

`project-jdk-name` is the name of a JDK in the JDK table of the IDE.

## 6. Settings outside `.idea/`

These settings belong to the IDE, not to the project. They are in `<config dir>/options/`.
Change them only while the IDE is down.

| File | Content |
|---|---|
| `trusted-paths.xml` | The trusted projects (section 1) |
| `recentProjects.xml` | The projects that a bare start opens (`opened="true"`) |
| `jdk.table.xml` | The JDKs and the SDKs by name |
| `mcp-plugin.xml` | The port of the IdeSense server (`serverPort`) |

To add a JDK to the table, add it one time in an IDE with a window, with the same config
folder. The IDE writes the class roots of the JDK into the entry.

## Common mistakes

| Symptom | Cause |
|---|---|
| A start opens nothing | A JVM of the same config still runs. Stop the JVM, not the launcher. |
| A start opens no project | No `opened="true"` mark, or the project has no `.idea/` with a module file |
| The project stays untrusted | No entry in `trusted-paths.xml`, or you wrote it while the IDE ran |
| A second instance changes the first IDE | A wrong `<PRODUCT>_VM_OPTIONS` name, so the default folders apply |
| The second instance does not start | A socket path longer than about 108 bytes |
| Empty results after a restart of a Gradle project | SIGTERM after the first sync, before a project save |
| The first Gradle sync fails | The `gradleJvm` name is not in the JDK table |
| RustRover loses all source roots | A module file with no source folder |
| PyCharm has no interpreter | No `.venv` before the first open |
| The index misses Go modules | The modules are not in the module cache |
