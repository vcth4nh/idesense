package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.handlers.PopupSearchKind
import com.github.vcth4nh.idesense.handlers.PopupSearchLocks
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock

/** RdDotnetGotoService in CL-262/263 reuses the session for a project, client and Go to key. */
internal class NovaPopupSearchLocks : PopupSearchLocks {
    private val locks = PopupSearchKind.entries.associateWith { ReentrantLock() }

    override fun lock(kind: PopupSearchKind): Lock = locks.getValue(kind)
}
