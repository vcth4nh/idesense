package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.handlers.PopupSearchLock
import com.intellij.clion.radler.core.protocol.RadCacheState
import com.intellij.openapi.project.Project
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock

/** RdNavItemsCaches shares cached items across the Go to Type and Go to Symbol sessions. */
internal class NovaPopupSearchLock(private val project: Project) : PopupSearchLock {
    override val lock: Lock = ReentrantLock()

    /**
     * RadCacheState mirrors IsIdle of the C/C++ symbol cache of the backend (RadCacheStateHost,
     * JetBrains.ReSharperCpp.RiderPlugin.dll). CLion takes a false value for indexing
     * (RadTestLanguageSupport.isIndexing, intellij.clion.radler.testing.jar, CL-263.8311.200).
     * While it is false, Go to Symbol can give no C/C++ symbols or only a part of them.
     * IsInitialUpdateFinished stays false in a project with no C/C++ project model, so it is no
     * part of the test.
     */
    override val engineReady: Boolean
        get() = RadCacheState.getInstance(project).isIdle

    override fun engineNotReadyMessage(waitSeconds: Long): String = ErrorMessages.cppSymbolsNotLoaded(waitSeconds)
}
