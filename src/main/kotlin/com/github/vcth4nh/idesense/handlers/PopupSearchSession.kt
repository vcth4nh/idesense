package com.github.vcth4nh.idesense.handlers

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Lock

/** Present in IDEs whose navigation contributors share a backend cache between popups. */
internal interface PopupSearchLock {
    val lock: Lock

    /**
     * False while the engine behind the popup items still loads the symbols of the project. A
     * search then gives no items or only a part of them, also after the end of dumb mode.
     */
    val engineReady: Boolean

    /** The text of `index_not_ready` when the engine was not ready after a wait of [waitSeconds]. */
    fun engineNotReadyMessage(waitSeconds: Long): String
}

/** The class of the lock in `idesense.clion.nova.xml`. */
private const val NOVA_SEARCH_LOCK = "${NOVA_ADAPTER_PACKAGE}NovaPopupSearchLock"

/**
 * The [PopupSearchLock] of [project], or null. Below [FIRST_NOVA_BASELINE] the Nova lock gives null,
 * as the Nova adapters do ([BackendAdapterExtension]). A lock that code registers, as the tests do,
 * stays in use, also when its class is in the Nova package.
 */
internal fun popupSearchLock(
    project: Project,
    baselineVersion: Int = ApplicationInfo.getInstance().build.baselineVersion,
): PopupSearchLock? {
    val session = project.getService(PopupSearchLock::class.java) ?: return null
    if (!novaAdaptersRunIn(baselineVersion) && session.javaClass.name == NOVA_SEARCH_LOCK) return null
    return session
}

/**
 * Thrown inside a read action when the engine of [session] is not ready. The caller waits outside
 * the read action and runs the read action again (`AbstractMcpTool.suspendingReadAction`).
 */
internal class PopupSearchNotReadyException(val session: PopupSearchLock) :
    RuntimeException("The engine behind the popup items still loads the symbols of the project.")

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
    val session = popupSearchLock(project) ?: return search()
    if (!session.engineReady) throw PopupSearchNotReadyException(session)
    return ProgressIndicatorUtils.computeWithLockAndCheckingCanceled<T, Throwable>(
        session.lock, 50, TimeUnit.MILLISECONDS, ::search
    )
}
