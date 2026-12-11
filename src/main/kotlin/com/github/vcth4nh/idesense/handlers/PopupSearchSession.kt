package com.github.vcth4nh.idesense.handlers

import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Lock

/** Present in IDEs whose navigation contributors share a backend cache between popups. */
internal interface PopupSearchLock {
    val lock: Lock
}

/** The popup model and its items stay alive until the caller has read their navigation ranges. */
internal fun <T> withPopupSearch(project: Project, readItems: (Disposable) -> T): T {
    fun search(): T {
        val disposable = Disposer.newDisposable("IdeSense navigation search")
        try {
            return readItems(disposable)
        } finally {
            Disposer.dispose(disposable)
        }
    }
    val lock = project.getService(PopupSearchLock::class.java)?.lock ?: return search()
    return ProgressIndicatorUtils.computeWithLockAndCheckingCanceled<T, Throwable>(
        lock, 50, TimeUnit.MILLISECONDS, ::search
    )
}
