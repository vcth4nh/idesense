package com.github.vcth4nh.idesense.handlers

import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Lock

internal enum class PopupSearchKind { CLASS, SYMBOL }

/** Present in IDEs whose contributors share one backend session per popup kind. */
internal interface PopupSearchLocks {
    fun lock(kind: PopupSearchKind): Lock
}

/** The popup model and its items stay alive until the caller has read their navigation ranges. */
internal fun <T> withPopupSearch(project: Project, kind: PopupSearchKind, readItems: (Disposable) -> T): T {
    fun search(): T {
        val disposable = Disposer.newDisposable("IdeSense Go to $kind")
        try {
            return readItems(disposable)
        } finally {
            Disposer.dispose(disposable)
        }
    }
    val locks = project.getService(PopupSearchLocks::class.java) ?: return search()
    return ProgressIndicatorUtils.computeWithLockAndCheckingCanceled<T, Throwable>(
        locks.lock(kind), 50, TimeUnit.MILLISECONDS, ::search
    )
}
