package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.handlers.PopupSearchCandidate
import com.github.vcth4nh.idesense.handlers.PopupSearchResult
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.intellij.navigation.NavigationItem
import io.mockk.mockk
import junit.framework.TestCase

class SymbolAnchorResolverUnitTest : TestCase() {

    private fun candidates(count: Int): List<SymbolMatch> = (1..count).map { index ->
        SymbolMatch(name = "Provision", qualifiedName = "pkg$index.Provision", kind = "METHOD", file = "f$index.go", line = index, column = 1)
    }

    fun testASmallCandidateListReportsItsSize() {
        val ambiguous = SymbolResolution.Ambiguous(candidates(2), totalMatches = 2)

        assertEquals("2 matches", ambiguous.matchCount)
    }

    // The count is the number of the matches, not the length of the cut list (#131).
    fun testACutCandidateListReportsTheNumberOfAllMatches() {
        val ambiguous = SymbolResolution.Ambiguous(candidates(10), totalMatches = 107)

        assertEquals("107 matches, the first 10 are listed", ambiguous.matchCount)
    }

    fun testASearchThatStoppedAtItsLimitReportsAMinimum() {
        val ambiguous = SymbolResolution.Ambiguous(candidates(10), totalMatches = 200, searchWasCut = true)

        assertEquals("200 or more matches, the first 10 are listed", ambiguous.matchCount)
    }

    private val field = SymbolMatch(name = "key", qualifiedName = "demo.Pair#key", kind = "FIELD", file = "demo/Pair.java", line = 3, column = 12)

    // A field and a method can have the same printed name: that name selects neither (#448).
    fun testANameOfTwoCandidatesSelectsNoCandidate() {
        val method = field.copy(kind = "METHOD", line = 4)

        assertEquals("demo.Pair#key", SymbolResolution.Ambiguous(listOf(field, method)).nameThatSelectsNoCandidate("demo.Pair.key"))
    }

    // The name of the field is the text that gave the list, so it gives the list again (#448).
    fun testTheNameOfTheTextSelectsNoCandidate() {
        val overload = field.copy(qualifiedName = "demo.Pair#key(int)", kind = "METHOD", line = 4)

        assertEquals("demo.Pair#key", SymbolResolution.Ambiguous(listOf(overload, field)).nameThatSelectsNoCandidate("demo.Pair#key"))
    }

    fun testOtherNamesEachSelectTheirCandidate() {
        assertNull(SymbolResolution.Ambiguous(candidates(2)).nameThatSelectsNoCandidate("Provision"))
        assertNull(SymbolResolution.Ambiguous(listOf(field.copy(qualifiedName = null), field.copy(qualifiedName = null))).nameThatSelectsNoCandidate("key"))
    }

    fun testTheMessageNamesTheNameThatSelectsNoCandidate() {
        val method = field.copy(kind = "METHOD", line = 4)

        assertEquals(
            "Ambiguous symbol 'demo.Pair.key': 2 matches. Pass the qualifiedName of one candidate, or its file/line/column position. " +
                "The qualifiedName 'demo.Pair#key' does not select one candidate: pass the position of the chosen candidate, " +
                "or for a Java or Kotlin method its name with the Java parameter types " +
                "(e.g. demo.Quirks#parse(java.lang.String, int); a method with no parameters ends with ()).",
            SymbolResolution.Ambiguous(listOf(field, method)).message("demo.Pair.key"),
        )
        assertEquals(
            "Ambiguous symbol 'Provision': 2 matches. Pass the qualifiedName of one candidate, or its file/line/column position.",
            SymbolResolution.Ambiguous(candidates(2)).message("Provision"),
        )
    }

    // The parameter form is a form of Java names, which print with '#'. Another name gets only the position advice.
    fun testANameWithNoHashGetsOnlyThePositionAdvice() {
        val first = SymbolMatch(name = "load", qualifiedName = "pkg.mod.load", kind = "FUNCTION", file = "pkg/mod.py", line = 3, column = 5)

        assertEquals(
            "Ambiguous symbol 'pkg.mod.load': 2 matches. Pass the qualifiedName of one candidate, or its file/line/column position. " +
                "The qualifiedName 'pkg.mod.load' does not select one candidate: pass the position of the chosen candidate.",
            SymbolResolution.Ambiguous(listOf(first, first.copy(line = 9))).message("pkg.mod.load"),
        )
    }

