package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.handlers.PopupSearchLock
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock

/** RdNavItemsCaches shares cached items across the Go to Type and Go to Symbol sessions. */
internal class NovaPopupSearchLock : PopupSearchLock {
    override val lock: Lock = ReentrantLock()
}
