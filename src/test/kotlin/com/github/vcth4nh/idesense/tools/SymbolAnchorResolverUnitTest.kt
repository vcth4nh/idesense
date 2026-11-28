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
}