    private fun popupResult(vararg names: String) = PopupSearchResult(
        candidates = names.map { name -> PopupSearchCandidate(item = mockk<NavigationItem>(), fullName = name) },
        isQualifiedQuery = false,
    )

    // The field `handler` is not the type `Handler` (#131).
    fun testAnItemWithTheCaseOfTheNameWins() {
        val searches = mutableListOf<Boolean>()

        val result = SymbolAnchorResolver.exactCaseFirst { ignoreCase ->
            searches.add(ignoreCase)
            if (ignoreCase) popupResult("Handler", "handler") else popupResult("Handler")
        }

        assertEquals(listOf("Handler"), result.candidates.map { it.fullName })
        assertEquals("The search without case does not run", listOf(false), searches)
    }

    // A PHP class name has no case: `shape` is the class `Shape`.
    fun testWithNoItemOfThatCaseTheSearchIgnoresTheCase() {
        val result = SymbolAnchorResolver.exactCaseFirst { ignoreCase ->
            if (ignoreCase) popupResult("Shape") else popupResult()
        }

        assertEquals(listOf("Shape"), result.candidates.map { it.fullName })
    }

    private fun keep(query: String, qualified: Boolean, vararg names: String) =
        SymbolAnchorResolver.keepExactQualifiedName(names.toList(), query, qualified) { it }

    // The query `a::plugin::Plugin` can also accept the item `b::plugin_timings::Kind::Plugin` (#273).
    fun testTwoMatchesAndOneEqualNameKeepOnlyTheEqualName() {
        assertEquals(
            listOf("a::plugin::Plugin"),
            keep("a::plugin::Plugin", true, "b::plugin_timings::Kind::Plugin", "a::plugin::Plugin"),
        )
    }

    // The path of a re-export is no printed name: all matches stay.
    fun testNoEqualNameKeepsAllMatches() {
        assertEquals(
            listOf("a::plugin::Plugin", "b::plugin_timings::Kind::Plugin"),
            keep("a::Plugin", true, "a::plugin::Plugin", "b::plugin_timings::Kind::Plugin"),
        )
    }

    fun testTwoEqualNamesStayAsCandidates() {
        assertEquals(
            listOf("a::B", "a::B"),
            keep("a::B", true, "x::B", "a::B", "a::B"),
        )
    }

    fun testAQueryWithNoQualifierIsNotFiltered() {
        assertEquals(listOf("a::B", "B"), keep("B", false, "a::B", "B"))
    }

    fun testOneMatchIsNotFiltered() {
        assertEquals(listOf("a::B"), keep("x::B", true, "a::B"))
    }

    // A name that differs from the query only in case is another item: `mod foo` and `struct Foo`.
    fun testANameThatDiffersOnlyInCaseIsNotKept() {
        assertEquals(listOf("a::shape", "a::Shape"), keep("a::SHAPE", true, "a::shape", "a::Shape"))
        assertEquals(listOf("a::Shape"), keep("a::Shape", true, "a::shape", "a::Shape"))
    }

    // `pub use foo::Foo;` makes `mycrate::Foo::new` a path that no printed name equals.
    fun testAReExportPathThatMatchesOnlyInCaseKeepsBothItems() {
        assertEquals(
            listOf("mycrate::foo::Foo::new", "mycrate::foo::new"),
            keep("mycrate::Foo::new", true, "mycrate::foo::Foo::new", "mycrate::foo::new"),
        )
    }

    // A Java member prints as `demo.Greeter#greet`. The query `demo.Greeter.greet` names it too (#447).
    fun testADotBeforeTheMemberMatchesTheHashOfThePrintedName() {
        assertEquals(
            listOf("demo.Greeter#greet"),
            keep("demo.Greeter.greet", true, "demo.LoudGreeter#greet", "demo.Greeter#greet"),
        )
    }

    // A query with no parameter list names each overload of its class (#447).
    fun testAQueryWithNoParameterListKeepsEachOverloadOfItsClass() {
        assertEquals(
            listOf("demo.Speaker#say(int)", "demo.Speaker#say(java.lang.String)"),
            keep("demo.Speaker.say", true, "demo.Speaker#say(int)", "demo.LoudSpeaker#say", "demo.Speaker#say(java.lang.String)"),
        )
    }

    // A Kotlin property prints as the name of its getter. The popup has compared the name `key`
    // already, so the second comparison compares the owner only.
    fun testTheSecondComparisonKeepsAMemberWhosePrintedNameEndsWithAnotherName() {
        assertEquals(
            listOf("demo.KVerifier#getKey", "demo.KVerifier#key"),
            keep("demo.KVerifier.key", true, "demo.KVerifier#getKey", "demo.KVerifier#key", "demo.KVerifier2#key"),
        )
    }

