import org.jetbrains.changelog.Changelog
import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    id("java") // Java support
    alias(libs.plugins.kotlin) // Kotlin support
    alias(libs.plugins.kotlinSerialization) // Kotlin Serialization Plugin
    alias(libs.plugins.intelliJPlatform) // IntelliJ Platform Gradle Plugin
    alias(libs.plugins.changelog) // Gradle Changelog Plugin
    id("idea") // IDE project model
}

// Real-product checkouts are test data for the live-test harness, not part of this project.
idea {
    module {
        excludeDirs.add(file("live-test/real-products"))
    }
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

// Set the JVM language level used to build the project.
kotlin {
    jvmToolchain(21)
}

// Configure project's dependencies
repositories {
    // Gradle asks Maven Central first for each module. Maven Central has none of the modules of
    // this filter that this build uses; the repositories of `defaultRepositories()` serve them. A
    // request to Maven Central that gets the status 429 (Too Many Requests) fails the build (#474),
    // so these modules get no request there. `org.jetbrains.intellij.plugins:verifier-cli` stays:
    // only Maven Central serves it.
    mavenCentral {
        content {
            excludeGroup("com.jetbrains.intellij.platform")
            excludeGroup("com.jetbrains.intellij.java")
            excludeGroup("com.jetbrains.intellij.tools")
            excludeGroup("idea")
            excludeGroup("bundledModule")
            excludeGroup("bundledPlugin")
            // The compile-only modules of the CLion Nova adapters.
            excludeGroup("com.jetbrains.intellij.clion")
            excludeGroup("com.jetbrains.intellij.rider")
            excludeGroup("com.jetbrains.intellij.rd")
            excludeModule("com.jetbrains", "jbr-api")
            excludeModule("org.jetbrains.intellij.deps", "asm-all")
            excludeModule("org.jetbrains.intellij.deps.fastutil", "intellij-deps-fastutil")
        }
    }

    // IntelliJ Platform Gradle Plugin Repositories Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-repositories-extension.html
    intellijPlatform {
        defaultRepositories()
    }
}

// Dependencies are managed with Gradle version catalog - read more: https://docs.gradle.org/current/userguide/platforms.html#sub:version-catalog
dependencies {
    // Kotlinx Serialization
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jtoon)

    // Ktor Server (for custom MCP server with configurable port)
    implementation(libs.ktor.server.core) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
        exclude(group = "org.slf4j")
    }
    implementation(libs.ktor.server.cio) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
        exclude(group = "org.slf4j")
    }

    // CLion supplies these classes at runtime, behind the optional Nova module.
    compileOnly(libs.bundles.clion.nova) { isTransitive = false }

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.opentest4j)
    testImplementation(libs.mockk) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-bom")
    }

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        pluginVerifier()
        
        create(providers.gradleProperty("platformType"), providers.gradleProperty("platformVersion"))

        // Plugin Dependencies. Uses `platformBundledPlugins` property from the gradle.properties file for bundled IntelliJ Platform plugins.
        bundledPlugins(providers.gradleProperty("platformBundledPlugins").map { it.split(',') })

        // Plugin Dependencies. Uses `platformPlugins` property from the gradle.properties file for plugin from JetBrains Marketplace.
        plugins(providers.gradleProperty("platformPlugins").map { it.split(',') })

        // Module Dependencies. Uses `platformBundledModules` property from the gradle.properties file for bundled IntelliJ Platform modules.
        bundledModules(providers.gradleProperty("platformBundledModules").map { it.split(',') })

        testFramework(TestFrameworkType.Platform)
        // Brings in `LightJavaCodeInsightFixtureTestCase`, `IdeaTestUtil`, and
        // `DefaultLightProjectDescriptor` for Java-fixture tests that need a mock JDK.
        testFramework(TestFrameworkType.Plugin.Java)

    }
}

