package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.COUNT_LIMIT
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.MAX_LISTED
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.impl.FakePsiElement
import junit.framework.TestCase

// #425: the note of ide_find_usages for a method whose name is the whole text of a string literal.
class NameInStringNoteUnitTest : TestCase() {

    private fun ref(location: String, holder: String? = null) = NameLiteralRef(location, holder)

    private val callSentence =
        "(for example by reflection or through a framework), and such calls are not in the result."

    fun testOneLiteralThatAConstantHolds() = assertEquals(
        "1 string literal in the search scope holds exactly the name 'canAccess': " +
            "app/Policies/AlbumPolicy.php:35:28 (the value of \\App\\Policies\\AlbumPolicy::CAN_ACCESS). " +
            "Code can call 'canAccess' through this string $callSentence " +
            "ide_find_usages on \\App\\Policies\\AlbumPolicy::CAN_ACCESS shows where its string goes.",
        NameInStringNote.build(
            "canAccess",
            listOf(ref("app/Policies/AlbumPolicy.php:35:28", "\\App\\Policies\\AlbumPolicy::CAN_ACCESS")),
            1,
            complete = true
        )
    )

    fun testOneLiteralOfNoDeclaration() = assertEquals(
        "1 string literal in the search scope holds exactly the name 'canAccess': src/Gate.php:12:21. " +
            "Code can call 'canAccess' through this string $callSentence " +
            "The code at this place shows where the string goes.",
        NameInStringNote.build("canAccess", listOf(ref("src/Gate.php:12:21")), 1, complete = true)
    )

    // Only the literal that a declaration holds gets the next step with ide_find_usages.
    fun testTwoLiteralsOneOfThemHeldByAConstant() = assertEquals(
        "2 string literals in the search scope hold exactly the name 'canAccess': " +
            ".phpstorm.meta.php:4076:1, app/Policies/AlbumPolicy.php:35:28 (the value of \\App\\Policies\\AlbumPolicy::CAN_ACCESS). " +
            "Code can call 'canAccess' through such a string $callSentence " +
            "ide_find_usages on \\App\\Policies\\AlbumPolicy::CAN_ACCESS shows where its string goes.",
        NameInStringNote.build(
            "canAccess",
            listOf(ref(".phpstorm.meta.php:4076:1"), ref("app/Policies/AlbumPolicy.php:35:28", "\\App\\Policies\\AlbumPolicy::CAN_ACCESS")),
            2,
            complete = true
        )
    )

    fun testTwoLiteralsOfNoDeclaration() = assertEquals(
        "2 string literals in the search scope hold exactly the name 'run': a.js:1:5, b.js:2:9. " +
            "Code can call 'run' through such a string $callSentence " +
            "The code at each place shows where the string goes.",
        NameInStringNote.build("run", listOf(ref("a.js:1:5"), ref("b.js:2:9")), 2, complete = true)
    )

    fun testTwoDeclarationsGetOneNextStep() = assertEquals(
        "2 string literals in the search scope hold exactly the name 'run': " +
            "a.kt:3:22 (the value of demo.A#RUN), b.kt:4:22 (the value of demo.B#RUN). " +
            "Code can call 'run' through such a string $callSentence " +
            "ide_find_usages on each of demo.A#RUN, demo.B#RUN shows where its string goes.",
        NameInStringNote.build("run", listOf(ref("a.kt:3:22", "demo.A#RUN"), ref("b.kt:4:22", "demo.B#RUN")), 2, complete = true)
    )

    // More literals than the note lists: it lists the first MAX_LISTED of the given order.
    fun testMoreLiteralsThanTheNoteLists() {
        val count = MAX_LISTED + 2
        val literals = List(count) { ref("f.py:${it + 1}:5") }
        val listed = literals.take(MAX_LISTED).joinToString(", ") { it.location }
        assertEquals(
            "$count string literals in the search scope hold exactly the name 'get', among them $listed. " +
                "Code can call 'get' through such a string $callSentence " +
                "The code at each place shows where the string goes.",
            NameInStringNote.build("get", literals, count, complete = true)
        )
    }

    // The search stops at COUNT_LIMIT literals, so the count is a lower bound.
    fun testTheCountLimitGivesAtLeast() {
        val literals = List(COUNT_LIMIT) { ref("f.go:${it + 1}:9") }
        val listed = literals.take(MAX_LISTED).joinToString(", ") { it.location }
        assertEquals(
            "At least $COUNT_LIMIT string literals in the search scope hold exactly the name 'Get', among them $listed. " +
                "Code can call 'Get' through such a string $callSentence " +
                "The code at each place shows where the string goes.",
            NameInStringNote.build("Get", literals, COUNT_LIMIT, complete = false)
        )
    }

    // The search stopped at FILE_LIMIT files before COUNT_LIMIT literals: the count is a lower bound.
    fun testAnIncompleteSearchWithOneLiteralGivesAtLeast() = assertEquals(
        "At least 1 string literal in the search scope holds exactly the name 'run': a.rs:7:13. " +
            "Code can call 'run' through this string $callSentence " +
            "The code at this place shows where the string goes.",
        NameInStringNote.build("run", listOf(ref("a.rs:7:13")), 1, complete = false)
    )

