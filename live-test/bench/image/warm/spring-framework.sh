# The warm script of spring-framework. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The Gradle wrapper with the flags of the setup of spring-framework. The init script of the setup
# (resolve-dependencies.init.gradle, task resolveDependenciesForIde) resolves the compile and runtime classpaths of each
# source set of each module, main and test, with their artifacts. The xjc task of spring-oxm generates the JAXB classes
# of its tests, with a tool classpath that the init script does not resolve. Then the compile of each main source set
# (`classes`), and one test class of spring-core-test and one of spring-core, so that the Gradle home has each plugin
# and dependency of the gate check, which runs the same tasks. The test of spring-core compiles the test code and the
# test fixtures of spring-core; the test code of the other modules compiles at their first test. Gradle runs 4
# workers. Each Kotlin compile runs the compiler of the build in a JVM of its own, which stops at the end of the task:
# the Gradle process has the Kotlin compiler of Gradle, which does not accept the serialization plugin of the build.
# With --no-daemon, the build daemon stops at the end of the build. The performance data folder of the JVMs stays in
# /tmp, and the warm step removes it.
# Then the checks: each module of dependencies.lock of the setup is in the Gradle home, as the setup of the host checks
# its modules against that lock, and the wrapper made no second distribution folder. At the end the script removes the
# files of the build in the Gradle home that are no cache: the stored build scan, the Kotlin build statistics, the
# temporary files and the logs of the daemon. The .gitignore of the tree names .gradle, the build folders and /.kotlin/.
(cd "$t" && ./gradlew --no-daemon --no-configuration-cache --no-build-cache --no-scan --max-workers=4 -Pkotlin.compiler.execution.strategy=out-of-process \
  -I /tmp/setup/resolve-dependencies.init.gradle resolveDependenciesForIde classes :spring-oxm:xjc \
  :spring-core-test:test --tests org.springframework.core.test.tools.TestCompilerTests \
  :spring-core:test --tests org.springframework.util.StringUtilsTests)
missing="$(while IFS=: read -r g m v; do [ -d "/home/ubuntu/.gradle/caches/modules-2/files-2.1/$g/$m/$v" ] || echo "$g:$m:$v"; done < /tmp/setup/dependencies.lock)"
if [ -n "$missing" ]; then echo "modules of dependencies.lock that are not in the Gradle home:" >&2; echo "$missing" >&2; exit 1; fi
test "$(find /home/ubuntu/.gradle/wrapper/dists -mindepth 2 -maxdepth 2 -type d | wc -l)" -eq 1
rm -rf /home/ubuntu/.gradle/build-scan-data /home/ubuntu/.gradle/kotlin-profile /home/ubuntu/.gradle/.tmp
rm -f /home/ubuntu/.gradle/daemon/*/daemon-*.out.log