// Configure IntelliJ Platform Gradle Plugin - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-extension.html
intellijPlatform {
    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        // Extract the <!-- Plugin description --> section from README.md and provide for the plugin's manifest
        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"

            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md:\n$start ... $end")
                }
                subList(indexOf(start) + 1, indexOf(end)).joinToString("\n").let(::markdownToHTML)
            }
        }

        val changelog = project.changelog // local variable for configuration cache compatibility
        // Get the latest available change notes from the changelog file
        changeNotes = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            with(changelog) {
                renderItem(
                    (getOrNull(pluginVersion) ?: getUnreleased())
                        .withHeader(false)
                        .withEmptySections(false),
                    Changelog.OutputType.HTML,
                )
            }
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
        }
    }

    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        // The pluginVersion is based on the SemVer (https://semver.org) and supports pre-release labels, like 2.1.7-alpha.3
        // Specify pre-release label to publish the plugin in a custom Release Channel automatically. Read more:
        // https://plugins.jetbrains.com/docs/intellij/deployment.html#specifying-a-release-channel
        channels = providers.gradleProperty("pluginVersion")
            .map { listOf(it.substringAfter('-', "").substringBefore('.').ifEmpty { "default" }) }
    }

    pluginVerification {
        // IPGP 2.15+ adds INTERNAL_API_USAGES / OVERRIDE_ONLY_API_USAGES to the default
        // failureLevel; HierarchyTreeWalker's client-session machinery uses internal API
        // deliberately, so pin the pre-2.15 default to keep those as warnings.
        failureLevel = listOf(VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS)
        // The file gives the reason of each ignored problem.
        ignoredProblemsFile = layout.projectDirectory.file("gradle/verifier-ignored-problems.txt")
        ides {
            recommended()
            // Keep the explicitly supported compatibility range under verifier coverage.
            create("IU", "2025.3")
            // CI must use a published IDE release version, not a raw build number.
            // 2026.1 resolves correctly in JetBrains repositories and still keeps 261 as the baseline.
            create("IU", "2026.1")
            // This list is fixed and does not follow the JetBrains releases. Add each new
            // IntelliJ IDEA version here when JetBrains releases it.
            create("IU", "2026.2")
            create("IU", "2026.3")
        }
    }
}

// CLion loads backend components from the installed plugin's dotnet directory.
val novaProject = layout.projectDirectory.dir("src/dotnet/IdeSense.Nova")
val novaOutput = layout.buildDirectory.dir("nova")
val buildNovaBackend = tasks.register<Exec>("buildNovaBackend") {
    inputs.files(fileTree(novaProject) { include("*.cs", "*.csproj") })
    outputs.file(novaOutput.map { it.file("IdeSense.Nova.dll") })
    commandLine(
        providers.environmentVariable("DOTNET_HOST_PATH").getOrElse("dotnet"),
        "build", novaProject.file("IdeSense.Nova.csproj").asFile,
        "--configuration", "Release",
        "--output", novaOutput.get().asFile,
    )
}
tasks.prepareSandbox {
    dependsOn(buildNovaBackend)
    from(novaOutput.map { it.file("IdeSense.Nova.dll") }) { into("${rootProject.name}/dotnet") }
}

// Configure Gradle Changelog Plugin - read more: https://github.com/JetBrains/gradle-changelog-plugin
changelog {
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
}

tasks {
    wrapper {
        gradleVersion = providers.gradleProperty("gradleVersion").get()
    }

    // DocsDriftUnitTest reads these documents by path. They are inputs, so an edit of one of them
    // runs the test task again.
    test {
        inputs.files("README.md", "CHANGELOG.md", "docs/USAGE.md", "docs/ARCHITECTURE.md")
            .withPropertyName("pinnedDocs")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        // DocsDriftUnitTest compares this copy with the skill that ships with the plugin.
        inputs.dir("skills/idesense")
            .withPropertyName("skillCopy")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        // McpConstantsUnitTest compares McpConstants.SERVER_VERSION with the version of the build.
        systemProperty("idesense.pluginVersion", providers.gradleProperty("pluginVersion").get())
    }

    // McpConstants.SERVER_VERSION reads this resource. It gets the version of plugin.xml, so a
    // build with -PpluginVersion=<x> reports <x>.
    processResources {
        val pluginVersion = providers.gradleProperty("pluginVersion").get()
        inputs.property("pluginVersion", pluginVersion)
        filesMatching("idesense-version.txt") {
            expand("version" to pluginVersion)
        }
    }

    publishPlugin {
        dependsOn(patchChangelog)
    }

//    runIde {
//        jvmArgs("-Xmx20g", "-Xms1g")
//    }


}
