package com.github.vcth4nh.idesense.handlers.kotlin

import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.util.QualifiedNameUtil
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction

class KotlinSuperMethodsProviderTest : BasePlatformTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    // The test IDE has one PSI form of `Any.toString`: the one in `kotlin.kotlin_builtins`. No provider
    // names it. Its key is its fqName, thus a second form of it (`Any.kt` of the library sources) has
    // the same key.
    fun testTheKeyOfABuiltinSuperMethodIsItsFqName() {
        myFixture.configureByText(
            "Plain.kt",
            """
            package demo

            class Plain {
                override fun toString(): String = "plain"
            }
            """.trimIndent()
        )

        val keys = ReadAction.compute<List<String>, Throwable> {
            val function = PsiTreeUtil.findChildrenOfType(myFixture.file, KtNamedFunction::class.java).single()
            val provider = KotlinSuperMethodsProvider()
            provider.findBaseDeclarations(function).map {
                provider.superDeclarationKey(it, QualifiedNameUtil.getQualifiedName(it))
            }
        }

        assertEquals(listOf("kotlin.Any.toString"), keys)
    }

    // The methods of local classes have no fqName, and the provider names each one by its bare name
    // `m`. The walk keeps each one.
    fun testTheWalkKeepsEachSuperMethodOfALocalClass() {
        myFixture.configureByText(
            "Local.kt",
            """
            package demo

            fun f() {
                open class L1 { open fun m() {} }
                open class L2 : L1() { override fun m() {} }
                class L3 : L2() { override fun m() {} }
            }
            """.trimIndent()
        )

        val classes = ReadAction.compute<List<String?>, Throwable> {
            val function = PsiTreeUtil.findChildrenOfType(myFixture.file, KtNamedFunction::class.java)
                .single { PsiTreeUtil.getParentOfType(it, KtClassOrObject::class.java)?.name == "L3" }
            KotlinSuperMethodsProvider().findBaseDeclarations(function).map {
                PsiTreeUtil.getParentOfType(it, KtClassOrObject::class.java)?.name
            }
        }

        assertEquals(listOf("L2", "L1"), classes)
    }
}
