package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.FindUsagesResult
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.COUNT_LIMIT
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.MAX_LISTED
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Platform tests of the note of ide_find_usages for a method whose name is the whole text of a
 * string literal in the search scope (#425), with Java and Kotlin sources.
 */
class FindUsagesNameInStringNoteTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    private val callSentence =
        "(for example by reflection or through a framework), and such calls are not in the result."

    // The literal of CAN_ACCESS is at 4:38. LABEL and SHARE only contain a name, and the comment
    // has two names: none of them counts.
    private fun addPolicy() {
        myFixture.addFileToProject("canaccess/AlbumPolicy.java", """
            package canaccess;

            class AlbumPolicy {
                static final String CAN_ACCESS = "canAccess";
                static final String LABEL = "canAccess,album";
                static final String SEE = "canSee";
                static final String GATE = "Gate";
                static final String SHARE = "canShare,album";

                boolean canSee;

                // canAccess and canShare are abilities of the gate.
                boolean canAccess(String user) { return user != null; }

                boolean canEdit(String user) { return false; }

                boolean canShare(String user) { return false; }
            }
        """.trimIndent())
        myFixture.addFileToProject("canaccess/Gate.java", """
            package canaccess;

            class Gate {
                boolean check(String ability) { return true; }

                boolean run(AlbumPolicy policy) {
                    return check(AlbumPolicy.CAN_ACCESS) && policy.canAccess("user") && policy.canEdit("user")
                        && policy.canShare("user") && policy.canSee;
                }
            }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    private val canAccessNote =
        "1 string literal in the search scope holds exactly the name 'canAccess': " +
            "canaccess/AlbumPolicy.java:4:38 (the value of canaccess.AlbumPolicy#CAN_ACCESS). " +
            "Code can call 'canAccess' through this string $callSentence " +
            "ide_find_usages on canaccess.AlbumPolicy#CAN_ACCESS shows where its string goes."

    /** The first page of ide_find_usages for the name anchor [symbol]. */
    private fun findUsagesOf(symbol: String): FindUsagesResult = runBlocking {
        val result = FindUsagesTool().execute(project, buildJsonObject { put("symbol", symbol) })
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        json.decodeFromString<FindUsagesResult>(text)
    }

    // (a) The note names the literal and the constant that holds it. The rows do not change.
    fun testJavaConstantWithTheNameOfTheMethodGivesTheNote() {
        addPolicy()

        val result = findUsagesOf("canaccess.AlbumPolicy#canAccess")

        assertEquals(listOf(canAccessNote), result.notes)
        assertEquals(listOf("canaccess/Gate.java:7:56"), result.usages.map { "${it.file}:${it.line}:${it.column}" })
    }

    // (b) No string literal holds the name canEdit: no note.
    fun testAMethodWhoseNameNoLiteralHoldsGetsNoNote() {
        addPolicy()

        assertNull(findUsagesOf("canaccess.AlbumPolicy#canEdit").notes)
        assertEquals(listOf(canAccessNote), findUsagesOf("canaccess.AlbumPolicy#canAccess").notes)
    }

    // (c) A literal that only contains the name, and a comment with the name: no note.
    fun testALiteralThatOnlyContainsTheNameAndACommentGiveNoNote() {
        addPolicy()

        assertNull(findUsagesOf("canaccess.AlbumPolicy#canShare").notes)
        assertEquals(listOf(canAccessNote), findUsagesOf("canaccess.AlbumPolicy#canAccess").notes)
    }

    // (d) The search stops at COUNT_LIMIT literals, and the note lists MAX_LISTED of them.
    fun testTheCountLimit() {
        val count = COUNT_LIMIT + 2
        myFixture.addFileToProject("door/Door.java", """
            package door;

            class Door {
                void open() {}
            }
        """.trimIndent())
        // One literal on each line from line 5 on, at column 9.
        myFixture.addFileToProject("door/Names.java", buildString {
            append("package door;\n\nclass Names {\n")
            append("    String[] ALL = {\n")
            repeat(count) { append("        \"open\",\n") }
            append("    };\n}\n")
        })
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val listed = List(MAX_LISTED) { "door/Names.java:${it + 5}:9" }.joinToString(", ")
        assertEquals(
            listOf(
                "At least $COUNT_LIMIT string literals in the search scope hold exactly the name 'open', among them $listed. " +
                    "Code can call 'open' through such a string $callSentence " +
                    "The code at each position shows where the string goes."
            ),
            findUsagesOf("door.Door#open").notes
        )
    }

    // (e) A field or a class as the target: no note, also when a literal holds its name.
    fun testAFieldOrAClassGetsNoNote() {
        addPolicy()

        assertNull(findUsagesOf("canaccess.AlbumPolicy#canSee").notes)
        assertNull(findUsagesOf("canaccess.Gate").notes)
        assertEquals(listOf(canAccessNote), findUsagesOf("canaccess.AlbumPolicy#canAccess").notes)
    }

    // A literal that the result lists as a usage does not count: the Java plugin gives the literal
    // of getDeclaredMethod a reference to the method.
    fun testALiteralThatIsAUsageDoesNotCount() {
        val text = """
            package reflect;

            class Printer {
                static final String CAN_PRINT = "canPrint";

                boolean canPrint() { return true; }

                Object method() throws Exception { return Printer.class.getDeclaredMethod("canPrint"); }
            }
        """.trimIndent()
        myFixture.addFileToProject("reflect/Printer.java", text)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val usageColumn = text.lines()[7].indexOf("\"canPrint\"") + 2

        val result = findUsagesOf("reflect.Printer#canPrint")

        assertEquals(listOf("reflect/Printer.java:8:$usageColumn"), result.usages.map { "${it.file}:${it.line}:${it.column}" })
        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'canPrint': " +
                    "reflect/Printer.java:4:37 (the value of reflect.Printer#CAN_PRINT). " +
                    "Code can call 'canPrint' through this string $callSentence " +
                    "ide_find_usages on reflect.Printer#CAN_PRINT shows where its string goes."
            ),
            result.notes
        )
    }

    // A literal of a library file gets its file name and no path, as in the other notes, and it
    // comes after the literal of the project.
    fun testALiteralOfALibraryFileGetsItsFileName() {
        addPolicy()
        val dir = FileUtil.createTempDirectory("names", null)
        File(dir, "names/Router.java").apply {
            parentFile.mkdirs()
            writeText("package names;\n\nclass Router {\n    String ability() { return \"canAccess\"; }\n}\n")
        }
        val root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir)!!
        val library = PsiTestUtil.addProjectLibrary(module, "names", emptyList(), listOf(root))
        try {
            IndexingTestUtil.waitUntilIndexesAreReady(project)

            val result = runBlocking {
                FindUsagesTool().execute(project, buildJsonObject {
                    put("symbol", "canaccess.AlbumPolicy#canAccess")
                    put("scope", "project_and_libraries")
                })
            }
            val notes = json.decodeFromString<FindUsagesResult>((result.content.first() as ContentBlock.Text).text).notes

            assertEquals(
                listOf(
                    "2 string literals in the search scope hold exactly the name 'canAccess': " +
                        "canaccess/AlbumPolicy.java:4:38 (the value of canaccess.AlbumPolicy#CAN_ACCESS), Router.java, library. " +
                        "Code can call 'canAccess' through such a string $callSentence " +
                        "ide_find_usages on canaccess.AlbumPolicy#CAN_ACCESS shows where its string goes."
                ),
                notes
            )
        } finally {
            PsiTestUtil.removeLibrary(module, library)
            FileUtil.delete(dir)
        }
    }

    // (f) Kotlin: a top-level constant holds the name of the function.
    fun testKotlinConstantWithTheNameOfTheFunctionGivesTheNote() {
        myFixture.addFileToProject("kaccess/KPolicy.kt", """
            package kaccess

            const val CAN_ACCESS = "canAccess"

            class KPolicy {
                fun canAccess(user: String?): Boolean = user != null
            }

            fun gate(policy: KPolicy): Boolean = policy.canAccess("user")
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'canAccess': " +
                    "kaccess/KPolicy.kt:3:24 (the value of kaccess.KPolicyKt#CAN_ACCESS). " +
                    "Code can call 'canAccess' through this string $callSentence " +
                    "ide_find_usages on kaccess.KPolicyKt#CAN_ACCESS shows where its string goes."
            ),
            findUsagesOf("kaccess.KPolicy#canAccess").notes
        )
    }
}
