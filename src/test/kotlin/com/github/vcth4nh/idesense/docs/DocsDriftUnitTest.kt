package com.github.vcth4nh.idesense.docs

import com.github.vcth4nh.idesense.constants.SchemaConstants
import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.settings.McpSettings
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.McpTool
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.intelligence.GetDiagnosticsTool
import com.github.vcth4nh.idesense.tools.navigation.CallHierarchyTool
import com.github.vcth4nh.idesense.tools.navigation.DataFlowTool
import com.github.vcth4nh.idesense.tools.navigation.FileStructureTool
import com.github.vcth4nh.idesense.tools.navigation.FindClassTool
import com.github.vcth4nh.idesense.tools.navigation.FindDefinitionTool
import com.github.vcth4nh.idesense.tools.navigation.FindFileTool
import com.github.vcth4nh.idesense.tools.navigation.FindImplementationsTool
import com.github.vcth4nh.idesense.tools.navigation.FindSuperMethodsTool
import com.github.vcth4nh.idesense.tools.navigation.FindSymbolTool
import com.github.vcth4nh.idesense.tools.navigation.FindUsagesTool
import com.github.vcth4nh.idesense.tools.navigation.ReadFileTool
import com.github.vcth4nh.idesense.tools.navigation.TypeHierarchyTool
import com.github.vcth4nh.idesense.tools.project.GetIndexStatusTool
import com.github.vcth4nh.idesense.tools.project.InstallPluginTool
import com.github.vcth4nh.idesense.tools.project.RestartIdeTool
import com.github.vcth4nh.idesense.tools.project.SyncFilesTool
import com.github.vcth4nh.idesense.tools.refactoring.MoveFileTool
import com.github.vcth4nh.idesense.tools.refactoring.RenameSymbolTool
import junit.framework.TestCase
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Pure unit test (no platform) that pins the docs to code-derived facts.
 * SSOT: ToolNames.ALL (names), McpSettings disabledTools (enabled-state), inputSchema (params).
 * Parsing is STRUCTURAL (one uniform locus per catalog); prose mentions are ignored by construction,
 * so this test needs NO per-token exclusion allowlist.
 */
class DocsDriftUnitTest : TestCase() {

    private val repoRoot: File = locateRepoRoot()
    private val skillDir = File(repoRoot, "src/main/resources/skill/idesense")