    // The second comparison runs only when no printed name equals the query.
    fun testAnEqualNameWinsOverTheSecondComparison() {
        assertEquals(listOf("a.B.c"), keep("a.B.c", true, "a.B#c", "a.B.c"))
    }

    // With no name in the second comparison either, all matches stay (#273).
    fun testNoNameInTheSecondComparisonKeepsAllMatches() {
        assertEquals(
            listOf("demo.Greeter#greet", "demo.LoudGreeter#greet"),
            keep("demo.Other.greet", true, "demo.Greeter#greet", "demo.LoudGreeter#greet"),
        )
    }

    // The case counts in the second comparison too.
    fun testTheSecondComparisonKeepsTheCase() {
        assertEquals(
            listOf("demo.greeter#greet", "demo.LoudGreeter#greet"),
            keep("demo.Greeter.greet", true, "demo.greeter#greet", "demo.LoudGreeter#greet"),
        )
    }

    // A PHP member prints as `\Demo\Ticket::code`. The query `\Demo\Ticket.code` names the members of
    // `\Demo\Ticket`, not the field of `\Demo\TicketCode`, whose class name holds the name of the query
    // (#479).
    fun testADotBeforeThePhpMemberMatchesTheDoubleColonOfThePrintedName() {
        assertEquals(
            listOf("\\Demo\\Ticket::code", "\\Demo\\Ticket::\$code"),
            keep("\\Demo\\Ticket.code", true, "\\Demo\\Ticket::code", "\\Demo\\Ticket::\$code", "\\Demo\\TicketCode::\$code"),
        )
    }

    // A PHP field prints as `\Demo\Ticket::$code`. The `$` names the field, so a method with the
    // name of the field is no match, also when it is the only match (#483).
    fun testAPhpFieldNameKeepsOnlyTheField() {
        assertEquals(
            listOf("\\Demo\\Ticket::\$code"),
            keep("\\Demo\\Ticket::\$code", true, "\\Demo\\Ticket::code", "\\Demo\\Ticket::\$code", "\\Demo\\TicketCode::\$code"),
        )
        assertEquals(emptyList<String>(), keep("\\Demo\\Ticket::\$code", true, "\\Demo\\Ticket::code"))
    }

    // `Ticket::$code` (no namespace) equals no printed name. The other rules then run on the fields
    // only, so the one field stays (#483).
    fun testAShortPhpFieldNameKeepsTheField() {
        assertEquals(listOf("\\Demo\\Ticket::\$code"), keep("Ticket::\$code", true, "\\Demo\\Ticket::code", "\\Demo\\Ticket::\$code"))
    }

    // A PHP class name has no case, so `\demo\ticket::$code` names the field too (#483).
    fun testAPhpFieldNameInAnotherCaseKeepsTheField() {
        assertEquals(listOf("\\Demo\\Ticket::\$code"), keep("\\demo\\ticket::\$code", true, "\\Demo\\Ticket::code", "\\Demo\\Ticket::\$code"))
    }

    // The owner `Ticket` of a short name is the owner of no printed name, so the fields of both
    // classes stay as candidates, as for the short dot form (#483).
    fun testAShortPhpFieldNameKeepsTheFieldsOfEachClass() {
        assertEquals(
            listOf("\\Demo\\Ticket::\$code", "\\Demo\\TicketCode::\$code"),
            keep("Ticket::\$code", true, "\\Demo\\Ticket::\$code", "\\Demo\\TicketCode::\$code"),
        )
    }

    // A class constant prints with no `$`, so a PHP field name never selects it (#483).
    fun testAPhpFieldNameDoesNotKeepAConstant() {
        assertEquals(emptyList<String>(), keep("\\Demo\\Php8::\$VERSION", true, "\\Demo\\Php8::VERSION"))
    }

    // The popup knows a PHP field by its name with no `$` (#483).
    fun testThePopupGetsAPhpFieldNameWithNoDollar() {
        assertEquals("\\Demo\\Ticket::code", SymbolAnchorResolver.popupPattern("\\Demo\\Ticket::\$code"))
        assertEquals("\\Demo\\Ticket::code", SymbolAnchorResolver.popupPattern("\\Demo\\Ticket::code"))
        assertEquals("a::plugin::Plugin", SymbolAnchorResolver.popupPattern("a::plugin::Plugin"))
    }
}