    fun testAnIncompleteSearchWithMoreLiteralsThanTheNoteListsGivesAtLeast() {
        val count = MAX_LISTED + 2
        val literals = List(count) { ref("f.ts:${it + 1}:5") }
        val listed = literals.take(MAX_LISTED).joinToString(", ") { it.location }
        assertEquals(
            "At least $count string literals in the search scope hold exactly the name 'get', among them $listed. " +
                "Code can call 'get' through such a string $callSentence " +
                "The code at each place shows where the string goes.",
            NameInStringNote.build("get", literals, count, complete = false)
        )
    }

    // The text check before the parse: the name with a string delimiter directly on each side.
    fun testTheTextCheckTakesTheNameBetweenDelimiters() {
        for (text in listOf(
            "\$a = 'canAccess';",
            "String a = \"canAccess\";",
            "const a = `canAccess`;",
            "a = \"\"\"canAccess\"\"\"",
            "let a = r#\"canAccess\"#;",
            "x(\"canShare\", \"canAccess\")"
        )) {
            assertTrue(text, NameInStringNote.hasDelimitedName(text, "canAccess"))
        }
    }

    fun testTheTextCheckSkipsTheNameWithNoDelimiterOnASide() {
        for (text in listOf(
            "String a = \"canAccess,album\";",
            "policy.canAccess(user);",
            "// canAccess",
            "\"canAccess",
            "canAccess\"",
            "\$a = <<<EOT\ncanAccess\nEOT;",
            "\"canAccessAll\" \"xcanAccess\""
        )) {
            assertFalse(text, NameInStringNote.hasDelimitedName(text, "canAccess"))
        }
    }

    /** A PSI element with a parent, a name and a text range, and no file. */
    private open class Fake(private val parent: PsiElement?, private val name: String?, private val range: TextRange) : FakePsiElement() {
        override fun getParent(): PsiElement? = parent
        override fun getName(): String? = name
        override fun getTextRange(): TextRange = range
        override fun getTextOffset(): Int = range.startOffset
    }

    /** A declaration: a named element with a name identifier of its own. */
    private class FakeDeclaration(name: String, range: TextRange, private val identifier: PsiElement?) :
        Fake(null, name, range), PsiNameIdentifierOwner {
        override fun getNameIdentifier(): PsiElement? = identifier
    }

    // A named element with no name identifier, as a Python keyword argument `name="delete"`
    // (PyKeywordArgument, a PsiNamedElement and no PsiNameIdentifierOwner), is no declaration: the
    // literal gets no holder. Its printed name would be the name of an enclosing declaration.
    fun testANamedElementWithNoNameIdentifierIsNoHolder() {
        val keywordArgument = Fake(null, "name", TextRange(0, 13))
        val literal = Fake(keywordArgument, null, TextRange(5, 13))

        assertNull(NameInStringNote.holderOf(literal))
    }

    fun testADeclarationWithANameIdentifierIsTheHolder() {
        val declaration = FakeDeclaration("CAN_ACCESS", TextRange(0, 30), Fake(null, "CAN_ACCESS", TextRange(0, 10)))
        val literal = Fake(declaration, null, TextRange(13, 24))

        assertSame(declaration, NameInStringNote.holderOf(literal))
    }

    fun testADeclarationWithNoNameIdentifierIsNoHolder() {
        val declaration = FakeDeclaration("label", TextRange(0, 30), null)
        val literal = Fake(declaration, null, TextRange(13, 24))

        assertNull(NameInStringNote.holderOf(literal))
    }

    // The ids of a language and of its base languages, as NameInStringNote.languageIds gives them
    // (IU-263.7307.200, WS-263.7307.202: TypeScript has the base JavaScript, Vue the base HTML, HTML
    // the base XML).
    private val javaScript = listOf("JavaScript")
    private val typeScript = listOf("TypeScript", "JavaScript")
    private val html = listOf("HTML", "XML")
    private val vue = listOf("Vue", "HTML", "XML")

    // For a JavaScript symbol, an HTML or a Vue file is a candidate: its script code is JavaScript.
    fun testAnHtmlOrAVueFileIsACandidateForAJavaScriptSymbol() {
        assertTrue(NameInStringNote.isCandidateLanguage(html, "JavaScript"))
        assertTrue(NameInStringNote.isCandidateLanguage(vue, "JavaScript"))
    }

    // A file of the language of the symbol, or of a dialect of it, is a candidate; a file of another
    // language is none. An HTML or a Vue file is a candidate only for a JavaScript symbol.
    fun testTheCandidatesOfALanguage() {
        assertTrue(NameInStringNote.isCandidateLanguage(javaScript, "JavaScript"))
        assertTrue(NameInStringNote.isCandidateLanguage(typeScript, "JavaScript"))
        assertTrue(NameInStringNote.isCandidateLanguage(listOf("JAVA"), "JAVA"))
        assertFalse(NameInStringNote.isCandidateLanguage(listOf("JSON"), "JavaScript"))
        assertFalse(NameInStringNote.isCandidateLanguage(listOf("kotlin"), "JAVA"))
        assertFalse(NameInStringNote.isCandidateLanguage(html, "JAVA"))
        assertFalse(NameInStringNote.isCandidateLanguage(vue, "PHP"))
        assertFalse(NameInStringNote.isCandidateLanguage(html, "Python"))
    }
}