    private fun locateRepoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        check(File(dir, "settings.gradle.kts").exists()) {
            "Could not locate repo root from user.dir=${System.getProperty("user.dir")}"
        }
        return dir
    }

    private fun read(relPath: String): String {
        val f = File(repoRoot, relPath)
        check(f.exists()) { "Doc not found: ${f.absolutePath}" }
        return f.readText()
    }

    private fun readSkill(name: String): String {
        val f = File(skillDir, name)
        check(f.exists()) { "Skill doc not found: ${f.absolutePath}" }
        return f.readText()
    }

    private val allTools: Set<String> = ToolNames.ALL.toSet()
    private val disabled: Set<String> = McpSettings.State().disabledTools.toSet()
    private val enabled: Set<String> = allTools - disabled

    private fun allToolInstances(): List<McpTool> = listOf(
        FindUsagesTool(), FindDefinitionTool(), TypeHierarchyTool(), CallHierarchyTool(),
        FindImplementationsTool(), FindSymbolTool(), FindSuperMethodsTool(), FileStructureTool(),
        FindClassTool(), FindFileTool(), ReadFileTool(), GetDiagnosticsTool(),
        ExplainSymbolTool(), GetIndexStatusTool(), SyncFilesTool(), InstallPluginTool(),
        RestartIdeTool(), RenameSymbolTool(), MoveFileTool(), DataFlowTool()
    )

    private fun schemaProps(tool: McpTool): Set<String> =
        tool.inputSchema[SchemaConstants.PROPERTIES]?.jsonObject?.keys ?: emptySet()

    private val headingToken = Regex("""(?m)^#{2,}\s+(ide_[a-z_]+)""")
    private val tableCol1Tool = Regex("""(?m)^\|\s*`(ide_[a-z_]+)`""")
    private val paramRow = Regex("""(?m)^\|\s*`([A-Za-z_][A-Za-z0-9_]*)`\s*\|""")
    private val paramAliases = setOf("limit", "maxResults", "cursor")

    private fun headingSet(md: String) = headingToken.findAll(md).map { it.groupValues[1] }.toSet()
    private fun tableToolSet(md: String) = tableCol1Tool.findAll(md).map { it.groupValues[1] }.toSet()

    fun testCanonicalCounts() {
        assertEquals("Expected 20 tools in ToolNames.ALL", 20, allTools.size)
        assertEquals(
            "Default-disabled set must be exactly the mutating tools plus ide_read_file (analysis-only default, #72)",
            setOf(
                ToolNames.INSTALL_PLUGIN, ToolNames.RESTART_IDE, ToolNames.READ_FILE,
                ToolNames.REFACTOR_RENAME, ToolNames.REFACTOR_MOVE
            ),
            disabled
        )
        assertEquals("Every tool must be instantiable for schema introspection",
            allTools, allToolInstances().map { it.name }.toSet())
    }

    fun testUsageDocumentsEveryTool() {
        assertEquals("USAGE.md per-tool headings must equal the canonical tool set",
            allTools, headingSet(read("docs/USAGE.md")))
    }

    fun testReadmeCuratedSubset() {
        val readme = tableToolSet(read("README.md"))
        assertTrue("README table lists unknown tool(s): ${readme - allTools}", (readme - allTools).isEmpty())
        assertTrue("README table missing enabled tool(s): ${enabled - readme}", (enabled - readme).isEmpty())
    }

    fun testToolsReferenceCuratedSubset() {
        val ref = headingSet(readSkill("references/tools-reference.md"))
        assertTrue("tools-reference lists unknown tool(s): ${ref - allTools}", (ref - allTools).isEmpty())
        assertTrue("tools-reference missing enabled tool(s): ${enabled - ref}", (enabled - ref).isEmpty())
    }

    fun testSkillTriggerEqualsEnabled() {
        val skill = readSkill("SKILL.md")
        val frontmatter = skill.substringAfter("---").substringBefore("---")
        val triggerTokens = Regex("""ide_[a-z_]+""").findAll(frontmatter).map { it.value }.toSet()
        assertEquals("SKILL.md frontmatter trigger list must equal the enabled tool set",
            enabled, triggerTokens)
    }

    fun testArchitectureMechanismRowPerTool() {
        assertEquals("ARCHITECTURE.md mechanism table must have one row per tool",
            allTools, tableToolSet(read("docs/ARCHITECTURE.md")))
    }

    fun testUsageParamsSubsetOfSchema() {
        val usage = read("docs/USAGE.md")
        val byName = allToolInstances().associateBy { it.name }
        val sections = headingToken.findAll(usage).toList()
        val problems = mutableListOf<String>()
        for (i in sections.indices) {
            val name = sections[i].groupValues[1]
            val tool = byName[name] ?: continue
            val start = sections[i].range.last + 1
            val end = if (i + 1 < sections.size) sections[i + 1].range.first else usage.length
            val body = usage.substring(start, end)
            val documented = paramRow.findAll(body).map { it.groupValues[1] }.toSet()
            val allowed = schemaProps(tool) + paramAliases
            val phantom = documented - allowed
            if (phantom.isNotEmpty()) problems += "$name documents non-schema params: $phantom"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    fun testUsageDocumentsEverySchemaParam() {
        // COMMON: params documented in a shared section of USAGE.md that are not repeated in
        // per-tool tables, so their absence from a tool's per-tool section is expected.
        //
        // Only "project_path" qualifies: USAGE.md has a dedicated "Common Parameters" section
        // (before the per-tool headings) that documents it as applying to *all* tools, and
        // indeed every tool schema includes it.  The "Position Parameters" subsection documents
        // file/line/column, but those are NOT present in every tool's schema (e.g.
        // ide_index_status, ide_restart have no positional params), so they
        // cannot be excluded — the per-tool section for tools that *do* have them must list them.
        val COMMON = setOf("project_path")

        val usage = read("docs/USAGE.md")
        val byName = allToolInstances().associateBy { it.name }
        val sections = headingToken.findAll(usage).toList()
        val problems = mutableListOf<String>()
        for (i in sections.indices) {
            val name = sections[i].groupValues[1]
            val tool = byName[name] ?: continue
            val start = sections[i].range.last + 1
            val end = if (i + 1 < sections.size) sections[i + 1].range.first else usage.length
            val body = usage.substring(start, end)
            val documented = paramRow.findAll(body).map { it.groupValues[1] }.toSet()
            val missing = schemaProps(tool) - documented - COMMON
            if (missing.isNotEmpty()) problems += "$name missing documented params: $missing"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    fun testToolsReferenceHasReturnsPerTool() {
        val ref = readSkill("references/tools-reference.md")
        val sections = headingToken.findAll(ref).toList()
        val missing = mutableListOf<String>()
        for (i in sections.indices) {
            val name = sections[i].groupValues[1]
            if (name !in allTools) continue
            val start = sections[i].range.last + 1
            val end = if (i + 1 < sections.size) sections[i + 1].range.first else ref.length
            val body = ref.substring(start, end)
            if (!body.contains("Returns", ignoreCase = true)) missing += name
        }
        assertTrue("tools-reference.md tools missing a Returns block: $missing", missing.isEmpty())
    }

    /** The documents name the wait limit for smart mode with the value of the constant (#267). */
    fun testIndexWaitLimitMatchesTheConstant() {
        val seconds = (AbstractMcpTool.INDEX_WAIT_LIMIT_MS / 1000).toString()
        val inText = Regex("""`index_not_ready` when the wait comes to (\d+) seconds""")
        val inArchitecture = Regex("""`INDEX_WAIT_LIMIT_MS` \((\d+) s\)""")
        listOf(
            "docs/USAGE.md" to inText.findAll(read("docs/USAGE.md")),
            "SKILL.md" to inText.findAll(readSkill("SKILL.md")),
            "docs/ARCHITECTURE.md" to inArchitecture.findAll(read("docs/ARCHITECTURE.md")),
        ).forEach { (doc, matches) ->
            val values = matches.map { it.groupValues[1] }.toList()
            assertTrue("$doc names no wait limit", values.isNotEmpty())
            assertEquals("The wait limit in $doc", values.map { seconds }, values)
        }
    }

    /** The documents name the wait limit for the C/C++ symbols of CLion Nova with the value of the constant. */
    fun testSearchEngineWaitLimitMatchesTheConstant() {
        val seconds = (AbstractMcpTool.SEARCH_ENGINE_WAIT_LIMIT_MS / 1000).toString()
        listOf(
            "docs/USAGE.md" to Regex("""wait\s+at\s+most\s+(\d+)\s+seconds\s+for\s+the\s+end\s+of\s+this\s+load""")
                .findAll(read("docs/USAGE.md")),
            "docs/ARCHITECTURE.md" to Regex("""`SEARCH_ENGINE_WAIT_LIMIT_MS`\s+\((\d+) s\)""")
                .findAll(read("docs/ARCHITECTURE.md")),
        ).forEach { (doc, matches) ->
            val values = matches.map { it.groupValues[1] }.toList()
            assertTrue("$doc names no wait limit for the C/C++ symbols", values.isNotEmpty())
            assertEquals("The wait limit for the C/C++ symbols in $doc", values.map { seconds }, values)
        }
    }

    /**
     * The changelog plugin merges two sections of one version, and the build takes the change
     * notes of the plugin from the section of `pluginVersion` (`changeNotes` in build.gradle.kts).
     * A second heading of a version thus puts its text into the change notes of that version.
     */
    fun testChangelogVersionHeadingsAreUnique() {
        val versions = Regex("""(?m)^## \[(.+?)\]""").findAll(read("CHANGELOG.md")).map { it.groupValues[1] }.toList()
        assertTrue("CHANGELOG.md has no heading '## [Unreleased]'", "Unreleased" in versions)
        val duplicates = versions.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertTrue("CHANGELOG.md has more than one heading for version(s): $duplicates", duplicates.isEmpty())
    }

    /** `skills/idesense` is a copy of the skill that ships with the plugin: the two folders hold equal files. */
    fun testSkillsFolderCopyEqualsTheShippedSkill() {
        fun files(dir: File) = dir.walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
        val shipped = files(skillDir)
        val copy = files(File(repoRoot, "skills/idesense"))
        assertEquals("The file lists of skills/idesense and of the shipped skill differ", shipped.keys, copy.keys)
        for ((path, text) in shipped) {
            assertTrue("skills/idesense/$path differs from the shipped file: copy the shipped file again", text == copy[path])
        }
    }
}
