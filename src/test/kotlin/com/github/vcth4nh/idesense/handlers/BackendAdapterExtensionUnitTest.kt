package com.github.vcth4nh.idesense.handlers

import junit.framework.TestCase

class BackendAdapterExtensionUnitTest : TestCase() {

    // CLion 2026.1 has the baseline 261, CLion 2026.2 the baseline 262.
    fun testTheNovaAdaptersRunFromCLion2026Point2() {
        assertFalse(novaAdaptersRunIn(261))
        assertTrue(novaAdaptersRunIn(262))
    }
}
