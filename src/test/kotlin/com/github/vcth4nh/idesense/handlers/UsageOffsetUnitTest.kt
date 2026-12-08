package com.github.vcth4nh.idesense.handlers

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase

// The offset of a usage of the find usages search: the start of the range of the reference in its
// element, where Find Usages goes (#307).
class UsageOffsetUnitTest : TestCase() {

    private fun reference(elementRange: TextRange?, textOffset: Int, rangeInElement: TextRange): PsiReference {
        val element = mockk<PsiElement>()
        every { element.textRange } returns elementRange
        every { element.textOffset } returns textOffset
        val reference = mockk<PsiReference>()
        every { reference.element } returns element
        every { reference.rangeInElement } returns rangeInElement
        return reference
    }

    fun testTheOffsetIsTheStartOfTheRangeInTheElement() {
        // A call `$s->area()` at offset 100: the element starts at the receiver, the name at 104.
        val call = reference(TextRange(100, 110), textOffset = 100, rangeInElement = TextRange(4, 8))
        assertEquals(104, FindUsagesHandlerSearch.usageOffset(call))
    }

    fun testAnElementWithNoTextRangeGivesItsTextOffset() {
        val light = reference(null, textOffset = -1, rangeInElement = TextRange(0, 4))
        assertEquals(-1, FindUsagesHandlerSearch.usageOffset(light))
    }
}
