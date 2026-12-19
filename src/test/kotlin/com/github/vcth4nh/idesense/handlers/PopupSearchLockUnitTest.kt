package com.github.vcth4nh.idesense.handlers

import com.github.vcth4nh.idesense.handlers.cpp.NovaPopupSearchLock
import com.intellij.openapi.project.Project
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import junit.framework.TestCase

class PopupSearchLockUnitTest : TestCase() {

    private fun projectWith(lock: PopupSearchLock): Project =
        mockk<Project>().also { every { it.getService(PopupSearchLock::class.java) } returns lock }

    // CLion 2026.1 has the baseline 261, CLion 2026.2 the baseline 262.
    fun testTheNovaLockRunsFromCLion2026Point2() {
        val nova = NovaPopupSearchLock(mockk())
        val project = projectWith(nova)

        assertNull(popupSearchLock(project, 261))
        assertSame(nova, popupSearchLock(project, 262))
    }

    // A test registers a lock of its own.
    fun testALockThatCodeRegistersRunsInEachBaseline() {
        val lock = OtherLock()
        val project = projectWith(lock)

        assertSame(lock, popupSearchLock(project, 261))
        assertSame(lock, popupSearchLock(project, 262))
    }

    private class OtherLock : PopupSearchLock {
        override val lock: Lock = ReentrantLock()
        override val engineReady: Boolean = true
        override fun engineNotReadyMessage(waitSeconds: Long) = ""
    }
}
