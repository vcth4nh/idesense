package com.github.vcth4nh.idesense.tools.navigation.hierarchy

import com.intellij.ide.hierarchy.HierarchyNodeDescriptor
import com.intellij.openapi.roots.ui.util.CompositeAppearance
import com.intellij.psi.PsiNamedElement
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase

/**
 * [ClassLikePsi.descriptorDisplayName] gives the `name` of a node of ide_type_hierarchy and of
 * ide_call_hierarchy: the text of the node of the IDE hierarchy, else the name of the element, else
 * the text `anonymous` for ide_type_hierarchy and the text of the element for ide_call_hierarchy.
 */
class ClassLikePsiUnitTest : TestCase() {

    private fun descriptor(nodeText: String): HierarchyNodeDescriptor = mockk {
        every { highlightedText } returns CompositeAppearance.single(nodeText)
    }

    private fun element(elementName: String?, sourceText: String): PsiNamedElement = mockk {
        every { name } returns elementName
        every { text } returns sourceText
    }

    // `const strategy = new (class extends Server { ... })()` of nestjs/nest: the Type Hierarchy
    // window of WebStorm shows the node with no text, and the class has no name. The name was the
    // first 60 characters of the source text of the class (#304).
    fun testAClassWithNoNameAndNoNodeTextGetsTheNameAnonymous() {
        val psi = element(null, "class extends Server {\n      listen = vi.fn();\n      close = vi.fn();\n    }")

        assertEquals("anonymous", ClassLikePsi.descriptorDisplayName(descriptor(""), psi, ClassLikePsi.NO_NAME))
    }

    // A Java anonymous class: the hierarchy node of the IDE has the text "Anonymous class".
    fun testTheNodeTextOfTheIdeComesFirst() {
        val psi = element(null, "new Runnable() {\n  public void run() {}\n}")

        assertEquals("Anonymous class", ClassLikePsi.descriptorDisplayName(descriptor("Anonymous class"), psi))
    }

    // A PHP anonymous class: the hierarchy node has no text, and the name of the class is empty.
    fun testAnEmptyNameOfTheElementStays() {
        val psi = element("", "class extends Base {}")

        assertEquals("", ClassLikePsi.descriptorDisplayName(descriptor(""), psi))
    }

    // ide_call_hierarchy: the callee node for the Go struct field `New func() Module` of caddy has no
    // node text and no name. The name stays the first 60 characters of the text of the element.
    fun testACallHierarchyNodeWithNoNameKeepsTheTextOfTheElement() {
        val psi = element(null, "func() Module")

        assertEquals("func() Module", ClassLikePsi.descriptorDisplayName(descriptor(""), psi))
    }
}
