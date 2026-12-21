package dev.eldershell.app.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The life of one export or import through the file picker, for the activity. A picked document [D] waits unopened
 * as [SettingsTransferState.Pending] until [start] (called after the PIN or with the prompt off, for that very
 * request); then [run] writes or reads it on [io] and the outcome is published. [drop] forgets the document, cancels
 * a running transfer and makes a completion that is still to come a stale one: only the current request ever
 * publishes a state.
 *
 * Main thread only (all calls and [onState]); [run] blocks and never runs there. Cancelling is cooperative: a write
 * or read already in progress finishes, only its result is discarded.
 */
class SettingsTransferController<D : Any>(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val run: (export: Boolean, document: D) -> SettingsTransferState,
    private val onState: (SettingsTransferState?) -> Unit,
    private val onError: (Throwable) -> Unit = {},
) {
    var state: SettingsTransferState? = null
        private set

    private var document: D? = null
    private var job: Job? = null
    private var request = 0L

    private fun publish(next: SettingsTransferState?) {
        state = next
        onState(next)
    }

    /** The picker returned [document]: it waits, unopened, for the PIN. Replaces whatever came before. */
    fun picked(export: Boolean, document: D) {
        drop()
        this.document = document
        publish(SettingsTransferState.Pending(export, request))
    }

    /** After the PIN: starts the waiting document of the current request; does nothing otherwise. */
    fun start() {
        val pending = state as? SettingsTransferState.Pending ?: return
        val doc = document ?: return
        if (pending.request != request) return
        document = null
        val mine = request
        publish(SettingsTransferState.Working)
        job = scope.launch {
            val result = try {
                withContext(io) { run(pending.export, doc) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                onError(t)
                if (pending.export) SettingsTransferState.Exported(false) else SettingsTransferState.ImportUnreadable
            }
            // Dropped or replaced meanwhile (PIN or admin left, app left, another pick): nothing to show.
            if (mine == request && state == SettingsTransferState.Working) publish(result)
        }
    }

    /** Forgets the waiting document, cancels a running transfer and its outcome. */
    fun drop() {
        request++
        job?.cancel()
        job = null
        document = null
        publish(null)
    }
}
