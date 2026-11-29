package com.github.vcth4nh.idesense.tools.navigation.hierarchy

import com.intellij.psi.PsiElement
import io.mockk.mockk
import junit.framework.TestCase
import java.lang.reflect.Proxy

/**
 * [RustTypeHierarchyImpl.getSuperTraits] reads the bounds of a trait declaration by reflection. The
 * Rust plugin is not on the unit-test classpath, so the stand-ins below have the member names of
 * `RsTraitItem`, `RsTypeParamBounds`, `RsPolybound` and `RsBound`.
 */
class RustTypeHierarchyImplUnitTest : TestCase() {

    /** A stand-in for `RsTraitItem`. */
    interface TraitItem : PsiElement {
        fun getTypeParamBounds(): TypeParamBounds?
    }

    /** A stand-in for `RsTypeParamBounds`: the bounds after the colon of `trait Sub: SuperA + SuperB`. */
    class TypeParamBounds(private val list: List<Polybound>) {
        fun getPolyboundList(): List<Polybound> = list
    }

    /** A stand-in for `RsPolybound`. */
    class Polybound(private val value: Bound) {
        fun getBound(): Bound = value
    }

    /** A stand-in for `RsBound`. A lifetime bound such as `'static` has no trait ref. */
    class Bound(private val ref: PsiElement?) {
        fun getTraitRef(): PsiElement? = ref
    }

    private fun traitItem(bounds: TypeParamBounds?): TraitItem =
        Proxy.newProxyInstance(TraitItem::class.java.classLoader, arrayOf(TraitItem::class.java)) { _, method, _ ->
            if (method.name == "getTypeParamBounds") bounds else null
        } as TraitItem

    // `pub trait Sub: SuperA + SuperB {}` gave no supertrait (#279).
    fun testTheBoundsOfTheTraitGiveTheSupertraitRefsInSourceOrder() {
        val superA = mockk<PsiElement>(name = "SuperA")
        val superB = mockk<PsiElement>(name = "SuperB")
        val trait = traitItem(TypeParamBounds(listOf(Polybound(Bound(superA)), Polybound(Bound(superB)))))

        assertEquals(listOf(superA, superB), RustTypeHierarchyImpl().getSuperTraits(trait))
    }

    // `pub trait Sub: 'static + SuperA {}`
    fun testALifetimeBoundGivesNoSupertraitRef() {
        val superA = mockk<PsiElement>(name = "SuperA")
        val trait = traitItem(TypeParamBounds(listOf(Polybound(Bound(null)), Polybound(Bound(superA)))))

        assertEquals(listOf(superA), RustTypeHierarchyImpl().getSuperTraits(trait))
    }

    // `pub trait Plain {}`: `getTypeParamBounds()` returns null.
    fun testATraitWithNoBoundsHasNoSupertraitRefs() {
        assertEquals(emptyList<PsiElement>(), RustTypeHierarchyImpl().getSuperTraits(traitItem(null)))
    }
}
