package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.COUNT_LIMIT
import com.github.vcth4nh.idesense.tools.navigation.NameInStringNote.MAX_LISTED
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
            1
        )
    )

    fun testOneLiteralOfNoDeclaration() = assertEquals(
        "1 string literal in the search scope holds exactly the name 'canAccess': src/Gate.php:12:21. " +
            "Code can call 'canAccess' through this string $callSentence " +
            "The code at this position shows where the string goes.",
        NameInStringNote.build("canAccess", listOf(ref("src/Gate.php:12:21")), 1)
    )

    // Only the literal that a declaration holds gets the next step with ide_find_usages.
    fun testTwoLiteralsOneOfThemHeldByAConstant() = assertEquals(
        "2 string literals in the search scope hold exactly the name 'canAccess': " +
            "app/Policies/AlbumPolicy.php:35:28 (the value of \\App\\Policies\\AlbumPolicy::CAN_ACCESS), .phpstorm.meta.php:4076:1. " +
            "Code can call 'canAccess' through such a string $callSentence " +
            "ide_find_usages on \\App\\Policies\\AlbumPolicy::CAN_ACCESS shows where its string goes.",
        NameInStringNote.build(
            "canAccess",
            listOf(ref("app/Policies/AlbumPolicy.php:35:28", "\\App\\Policies\\AlbumPolicy::CAN_ACCESS"), ref(".phpstorm.meta.php:4076:1")),
            2
        )
    )

    fun testTwoLiteralsOfNoDeclaration() = assertEquals(
        "2 string literals in the search scope hold exactly the name 'run': a.js:1:5, b.js:2:9. " +
            "Code can call 'run' through such a string $callSentence " +
            "The code at each position shows where the string goes.",
        NameInStringNote.build("run", listOf(ref("a.js:1:5"), ref("b.js:2:9")), 2)
    )

    fun testTwoDeclarationsGetOneNextStep() = assertEquals(
        "2 string literals in the search scope hold exactly the name 'run': " +
            "a.kt:3:22 (the value of demo.A#RUN), b.kt:4:22 (the value of demo.B#RUN). " +
            "Code can call 'run' through such a string $callSentence " +
            "ide_find_usages on each of demo.A#RUN, demo.B#RUN shows where its string goes.",
        NameInStringNote.build("run", listOf(ref("a.kt:3:22", "demo.A#RUN"), ref("b.kt:4:22", "demo.B#RUN")), 2)
    )

    // More literals than the note lists: it lists the first MAX_LISTED of the given order.
    fun testMoreLiteralsThanTheNoteLists() {
        val count = MAX_LISTED + 2
        val literals = List(count) { ref("f.py:${it + 1}:5") }
        val listed = literals.take(MAX_LISTED).joinToString(", ") { it.location }
        assertEquals(
            "$count string literals in the search scope hold exactly the name 'get', among them $listed. " +
                "Code can call 'get' through such a string $callSentence " +
                "The code at each position shows where the string goes.",
            NameInStringNote.build("get", literals, count)
        )
    }

    // The search stops at COUNT_LIMIT literals, so the count is a lower bound.
    fun testTheCountLimitGivesAtLeast() {
        val literals = List(COUNT_LIMIT) { ref("f.go:${it + 1}:9") }
        val listed = literals.take(MAX_LISTED).joinToString(", ") { it.location }
        assertEquals(
            "At least $COUNT_LIMIT string literals in the search scope hold exactly the name 'Get', among them $listed. " +
                "Code can call 'Get' through such a string $callSentence " +
                "The code at each position shows where the string goes.",
            NameInStringNote.build("Get", literals, COUNT_LIMIT)
        )
    }
}
