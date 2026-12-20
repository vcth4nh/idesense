package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.util.ProjectUtils
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.tools.navigation.FindClassTool
import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiIdentifier
import com.intellij.psi.PsiMethod
import com.intellij.psi.impl.light.LightMethodBuilder
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * RustRover keeps the item that a macro call makes in a file of its own, which no search scope
 * holds. The navigation element of the item is the name token in the macro call, and a token has
 * no name: `LeafPsiElement.getName` returns null. Go to Symbol finds the item and goes to the name
 * in the macro call (#188). The test platform has no Rust plugin: a Java identifier, also a
 * `LeafPsiElement`, stands for the name token, and a light method of a class in no file of the
 * project stands for the item.
 */
class SymbolDataConverterTest : BasePlatformTestCase() {

    fun testItemWhoseNavigationElementHasNoNameKeepsItsNameAtThePositionOfTheNavigationElement() {
        val file = myFixture.configureByText(
            "Feature.java",
            "class Feature {\n    void tests() {\n        int f1_sjis = 0;\n\n        rgtest(f1_sjis);\n    }\n}\n",
        )
        val nameInCall = PsiTreeUtil.collectElementsOfType(file, PsiIdentifier::class.java).last { it.text == "f1_sjis" }
        val expansion = JavaPsiFacade.getElementFactory(project).createClass("Expansion")
        val item = LightMethodBuilder(psiManager, JavaLanguage.INSTANCE, "f1_sjis").setContainingClass(expansion)
        item.navigationElement = nameInCall

        val symbol = SymbolDataConverter.convert(item, project, GlobalSearchScope.projectScope(project))

        assertNotNull("The item is dropped", symbol)
        assertEquals("f1_sjis", symbol!!.name)
        assertEquals("METHOD", symbol.kind)
        assertEquals("Expansion#f1_sjis", symbol.qualifiedName)
        assertEquals(ProjectUtils.getToolFilePath(project, file.virtualFile), symbol.file)
        assertEquals(5, symbol.line)
        assertEquals(16, symbol.column)
        assertEquals("The exact-name search keeps the item", "f1_sjis", SymbolDataConverter.nameOf(item))
    }

    fun testBackendPopupItemUsesItsShortNameAndDeclarationPosition() {
        val file = myFixture.configureByText("Square.java", "\nclass Square {}")
        val item = object : FakePsiElement() {
            override fun getContainingFile(): PsiFile = file
            override fun getParent(): PsiElement = file
            override fun getName(): String = "Square()"
            override fun getTextOffset(): Int = 0
        }
        val expected = SymbolMatch("Square", "Square", "CLASS", ProjectUtils.getToolFilePath(project, file.virtualFile), 2, 7)
        val provider = object : SearchItemProvider {
            override fun shortName(item: PsiElement) = expected.name
            override fun match(item: PsiElement) = expected
        }
        SearchItemProvider.EP.addExplicitExtension(file.language, provider, testRootDisposable)
        val scope = GlobalSearchScope.projectScope(project)

        assertEquals("Square", SymbolDataConverter.nameOf(item))
        val symbol = SymbolDataConverter.convert(item, project, scope, setOf("Java"))
        assertNotNull(symbol)
        assertEquals(2, symbol!!.line)
        assertEquals(7, symbol.column)
        assertEquals(expected, FindClassTool().convertToSymbolMatch(item, project, scope, "java"))
        assertNull(SymbolDataConverter.convert(item, project, scope, setOf("Python")))
        assertNull(FindClassTool().convertToSymbolMatch(item, project, GlobalSearchScope.EMPTY_SCOPE))
    }

    fun testNameOfANamedNavigationElementWins() {
        val file = myFixture.configureByText("A.java", "class A {\n    void real() {}\n}\n")
        val real = PsiTreeUtil.findChildOfType(file, PsiMethod::class.java)!!
        val item = LightMethodBuilder(psiManager, JavaLanguage.INSTANCE, "light")
        item.navigationElement = real

        val symbol = SymbolDataConverter.convert(item, project, GlobalSearchScope.projectScope(project))

        assertEquals("real", symbol!!.name)
        assertEquals(2, symbol.line)
        assertEquals("real", SymbolDataConverter.nameOf(item))
    }
}
