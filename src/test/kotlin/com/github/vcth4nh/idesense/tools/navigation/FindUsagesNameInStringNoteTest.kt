package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.FindUsagesResult
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.COUNT_LIMIT
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.FILE_LIMIT
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.MAX_LISTED
import com.intellij.ide.highlighter.HtmlFileType
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.psi.KtConstructor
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
                    "The code at each place shows where the string goes."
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
                        "canaccess/AlbumPolicy.java:4:38 (the value of canaccess.AlbumPolicy#CAN_ACCESS), Router.java (library). " +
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

    // A Kotlin constructor has the name of its class. Like a Java constructor, it gets no note.
    fun testAKotlinConstructorGetsNoNote() {
        val file = myFixture.addFileToProject("kdoor/KDoor.kt", """
            package kdoor

            const val DOOR = "KDoor"

            class KDoor(val width: Int) {
                constructor() : this(1)
            }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val constructors = PsiTreeUtil.findChildrenOfType(file, KtConstructor::class.java)

        assertEquals(listOf("KDoor", "KDoor"), constructors.map { it.name })
        for (constructor in constructors) {
            assertNull(ReadAction.compute<String?, Throwable> {
                NameInStringNote.find(project, constructor, GlobalSearchScope.projectScope(project), emptySet())
            })
        }
    }

    // Only a literal in a file of the language of the symbol counts: a Kotlin or a JSON literal
    // with the name of a Java method does not, and a Java literal with the name of a Kotlin
    // function does not.
    fun testALiteralInAFileOfAnotherLanguageDoesNotCount() {
        myFixture.addFileToProject("lang/Door.java", "package lang;\n\nclass Door {\n    void knock() {}\n}\n")
        myFixture.addFileToProject("lang/Names.kt", "package lang\n\nconst val KNOCK = \"knock\"\n")
        myFixture.addFileToProject("lang/names.json", "{\"knock\": \"knock\"}\n")
        myFixture.addFileToProject("lang/Bell.kt", "package lang\n\nclass Bell {\n    fun ring() {}\n}\n")
        myFixture.addFileToProject("lang/BellNames.java", "package lang;\n\nclass BellNames {\n    static final String RING = \"ring\";\n}\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertNull(findUsagesOf("lang.Door#knock").notes)
        assertNull(findUsagesOf("lang.Bell#ring").notes)

        myFixture.addFileToProject("lang/DoorNames.java", "package lang;\n\nclass DoorNames {\n    static final String KNOCK = \"knock\";\n}\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'knock': " +
                    "lang/DoorNames.java:4:33 (the value of lang.DoorNames#KNOCK). " +
                    "Code can call 'knock' through this string $callSentence " +
                    "ide_find_usages on lang.DoorNames#KNOCK shows where its string goes."
            ),
            findUsagesOf("lang.Door#knock").notes
        )
    }

    // The note lists the literals that are the value of a declaration first, then the others,
    // each part in the order of the paths, not in the order in which the files were made.
    fun testTheListedPlacesPutTheValuesOfDeclarationsFirst() {
        myFixture.addFileToProject("order/Probe.java", "package order;\n\nclass Probe {\n    void probe() {}\n}\n")
        myFixture.addFileToProject("order/z/Z.java", "package order.z;\n\nclass Z {\n    static final String P = \"probe\";\n}\n")
        myFixture.addFileToProject("order/x/X.java", "package order.x;\n\nclass X {\n    String p() { return \"probe\"; }\n}\n")
        myFixture.addFileToProject("order/m/M.java", "package order.m;\n\nclass M {\n    String p() { return \"probe\"; }\n}\n")
        myFixture.addFileToProject("order/a/A.java", "package order.a;\n\nclass A {\n    String p() { return \"probe\"; }\n}\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val expected = listOf(
            "4 string literals in the search scope hold exactly the name 'probe', among them " +
                "order/z/Z.java:4:29 (the value of order.z.Z#P), order/a/A.java:4:25, order/m/M.java:4:25. " +
                "Code can call 'probe' through such a string $callSentence " +
                "ide_find_usages on order.z.Z#P shows where its string goes."
        )
        assertEquals(expected, findUsagesOf("order.Probe#probe").notes)
        assertEquals(expected, findUsagesOf("order.Probe#probe").notes)
    }

    // Above COUNT_LIMIT, the note lists the first literals in the order of the paths, and two
    // equal calls give the same note.
    fun testTwoEqualCallsGiveTheSameNoteAboveTheCountLimit() {
        myFixture.addFileToProject("same/Clock.java", "package same;\n\nclass Clock {\n    void tick() {}\n}\n")
        val numbers = (0 until 3 * COUNT_LIMIT).shuffled(java.util.Random(7))
        for (n in numbers) {
            val dir = "t%02d".format(n)
            myFixture.addFileToProject("same/$dir/T.java", "package same.$dir;\n\nclass T {\n    String t() { return \"tick\"; }\n}\n")
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val listed = List(MAX_LISTED) { "same/t%02d/T.java:4:25".format(it) }.joinToString(", ")
        val expected = listOf(
            "At least $COUNT_LIMIT string literals in the search scope hold exactly the name 'tick', among them $listed. " +
                "Code can call 'tick' through such a string $callSentence " +
                "The code at each place shows where the string goes."
        )
        assertEquals(expected, findUsagesOf("same.Clock#tick").notes)
        assertEquals(expected, findUsagesOf("same.Clock#tick").notes)
    }

    // The search parses at most FILE_LIMIT files, in the order of the paths. Here each file has the
    // name between quotes in a comment, so the text check lets it through to the parse. A literal in
    // a file after the limit does not count: the count is "at least", and with no literal there is
    // no note.
    fun testTheFileLimit() {
        myFixture.addFileToProject("limits/Target.java", "package limits;\n\nclass Target {\n    void alpha() {}\n    void beta() {}\n}\n")
        for (n in 0..FILE_LIMIT) {
            val dir = "f%04d".format(n)
            val alpha = if (n == 0 || n == FILE_LIMIT) "alpha" else "alpha x"
            val beta = if (n == FILE_LIMIT) "beta" else "beta x"
            myFixture.addFileToProject(
                "limit/$dir/F.java",
                "package limit.$dir;\n\nclass F {\n    String a() { return \"$alpha\"; }\n    String b() { return \"$beta\"; }\n" +
                    "    // \"alpha\" \"beta\"\n}\n"
            )
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf(
                "At least 1 string literal in the search scope holds exactly the name 'alpha': limit/f0000/F.java:4:25. " +
                    "Code can call 'alpha' through this string $callSentence " +
                    "The code at this place shows where the string goes."
            ),
            findUsagesOf("limits.Target#alpha").notes
        )
        assertNull(findUsagesOf("limits.Target#beta").notes)
    }

    // A file that has the name only inside a longer string fails the text check: it is not parsed,
    // and it does not count toward FILE_LIMIT. Thus a literal after more than FILE_LIMIT such files
    // still gives the note, with an exact count.
    fun testAFileWithTheNameOnlyInALongerStringIsNotParsed() {
        myFixture.addFileToProject("skips/Target.java", "package skips;\n\nclass Target {\n    void skip() {}\n}\n")
        for (n in 0..FILE_LIMIT + 5) {
            val dir = "f%04d".format(n)
            val value = if (n == FILE_LIMIT + 5) "skip" else "skip this"
            myFixture.addFileToProject("skip/$dir/F.java", "package skip.$dir;\n\nclass F {\n    String a() { return \"$value\"; }\n}\n")
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'skip': skip/f%04d/F.java:4:25. ".format(FILE_LIMIT + 5) +
                    "Code can call 'skip' through this string $callSentence " +
                    "The code at this place shows where the string goes."
            ),
            findUsagesOf("skips.Target#skip").notes
        )
    }

    // A literal that is the value of a Java annotation attribute (PsiNameValuePair) or of a Kotlin
    // named argument (KtValueArgument) has no declaration: the note gives only its place.
    fun testAnAnnotationAttributeAndANamedArgumentAreNoDeclaration() {
        myFixture.addFileToProject("named/Ability.java", """
            package named;

            @interface Ability { String name(); }

            @Ability(name = "probe")
            class Ability2 {
                void probe() {}
            }
        """.trimIndent())
        myFixture.addFileToProject("named/KAbility.kt", """
            package named

            fun ability(name: String): String = name

            class KAbility {
                fun probe() {}
            }

            val gate = ability(name = "probe")
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'probe': named/Ability.java:5:17. " +
                    "Code can call 'probe' through this string $callSentence " +
                    "The code at this place shows where the string goes."
            ),
            findUsagesOf("named.Ability2#probe").notes
        )
        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'probe': named/KAbility.kt:9:27. " +
                    "Code can call 'probe' through this string $callSentence " +
                    "The code at this place shows where the string goes."
            ),
            findUsagesOf("named.KAbility#probe").notes
        )
    }

    // A literal on a line that the result holds as a usage does not count, also when the usage is at
    // another column of the line (a plugin can add a usage row at the start of a call). A literal on
    // another line of the same file counts.
    fun testALiteralOnTheLineOfAUsageDoesNotCount() {
        myFixture.addFileToProject("lines/Door.java", "package lines;\n\nclass Door {\n    void knock() {}\n}\n")
        val text = """
            package lines;

            class Use {
                void run(Door door) { door.knock(); String s = "knock"; }
                static final String K = "knock";
            }
        """.trimIndent()
        myFixture.addFileToProject("lines/Use.java", text)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val usageColumn = text.lines()[3].indexOf("knock()") + 1
        val literalColumn = text.lines()[4].indexOf("\"knock\"") + 1

        val result = findUsagesOf("lines.Door#knock")

        assertEquals(listOf("lines/Use.java:4:$usageColumn"), result.usages.map { "${it.file}:${it.line}:${it.column}" })
        assertEquals(
            listOf(
                "1 string literal in the search scope holds exactly the name 'knock': " +
                    "lines/Use.java:5:$literalColumn (the value of lines.Use#K). " +
                    "Code can call 'knock' through this string $callSentence " +
                    "ide_find_usages on lines.Use#K shows where its string goes."
            ),
            result.notes
        )
    }

    // The id of the HTML language of the platform is the id that the candidate rule takes for the
    // script code of an HTML file: an HTML file is a candidate for a JavaScript symbol, and for no
    // Java symbol.
    fun testAnHtmlFileOfThePlatformIsACandidateOnlyForJavaScript() {
        val ids = NameInStringNote.languageIds(HtmlFileType.INSTANCE.language)

        assertTrue(NameInStringNote.isCandidateLanguage(ids, "JavaScript"))
        assertFalse(NameInStringNote.isCandidateLanguage(ids, JavaLanguage.INSTANCE.id))
    }
}
