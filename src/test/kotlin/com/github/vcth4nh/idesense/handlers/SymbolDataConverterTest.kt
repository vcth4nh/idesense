package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.lang.java.JavaLanguage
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
