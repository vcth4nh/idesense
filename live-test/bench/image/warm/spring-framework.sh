# The warm script of spring-framework. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The Gradle wrapper with the flags of the setup of spring-framework: the compile of each main source set (`classes`),
# then one test class of a small project (TestCompilerTests of spring-core-test), so that the Gradle home has each
# plugin and dependency of the gate check, which runs the same tasks. Gradle runs 4 workers. Each Kotlin compile runs
# the compiler of the build in a JVM of its own, which stops at the end of the task: the Gradle process has the Kotlin
# compiler of Gradle, which does not accept the serialization plugin of the build. With --no-daemon, the build daemon
# stops at the end of the build. The performance data folder of the JVMs stays in /tmp, and the warm step removes it.
# The script checks that the wrapper made no second distribution folder. The .gitignore of the tree names .gradle, the
# build folders and /.kotlin/.
(cd "$t" && ./gradlew --no-daemon --no-configuration-cache --no-build-cache --no-scan --max-workers=4 -Pkotlin.compiler.execution.strategy=out-of-process classes \
  :spring-core-test:test --tests org.springframework.core.test.tools.TestCompilerTests)
test "$(find /home/ubuntu/.gradle/wrapper/dists -mindepth 2 -maxdepth 2 -type d | wc -l)" -eq 1
