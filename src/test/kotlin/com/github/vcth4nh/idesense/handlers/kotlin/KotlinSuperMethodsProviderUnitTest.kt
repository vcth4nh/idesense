package com.github.vcth4nh.idesense.handlers.kotlin

import com.intellij.psi.PsiElement
import com.intellij.psi.search.SearchScope
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtNamedDeclaration

class KotlinSuperMethodsProviderUnitTest : TestCase() {

    // The mock is no KtCallableDeclaration. The strict mocks fail on each call, thus the tests also
    // prove that the methods do not read the element or the scope.
    fun testNoBaseDeclarationsForAnElementThatIsNotACallable() {
        assertTrue(KotlinSuperMethodsProvider().findBaseDeclarations(mockk<PsiElement>()).isEmpty())
    }

    fun testNoDirectReferencesForAnElementThatIsNotACallable() {
        assertNull(KotlinSuperMethodsProvider().findDirectReferences(mockk<PsiElement>(), mockk<SearchScope>()))
    }

    // Two PSI forms of one declaration, for example `Any.toString` in `Any.kt` of the library sources
    // and in `kotlin.kotlin_builtins`. No provider names them. The walk keeps the first form only.
    fun testTwoFormsOfOneKotlinDeclarationHaveOneKey() {
        val provider = KotlinSuperMethodsProvider()
        val source = ktDeclaration("kotlin.Any.toString")
        val decompiled = ktDeclaration("kotlin.Any.toString")

        assertEquals(provider.superDeclarationKey(source, null), provider.superDeclarationKey(decompiled, null))
    }

    // The qualified name tells two overloads apart, and the fqName does not.
    fun testTheQualifiedNameIsTheKeyBeforeTheFqName() {
        val key = KotlinSuperMethodsProvider().superDeclarationKey(ktDeclaration("demo.A.f"), "demo.A#f(int)")

        assertEquals("demo.A#f(int)", key)
    }

    private fun ktDeclaration(fqName: String): KtNamedDeclaration =
        mockk { every { this@mockk.fqName } returns FqName(fqName) }
}
