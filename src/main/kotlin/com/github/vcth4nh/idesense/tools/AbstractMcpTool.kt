package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.toArgumentFailure
import com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.handlers.DefinitionProvider
import com.github.vcth4nh.idesense.handlers.PopupSearchLock
import com.github.vcth4nh.idesense.handlers.PopupSearchNotReadyException
import com.github.vcth4nh.idesense.handlers.PositionUsagesProvider
import com.github.vcth4nh.idesense.handlers.SearchItemProvider
import com.github.vcth4nh.idesense.handlers.SymbolExplanationProvider
import com.github.vcth4nh.idesense.handlers.displayLanguageName
import com.github.vcth4nh.idesense.handlers.popupSearchLock
import com.github.vcth4nh.idesense.server.PaginationService
import com.github.vcth4nh.idesense.server.ProjectResolver
import com.github.vcth4nh.idesense.server.McpErrors
import com.github.vcth4nh.idesense.server.StructuredToolResult
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.settings.McpSettings
import com.github.vcth4nh.idesense.tools.intelligence.ClosedFileDiagnosticsProvider
import com.github.vcth4nh.idesense.tools.navigation.structure.DeferredStructureProvider
import com.github.vcth4nh.idesense.tools.schema.Violation
import com.github.vcth4nh.idesense.util.ClassResolver
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.TransactionGuard
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction as platformReadAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.File
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Abstract base class for MCP tools providing common functionality.
 *
 * This class provides:
 * - **PSI synchronization**: Automatically commits document changes before tool execution
 * - Dumb mode checking ([requireSmartMode])
 * - Thread-safe PSI access ([readAction], [writeAction])
 * - File and PSI element resolution ([resolveFile], [findPsiElement])
 * - Result creation ([createSuccessResult], [createErrorResult], [createJsonResult])
 *
 * ## Usage
 *
 * Extend this class and implement [doExecute]:
 *
 * ```kotlin
 * class MyTool : AbstractMcpTool() {
 *     override val name = "ide_my_tool"
 *     override val description = "My tool description"
 *     override val inputSchema = buildJsonObject { /* schema */ }
 *
 *     override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
 *         requireSmartMode(project)  // If index access is needed
 *         return suspendingReadAction {
 *             // PSI operations here
 *             createJsonResult(MyResult(...))
 *         }
 *     }
 * }
 * ```
 *
 * ## PSI Synchronization
 *
 * When the user setting is on, each tool synchronizes PSI with document changes before
 * execution. This ensures that recently created or modified files (e.g., by external
 * tools like Claude Code's write tool) are visible to PSI-based searches.
 *
 * This behavior is controlled by:
 * - **User setting**: "Sync external file changes" in Settings (disabled by default)
 * - **Per-tool opt-out**: Override [requiresPsiSync] to `false` for tools that don't use PSI
 *
 * ```kotlin
 * override val requiresPsiSync: Boolean = false
 * ```
 *
 * @see McpTool
 * @see doExecute
 */
abstract class AbstractMcpTool : McpTool {

    /**
     * JSON serializer configured for tool results.
     * - Ignores unknown keys for forward compatibility
     * - Encodes default values
     * - Compact output (no pretty printing)
     */
    protected val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    /**
     * Whether this tool requires PSI synchronization before execution.
     *
     * When true (default) AND the user has "Sync external file changes" enabled,
     * [execute] will commit all document changes to PSI before calling [doExecute].
     * This ensures that recently created or modified files are visible to
     * PSI-based searches and operations.
     *
     * Override and return false for tools that:
     * - Only check status (e.g., index status)
     * - Don't interact with PSI indices or search APIs
     *
     * @see ensurePsiUpToDate
     * @see McpSettings.syncExternalChanges
     */
    protected open val requiresPsiSync: Boolean = true

    /**
     * Executes an action on the EDT, reusing the current thread if already on EDT.
     *
     * This avoids deadlocks when called from `runBlocking` on EDT in tests
     * or other scenarios where the EDT is already the current thread.
     */
    protected suspend fun <T> edtAction(action: () -> T): T {
        return if (ApplicationManager.getApplication().isDispatchThread) {
            action()
        } else {
            withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) { action() }
        }
    }

    /**
     * Executes an action on the EDT, as [edtAction] does, and starts it only when the IDE is not in
     * dumb mode (#295). A refactoring processor of the platform that meets dumb mode makes no change
     * and throws nothing (`BaseRefactoringProcessor.doRun`). The IDE changes the dumb state in a
     * write action, so the check on the EDT holds until [action] starts (docs/ARCHITECTURE.md, "A
     * refactoring does nothing in dumb mode"). Dumb mode can still start after [action] starts, for
     * example in the queued dumb mode tasks that a refactoring runs first: the caller checks the
     * result of [action].
     *
     * In dumb mode this function waits for its end, and then tries again. The wait counts in the
     * wait for smart mode of the call, at most [INDEX_WAIT_LIMIT_MS] in total (see [IndexAccess]).
     * At the limit it throws [IndexNotReadyException] with [notReadyMessage], and [action] does not
     * run. It does not wait for a scan of the files with no dumb mode: the refactoring processor
     * tests only dumb mode.
     *
     * On the EDT (a test that runs the tool there) it cannot wait: in dumb mode it throws at once.
     */
    protected suspend fun <T> smartEdtAction(project: Project, notReadyMessage: String, action: () -> T): T {
        if (ApplicationManager.getApplication().isDispatchThread) {
            if (DumbService.isDumb(project)) throw IndexNotReadyException(notReadyMessage)
            return action()
        }
        val waitedNanos = currentCoroutineContext()[IndexAccess]?.waitedNanos ?: AtomicLong()
        val limitNanos = TimeUnit.MILLISECONDS.toNanos(indexWaitLimitMs)
        while (true) {
            val outcome = withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
                if (DumbService.isDumb(project)) NOT_RUN else action()
            }
            @Suppress("UNCHECKED_CAST")
            if (outcome !== NOT_RUN) return outcome as T
            val start = System.nanoTime()
            try {
                // A poll off the EDT: the check on the EDT decides.
                while (DumbService.isDumb(project)) {
                    val left = limitNanos - waitedNanos.get() - (System.nanoTime() - start)
                    if (left <= 0) throw IndexNotReadyException(notReadyMessage)
                    delay(TimeUnit.NANOSECONDS.toMillis(left).coerceIn(1, DUMB_MODE_POLL_MS))
                }
            } finally {
                waitedNanos.addAndGet(System.nanoTime() - start)
            }
        }
    }

    /**
     * Commits all documents in a write-safe context.
     *
     * [PsiDocumentManager.commitAllDocuments] requires a write-safe EDT context
     * (enforced by [TransactionGuard]). Off the EDT, [TransactionGuard.submitTransactionAndWait]
     * runs the commit on the EDT with the default modality of the calling thread. The context is
     * write-safe only when that modality is: in a request it is [ModalityState.nonModal] (see
     * `KtorMcpServer.runWithIdeModality`), so the commit waits while a modal dialog is open. Under
     * `ModalityState.any()` the platform logs two errors and commits in a write-unsafe context.
     *
     * On the EDT (a test that runs the tool there), it commits inside a [WriteCommandAction].
     * A [WriteCommandAction] does not make the context write-safe: the caller must be in one.
     */
    @Suppress("DEPRECATION")
    protected suspend fun commitDocuments(project: Project) {
        if (ApplicationManager.getApplication().isDispatchThread) {
            WriteCommandAction.runWriteCommandAction(project) {
                PsiDocumentManager.getInstance(project).commitAllDocuments()
            }
        } else {
            TransactionGuard.getInstance().submitTransactionAndWait {
                PsiDocumentManager.getInstance(project).commitAllDocuments()
            }
        }
    }

    /**
     * Ensures all document changes are committed to PSI before proceeding.
     *
     * This is necessary because external tools (like Claude Code's write tool)
     * may create or modify files immediately before calling MCP tools.
     * Without this, PSI-based searches may miss recently created/modified content.
     *
     * Called automatically by [execute] when [requiresPsiSync] is true.
     *
     * Uses non-blocking coroutine approach to avoid EDT freezes.
     */
    private suspend fun ensurePsiUpToDate(project: Project) {
        // 1. Force VFS to see external changes before PSI work proceeds.
        // Refresh all content roots (includes workspace sub-project directories)
        val dirsToRefresh = mutableListOf<VirtualFile>()
        val projectDir = project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }
        if (projectDir != null) {
            dirsToRefresh.add(projectDir)
        }
        for (rootPath in ProjectUtils.getModuleContentRoots(project)) {
            if (rootPath != project.basePath) {
                LocalFileSystem.getInstance().findFileByPath(rootPath)?.let { dirsToRefresh.add(it) }
            }
        }
        if (dirsToRefresh.isNotEmpty()) {
            VfsUtil.markDirtyAndRefresh(false, true, true, *dirsToRefresh.toTypedArray())
        }

        // 2. Commit Documents in a write-safe context
        commitDocuments(project)
    }

    /**
     * Template method that handles common setup before delegating to tool-specific logic.
     *
     * This method:
     * 1. Synchronizes PSI with documents (if enabled by settings and tool requires it)
     * 2. Delegates to [doExecute] for tool-specific implementation
     *
     * PSI synchronization runs when:
     * - The tool's [requiresPsiSync] is true (tool needs PSI), AND
     * - The user's "Sync external file changes" setting is enabled
     *
     * @param project The IntelliJ project context
     * @param arguments The tool arguments as a JSON object
     * @return A [ToolCallResult] containing the operation result or error
     */
    final override suspend fun execute(project: Project, arguments: JsonObject): ToolCallResult {
        val settings = McpSettings.getInstance()
        if (requiresPsiSync && settings.syncExternalChanges) {
            ensurePsiUpToDate(project)
        }
        return withContext(IndexAccess()) { doExecute(project, arguments) }
    }

    /**
     * The project whose index the read actions of one tool call need, and the waits of their smart
     * read actions. [requireSmartMode] and [getPageFromCache] set the project, and from then on
     * each [suspendingReadAction] of the call is a smart read action (#195, #267). [execute] gives
     * each call its own instance.
     */
    private class IndexAccess : AbstractCoroutineContextElement(IndexAccess) {
        companion object Key : CoroutineContext.Key<IndexAccess>

        @Volatile
        var project: Project? = null

        /**
         * True after the dumb mode check of the call: [requireSmartMode], or the first index access
         * of a call with a cursor, which has no check at its start.
         */
        @Volatile
        var checked = false

        /**
         * The waits of the smart reads of this call, in total: in each [smartRead], the time before
         * each run of the block. [smartEdtAction] adds its wait for the end of dumb mode.
         */
        val waitedNanos = AtomicLong()

        /** The waits of this call for the engine of the popup items, in total ([waitForSearchEngine]). */
        val searchEngineWaitedNanos = AtomicLong()

        /**
         * Runs [action] in a smart read action of [project]. A watchdog adds up the time before each
         * run of the block: the wait for smart mode, and the wait after a write action interrupted
         * the block. When the total of the call comes to [indexWaitLimitMs], the watchdog cancels
         * the read action, and this function throws [IndexNotReadyException].
         */
        suspend fun <T> smartRead(project: Project, action: () -> T): T = coroutineScope {
            // The start of the current wait (System.nanoTime), or IN_BLOCK while the block runs and
            // after it returned.
            val waitStart = MutableStateFlow(System.nanoTime())
            val timedOut = AtomicBoolean()
            val read = async {
                smartReadAction(project) {
                    val start = waitStart.value
                    waitStart.value = IN_BLOCK
                    if (start != IN_BLOCK) waitedNanos.addAndGet(System.nanoTime() - start)
                    try {
                        action()
                    } catch (e: Throwable) {
                        // A write action interrupted the block, and the platform runs it again.
                        waitStart.value = System.nanoTime()
                        throw e
                    }
                }
            }
            val watchdog = launch {
                while (true) {
                    // While the block runs, the wait does not grow: suspend until the block throws.
                    val start = waitStart.first { it != IN_BLOCK }
                    val waited = waitedNanos.get()
                    // The block sets IN_BLOCK before it adds its wait: an unchanged start means that
                    // the total does not contain the current wait.
                    if (waitStart.value != start) continue
                    val left = TimeUnit.MILLISECONDS.toNanos(indexWaitLimitMs) - waited - (System.nanoTime() - start)
                    if (left <= 0) {
                        timedOut.set(true)
                        read.cancel()
                        return@launch
                    }
                    // The wait cannot grow faster than the clock, so the total stays within the limit.
                    delay(TimeUnit.NANOSECONDS.toMillis(left).coerceAtLeast(WATCHDOG_MIN_DELAY_MS))
                }
            }
            try {
                read.await()
            } catch (e: CancellationException) {
                ensureActive()
                if (timedOut.get()) throw IndexNotReadyException(INDEX_WAIT_LIMIT_MESSAGE)
                throw e
            } finally {
                watchdog.cancel()
            }
        }
    }

    companion object {
        /** The longest time that one call waits for smart mode, in total (#267). */
        const val INDEX_WAIT_LIMIT_MS = 10_000L

        /** [INDEX_WAIT_LIMIT_MS]; a test can make it shorter. */
        @TestOnly
        @Volatile
        internal var indexWaitLimitMs = INDEX_WAIT_LIMIT_MS

        /**
         * The longest time that the popup searches of one call wait for the engine of their items,
         * in total. With the wait for smart mode ([INDEX_WAIT_LIMIT_MS]) and the search, the call
         * stays below the 60 second request limit that Claude Code has by default.
         */
        const val SEARCH_ENGINE_WAIT_LIMIT_MS = 30_000L

        /** [SEARCH_ENGINE_WAIT_LIMIT_MS]; a test can make it shorter. */
        @TestOnly
        @Volatile
        internal var searchEngineWaitLimitMs = SEARCH_ENGINE_WAIT_LIMIT_MS

        /** The poll interval of the wait for the engine of the popup items. */
        private const val SEARCH_ENGINE_POLL_MS = 100L

        private const val IN_BLOCK = Long.MIN_VALUE

        private const val WATCHDOG_MIN_DELAY_MS = 10L

        /** The poll interval of the wait of [smartEdtAction] for the end of dumb mode. */
        private const val DUMB_MODE_POLL_MS = 50L

        /** The result of a try of [smartEdtAction] that found dumb mode and did not run its action. */
        private val NOT_RUN = Any()

        private const val INDEX_WAIT_LIMIT_MESSAGE =
            "The call waited ${INDEX_WAIT_LIMIT_MS / 1000} seconds for access to the IDE indexes. " +
                "A file scan can delay this call even when ide_index_status shows isDumbMode: false. Try again later."

        /**
         * Waits with no read lock until the engine of the popup items of [project] is ready, when the
         * IDE has such an engine ([PopupSearchLock]). A request by position to the C/C++ engine of
         * CLion Nova reads the same symbols (`NovaBackend`), and before the end of the load it gave a
         * part of the usages. The wait counts in the waits of the call ([waitForSearchEngine]).
         */
        internal suspend fun waitForSearchEngine(project: Project) {
            val session = popupSearchLock(project) ?: return
            waitForSearchEngine(session, currentCoroutineContext()[IndexAccess]?.searchEngineWaitedNanos ?: AtomicLong())
        }

        /**
         * Waits until the engine of [session] is ready. In CLion Nova the C/C++ symbols load after the
         * end of dumb mode, and a search before the end gives no items or only a part of them. [waited]
         * holds the waits of the call; when it comes to [searchEngineWaitLimitMs], this function throws
         * [IndexNotReadyException].
         */
        private suspend fun waitForSearchEngine(session: PopupSearchLock, waited: AtomicLong) {
            val limit = TimeUnit.MILLISECONDS.toNanos(searchEngineWaitLimitMs)
            var start = System.nanoTime()
            while (!session.engineReady) {
                val now = System.nanoTime()
                val total = waited.addAndGet(now - start)
                start = now
                if (total >= limit) {
                    throw IndexNotReadyException(session.engineNotReadyMessage(SEARCH_ENGINE_WAIT_LIMIT_MS / 1000))
                }
                delay(TimeUnit.NANOSECONDS.toMillis(limit - total).coerceIn(1, SEARCH_ENGINE_POLL_MS))
            }
            waited.addAndGet(System.nanoTime() - start)
        }
    }

    /**
     * Implement this method with the tool's specific execution logic.
     *
     * PSI synchronization is handled automatically by [execute] before this is called.
     *
     * @param project The IntelliJ project context
     * @param arguments The tool arguments as a JSON object matching [inputSchema]
     * @return A [ToolCallResult] containing the operation result or error
     */
    protected abstract suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult

    /**
     * Throws [IndexNotReadyException] if the IDE is in dumb mode (indexing).
     *
     * Call this at the start of [doExecute] if your tool requires index access.
     * Tools that don't need the index (e.g., file operations) don't need to call this.
     *
     * The IDE can enter dumb mode or scan files after this check. So each later
     * [suspendingReadAction] of the call is a smart read action: its action starts, and starts
     * again, only in smart mode, and it waits for smart mode, at most [INDEX_WAIT_LIMIT_MS] in
     * total for the call (#195, #267).
     *
     * @param project The project to check
     * @throws IndexNotReadyException if indexes are not available
     */
    protected suspend fun requireSmartMode(project: Project) {
        if (DumbService.isDumb(project)) {
            throw IndexNotReadyException(ErrorMessages.INDEX_NOT_READY)
        }
        currentCoroutineContext()[IndexAccess]?.let {
            it.project = project
            it.checked = true
        }
    }

    /**
     * Executes an action with a read lock on the PSI tree (blocking version).
     *
     * Use this for any PSI read operations to ensure thread safety.
     * For long-running operations, prefer [suspendingReadAction] which yields to write actions.
     *
     * @param action The action to execute
     * @return The result of the action
     */
    protected fun <T> readAction(action: () -> T): T {
        return ReadAction.compute<T, Throwable>(action)
    }

    /**
     * Executes an action with a read lock using suspend (non-blocking version).
     *
     * This is the preferred method for read operations as it:
     * - Yields to pending write actions (WARA - Write Allowing Read Action)
     * - Doesn't block the calling thread
     * - Automatically cancels and retries when a write action is requested
     * - Integrates with coroutine cancellation
     *
     * Use this instead of [readAction] for long-running PSI operations to avoid
     * blocking write actions and causing UI freezes.
     *
     * After [requireSmartMode] in the same call, this is a smart read action: the platform tests
     * smart mode (no dumb mode and no file scan) inside the read lock before each run of [action],
     * and it waits for smart mode. Dumb mode and a file scan start in a write action, which
     * interrupts a run; the platform then starts [action] again in smart mode. After
     * [INDEX_WAIT_LIMIT_MS] of waits in the call it throws [IndexNotReadyException].
     *
     * In a call with a cursor, which has no [requireSmartMode] check, the first such read action
     * makes the check: in dumb mode it throws [IndexNotReadyException] at once.
     *
     * When a popup search in [action] finds the engine of its items not ready, this function waits
     * with no read lock and then runs [action] again ([waitForSearchEngine]).
     *
     * @param action The action to execute
     * @return The result of the action
     */
    protected suspend fun <T> suspendingReadAction(action: () -> T): T {
        val access = currentCoroutineContext()[IndexAccess]
        val project = access?.project
        if (access != null && project != null && !access.checked) {
            if (DumbService.isDumb(project)) throw IndexNotReadyException(ErrorMessages.INDEX_NOT_READY)
            access.checked = true
        }
        val searchEngineWaitedNanos = access?.searchEngineWaitedNanos ?: AtomicLong()
        while (true) {
            try {
                if (access == null || project == null) return platformReadAction { action() }
                return access.smartRead(project, action)
            } catch (e: PopupSearchNotReadyException) {
                waitForSearchEngine(e.session, searchEngineWaitedNanos)
            }
        }
    }

    /**
     * Checks if the current operation has been cancelled.
     *
     * Call this frequently in long-running loops to allow cancellation
     * and prevent blocking write actions. Throws ProcessCanceledException
     * if cancellation is requested.
     */
    protected fun checkCanceled() {
        ProgressManager.checkCanceled()
    }

    /**
     * Executes an action with a write lock on the PSI tree (blocking version).
     *
     * Use this for any PSI modification operations. The action will be:
     * - Executed on the EDT (Event Dispatch Thread)
     * - Wrapped in an undo-able command
     *
     * @param project The project context
     * @param commandName Name for the undo command (shown in Edit menu)
     * @param action The action to execute
     */
    protected fun writeAction(project: Project, commandName: String, action: () -> Unit) {
        WriteCommandAction.runWriteCommandAction(project, commandName, null, { action() })
    }

    /**
     * Executes a write action using suspend function (non-blocking for caller).
     *
     * This is the preferred method for write operations as it:
     * - Doesn't block the calling thread while waiting for EDT
     * - Still executes the action on EDT with proper locking
     * - Supports undo/redo grouping
     *
     * @param project The project context
     * @param commandName Name for the undo command (shown in Edit menu)
     * @param action The action to execute
     */
    protected suspend fun suspendingWriteAction(
        project: Project,
        commandName: String,
        action: () -> Unit
    ) {
        edtAction {
            WriteCommandAction.runWriteCommandAction(project, commandName, null, { action() })
        }
    }

    /**
     * Resolves a file path to a [VirtualFile].
     * Supports workspace projects by trying module content roots when basePath resolution fails.
     *
     * With [refresh] (the default), a synchronous refresh first makes a file that was created
     * outside the IDE visible. Use it only outside a read action: under a read lock the platform
     * does no synchronous refresh, and it logs an error (#314). Inside a read action pass
     * `refresh = false`: a file that the IDE does not know yet then gives null.
     *
     * @param project The project context
     * @param relativePath Path relative to project root, or absolute path
     * @param refresh Whether to refresh the file system first
     * @return The VirtualFile, or null if not found
     */
    protected fun resolveFile(project: Project, relativePath: String, refresh: Boolean = true): VirtualFile? {
        val fileSystem = LocalFileSystem.getInstance()
        val find: (String) -> VirtualFile? = if (refresh) fileSystem::refreshAndFindFileByPath else fileSystem::findFileByPath
        return projectPaths(project, relativePath).firstNotNullOfOrNull(find)
    }

    /**
     * The error text for a file that the caller named and that a lookup with no refresh did not
     * find (#314). The text names ide_sync_files only for a file of the project that is on the
     * disk: a path of [projectPaths] where a regular file is. For another path, for example a
     * folder, a path outside the project or a path that is not on the disk, a sync cannot help.
     */
    protected fun fileNotFoundMessage(project: Project, path: String): String =
        if (projectPaths(project, path).any { File(it).isFile }) ErrorMessages.fileNotKnownYet(path)
        else ErrorMessages.fileNotFound(path)

    /**
     * The canonical paths inside the project that [relativePath] can name, in the order that
     * [resolveFile] tries them: an absolute path inside the project root or a module content root,
     * else the path below the project root, then below each other module content root.
     */
    private fun projectPaths(project: Project, relativePath: String): Sequence<String> = sequence {
        // Absolute paths are validated against project roots before resolving
        if (relativePath.startsWith("/") || relativePath.startsWith("\\")) {
            val canonical = File(relativePath).canonicalPath
            val projectRoots = listOfNotNull(project.basePath) + ProjectUtils.getModuleContentRoots(project)
            val withinProject = projectRoots.any { root ->
                canonical.startsWith(File(root).canonicalPath + File.separator)
            }
            if (withinProject) yield(canonical)
            return@sequence
        }

        // Try project basePath first
        val basePath = project.basePath
        if (basePath != null) {
            val canonical = File(basePath, relativePath).canonicalPath
            if (canonical.startsWith(File(basePath).canonicalPath + File.separator)) yield(canonical)
        }

        // Try module content roots (workspace sub-project support)
        for (rootPath in ProjectUtils.getModuleContentRoots(project)) {
            if (rootPath != basePath) {
                val canonical = File(rootPath, relativePath).canonicalPath
                if (canonical.startsWith(File(rootPath).canonicalPath + File.separator)) yield(canonical)
            }
        }
    }

    /**
     * Gets the PSI file for a given path, with no refresh of the file system: call it inside a
     * read action. A file that the IDE does not know yet gives null (see [resolveFile]).
     *
     * @param project The project context
     * @param relativePath Path relative to project root
     * @return The PsiFile, or null if not found
     */
    protected fun getPsiFile(project: Project, relativePath: String): PsiFile? {
        val virtualFile = resolveFile(project, relativePath, refresh = false) ?: return null
        return PsiManager.getInstance(project).findFile(virtualFile)
    }

    /**
     * Gets the PSI file for a navigation target path.
     *
     * Unlike [getPsiFile], this may resolve files from project dependencies/libraries
     * in addition to project content roots. It is intended only for read-only
     * navigation flows that need to round-trip tool output back into PSI.
     */
    protected fun getNavigablePsiFile(project: Project, path: String): PsiFile? {
        val virtualFile = PsiUtils.resolveNavigableVirtualFile(project, path) ?: return null
        return PsiManager.getInstance(project).findFile(virtualFile)
    }

    /**
     * Finds the PSI element at a specific position in a file.
     *
     * @param project The project context
     * @param file Path to the file relative to project root
     * @param line 1-based line number
     * @param column 1-based column number
     * @return The PSI element at the position, or null if not found
     */
    protected fun findPsiElement(
        project: Project,
        file: String,
        line: Int,
        column: Int
    ): PsiElement? {
        val psiFile = getPsiFile(project, file) ?: return null
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return null

        val offset = getOffset(document, line, column) ?: return null
        return psiFile.findElementAt(offset)
    }

    /**
     * Finds a PSI element in a read-only navigation target.
     *
     * Supports the same project/content-root files as [findPsiElement] plus library
     * files that are part of the current project's dependency graph.
     */
    protected fun findNavigablePsiElement(
        project: Project,
        file: String,
        line: Int,
        column: Int
    ): PsiElement? {
        val psiFile = getNavigablePsiFile(project, file) ?: return null
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return null

        val offset = getOffset(document, line, column) ?: return null
        return psiFile.findElementAt(offset)
    }

    /**
     * Resolves a PSI element from arguments using `file`+`line`+`column`.
     *
     * The position path returns a leaf token that callers must resolve further.
     *
     * @param project The project context
     * @param arguments The tool arguments
     * @return [Result.success] with the resolved element, or [Result.failure] with an [IllegalArgumentException]
     */
    @RequiresReadLock
    protected fun resolveElementFromArguments(
        project: Project,
        arguments: JsonObject,
        allowLibraryFilesForPosition: Boolean = false
    ): Result<PsiElement> {
        val file = arguments[ParamNames.FILE]?.jsonPrimitive?.content
        val line = arguments[ParamNames.LINE]?.jsonPrimitive?.int
        val column = arguments[ParamNames.COLUMN]?.jsonPrimitive?.int

        if (file == null) return ErrorMessages.missingParamForPosition(ParamNames.FILE, "line or column").toArgumentFailure()
        if (line == null) return ErrorMessages.missingParamForPosition(ParamNames.LINE, "file or column").toArgumentFailure()
        if (column == null) return ErrorMessages.missingParamForPosition(ParamNames.COLUMN, "file or line").toArgumentFailure()

        val element = if (allowLibraryFilesForPosition) {
            findNavigablePsiElement(project, file, line, column)
        } else {
            findPsiElement(project, file, line, column)
        }
        if (element == null) {
            // The "no element" text only for a file that a lookup with no refresh finds, else the text
            // of fileNotFoundMessage (#354). fileNotFoundMessage tests the paths of the project lookup,
            // so the sync hint shows only when that lookup also finds no file at these paths.
            val found = (allowLibraryFilesForPosition && PsiUtils.resolveNavigableVirtualFile(project, file) != null) ||
                resolveFile(project, file, refresh = false) != null
            val message = if (found) ErrorMessages.noElementAtPosition(file, line, column) else fileNotFoundMessage(project, file)
            return message.toArgumentFailure()
        }

        return Result.success(element)
    }

    /**
     * Converts 1-based line/column to document offset.
     *
     * @param document The document
     * @param line 1-based line number
     * @param column 1-based column number
     * @return The character offset, or null if position is invalid
     */
    protected fun getOffset(document: Document, line: Int, column: Int): Int? {
        val lineIndex = line - 1
        if (lineIndex < 0 || lineIndex >= document.lineCount) return null

        val lineStartOffset = document.getLineStartOffset(lineIndex)
        val lineEndOffset = document.getLineEndOffset(lineIndex)
        val columnOffset = column - 1

        val offset = lineStartOffset + columnOffset
        return if (offset <= lineEndOffset) offset else lineEndOffset
    }

    /**
     * Gets the text content of a specific line.
     *
     * @param document The document
     * @param line 1-based line number
     * @return The line text, or empty string if line is invalid
     */
    protected fun getLineText(document: Document, line: Int): String {
        val lineIndex = line - 1
        if (lineIndex < 0 || lineIndex >= document.lineCount) return ""

        val startOffset = document.getLineStartOffset(lineIndex)
        val endOffset = document.getLineEndOffset(lineIndex)
        return document.getText(TextRange(startOffset, endOffset))
    }

    /**
     * Converts an absolute file path to a project-relative path.
     * Supports workspace projects by checking module content roots.
     *
     * @param project The project context
     * @param virtualFile The file
     * @return The relative path, or absolute path if not under project root or any content root
     */
    protected fun getRelativePath(project: Project, virtualFile: VirtualFile): String {
        return ProjectUtils.getRelativePath(project, virtualFile)
    }

    /**
     * Finds an element by its fully qualified name.
     *
     * Delegates to [ClassResolver], which resolves via:
     * 1. `QualifiedNameProvider.EP_NAME` — handles Java, Kotlin, Python, PHP classes,
     *    JS/TS, Rust, Go, and any other language whose plugin registers a provider.
     *    Results are unwrapped to their `navigationElement` so library `.class` wrappers
     *    are replaced by their source-attached counterparts.
     * 2. PHP-specific fallback: if EP iteration returns null and the PHP plugin is
     *    present, queries `PhpIndex.getInterfacesByFQN` and `PhpIndex.getTraitsByFQN`
     *    (the upstream `PhpQualifiedNameProvider` only resolves classes, not interfaces
     *    or traits, because the stub indexes are mutually exclusive).
     *
     * @param project The project context
     * @param qualifiedName Fully qualified name (e.g., "com.example.MyClass", "\App\Contracts\Repo")
     * @return The resolved [PsiElement], or null if not found
     */
    protected fun findClassByName(project: Project, qualifiedName: String): PsiElement? {
        return ClassResolver.findClassByName(project, qualifiedName)
    }

    /**
     * Gets a page from the pagination cache.
     * Extracts project basePath and PSI mod count, delegates to PaginationService.
     * Returns GetPageResult — caller maps Success/Error into tool-specific ToolCallResult.
     *
     * @param pageSize Explicit pageSize from request, or null to use the cursor-embedded value.
     */
    protected suspend fun getPageFromCache(cursorToken: String, pageSize: Int?, project: Project): PaginationService.GetPageResult {
        // The search extender of a cursor searches again, also in a call with a cursor, which
        // does not call requireSmartMode: its first read action checks for dumb mode, and its read
        // actions wait for the index too. A page from the cache needs no index.
        currentCoroutineContext()[IndexAccess]?.project = project
        val service = ApplicationManager.getApplication().getService(PaginationService::class.java)
        val basePath = ProjectResolver.normalizePath(project.basePath ?: "")
        val modCount = PsiModificationTracker.getInstance(project).modificationCount
        return service.getPage(cursorToken, pageSize, basePath, modCount)
    }

    /**
     * Builds a paginated tool result from a GetPageResult.
     * Handles error mapping and JSON deserialization of page items.
     * @param T The item type to deserialize from JSON
     * @param R The result model type to serialize (must be @Serializable)
     * @param result The pagination result from getPageFromCache
     * @param builder Constructs the tool-specific result model from deserialized items and page metadata
     */
    protected inline fun <reified T, reified R> buildPaginatedResult(
        result: PaginationService.GetPageResult,
        builder: (items: List<T>, page: PaginationService.PaginationPage) -> R
    ): ToolCallResult {
        return when (result) {
            is PaginationService.GetPageResult.Error -> createErrorResult(result.message)
            is PaginationService.GetPageResult.Success -> {
                val items = result.page.items.map { json.decodeFromJsonElement<T>(it) }
                createJsonResult(builder(items, result.page))
            }
        }
    }

    /**
     * Resolves pageSize from arguments, checking pageSize first, then legacy aliases.
     * Result is clamped to [1, maxPageSize].
     */
    protected fun resolvePageSize(
        arguments: JsonObject,
        defaultPageSize: Int,
        maxPageSize: Int = PaginationService.MAX_PAGE_SIZE,
        vararg aliases: String
    ): Int {
        val raw = arguments["pageSize"]?.jsonPrimitive?.int
            ?: aliases.firstNotNullOfOrNull { arguments[it]?.jsonPrimitive?.int }
            ?: defaultPageSize
        return raw.coerceIn(1, maxPageSize)
    }

    /**
     * Returns the explicitly provided pageSize from arguments, or null if not specified.
     * Used in cursor paths so the cursor-embedded pageSize is used as fallback.
     */
    protected fun resolveExplicitPageSize(
        arguments: JsonObject,
        maxPageSize: Int = PaginationService.MAX_PAGE_SIZE,
        vararg aliases: String
    ): Int? {
        val raw = arguments["pageSize"]?.jsonPrimitive?.int
            ?: aliases.firstNotNullOfOrNull { arguments[it]?.jsonPrimitive?.int }
            ?: return null
        return raw.coerceIn(1, maxPageSize)
    }

    /**
     * Creates a successful result with a text message.
     *
     * @param text The success message
     * @return A [ToolCallResult] with `isError = false`
     */
    protected fun createSuccessResult(text: String): ToolCallResult {
        return ToolCallResult(
            content = listOf(ContentBlock.Text(text = text)),
            isError = false
        )
    }

    /**
     * Creates an error result from a human-readable message. The message is wrapped in the
     * canonical `{error:"tool_error", message}` body and emitted with `structuredContent`
     * (MCP 2025-11-25) plus the text mirror. Delegates to [createStructuredErrorResult], whose
     * formatting-failure fallback is inline — so this never recurses.
     */
    protected fun createErrorResult(message: String): ToolCallResult {
        return createStructuredErrorResult(McpErrors.generic("tool_error", message))
    }

    /**
     * Creates an error result with a structured payload. The payload is emitted using the
     * configured response format with native `structuredContent`. If formatting fails, falls back
     * to a plain-text error built INLINE — it must not call [createErrorResult], which delegates
     * here (that would form a cycle).
     */
    protected fun createStructuredErrorResult(data: JsonElement): ToolCallResult {
        return try {
            StructuredToolResult.fromElement(
                element = data,
                isError = true,
                format = McpSettings.getInstance().responseFormat,
            )
        } catch (e: Exception) {
            ToolCallResult(
                content = listOf(ContentBlock.Text(text = formattingFailureMessage(e))),
                isError = true,
            )
        }
    }

    /**
     * `scope_matches_no_files` error when [scope] can match no file because the project lacks the
     * source roots it needs, else null. Call it after the scope parse and before the search.
     */
    protected suspend fun scopeMatchesNoFilesError(project: Project, scope: BuiltInSearchScope): ToolCallResult? {
        val reason = suspendingReadAction { BuiltInSearchScopeResolver.missingRootsReason(project, scope) }
            ?: return null
        return createStructuredErrorResult(McpErrors.scopeMatchesNoFiles(scope.wireValue, reason))
    }

    /**
     * Text to append to a "nothing at this position" error: the named elements on the requested
     * line and their columns (see [PsiUtils.namedElementsOnLine]). [element] is the leaf at the position.
     * With [hasValue], only the named elements that it accepts.
     */
    @RequiresReadLock
    protected fun caretHint(element: PsiElement, arguments: JsonObject, hasValue: ((PsiElement) -> Boolean)? = null): String {
        val line = arguments[ParamNames.LINE]?.jsonPrimitive?.intOrNull ?: return ""
        val column = arguments[ParamNames.COLUMN]?.jsonPrimitive?.intOrNull ?: return ""
        val file = element.containingFile ?: return ""
        return PsiUtils.namedElementsOnLine(file, line, column, hasValue)
    }

    /**
     * The error text of a tool with no backend adapter for [file], when a backend adapter of another
     * tool serves the language of [file] (C/C++ in CLion Nova): the PSI of such a file holds no
     * declarations for the platform API of the tool. Null for a file of another language.
     */
    @RequiresReadLock
    protected fun noLanguageSupportMessage(file: PsiFile?): String? {
        val language = file?.language ?: return null
        val adapters = listOf(
            SearchItemProvider.EP, DefinitionProvider.EP, PositionUsagesProvider.EP, SymbolExplanationProvider.EP,
            DeferredStructureProvider.EP, ClosedFileDiagnosticsProvider.EP,
        )
        if (adapters.none { it.forLanguage(language) != null }) return null
        return ErrorMessages.noLanguageSupport(name, displayLanguageName(language.id, language.displayName))
    }

    /**
     * Structured error for an unsupported `scope` argument, shared by the search + hierarchy tools.
     * Each tool passes its own supported-value vocabulary since it differs per tool
     * (BuiltInSearchScope vs HierarchyScope). See [McpErrors.invalidScope].
     */
    protected fun createInvalidScopeError(scopeElement: JsonElement?, supportedValues: List<String>): ToolCallResult {
        val provided = when (scopeElement) {
            null -> ""
            is JsonPrimitive -> scopeElement.content
            else -> scopeElement.toString()
        }
        return createStructuredErrorResult(McpErrors.invalidScope(ParamNames.SCOPE, provided, supportedValues))
    }

    /**
     * Structured error for a required parameter a schema can't mark `required` — e.g. `query`, which
     * is omitted on cursor-paginated calls. Emits the same `invalid_arguments` shape as
     * [com.github.vcth4nh.idesense.tools.schema.ArgumentValidator] so agents parse one taxonomy.
     * See [McpErrors.invalidArguments].
     */
    protected fun createMissingRequiredParamError(vararg parameters: String): ToolCallResult =
        createStructuredErrorResult(McpErrors.invalidArguments(name, parameters.map { Violation.MissingRequired(it) }))

    /**
     * Creates a successful result with JSON-serialized data.
     *
     * @param data The data to serialize (must be @Serializable)
     * @return A [ToolCallResult] with JSON content and `isError = false`
     */
    protected inline fun <reified T> createJsonResult(data: T): ToolCallResult {
        return try {
            StructuredToolResult.fromElement(
                element = json.encodeToJsonElement(data),
                isError = false,
                format = McpSettings.getInstance().responseFormat,
            )
        } catch (e: Exception) {
            createErrorResult(formattingFailureMessage(e))
        }
    }

    @PublishedApi
    internal fun formattingFailureMessage(error: Exception): String {
        val message = error.message?.takeIf { it.isNotBlank() } ?: "unknown error"
        return "Response formatting failed: $message"
    }
}
