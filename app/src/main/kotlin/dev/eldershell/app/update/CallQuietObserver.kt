package dev.eldershell.app.update

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Feeds [CallQuiet] for the whole process, independent of the volume guard (which may not run at all, for example
 * after a crash loop): one audio mode listener, registered in `Application.onCreate` and retried by every read of the
 * install conditions if that failed. Registered at most once per process; marked registered only once the listener is
 * in place and the current mode was read (a failure removes the listener again, and the next call retries). Never
 * throws.
 */
object CallQuietObserver {
    private val registered = AtomicBoolean(false)

    /** The audio manager as far as the observer needs it. Implementations may throw. */
    internal interface ModeSource {
        /** Registers [onMode], called (on another thread) with every new audio mode. */
        fun add(onMode: (Int) -> Unit)

        /** Removes what [add] registered. */
        fun remove()

        fun mode(): Int
    }

    fun ensure(context: Context) {
        if (registered.get()) return
        try {
            val audio = (context.applicationContext ?: context).getSystemService(AudioManager::class.java) ?: return
            register(AudioModeSource(audio), SystemClock::elapsedRealtime)
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "call quiet observer not registered", t)
        }
    }

    /** True if registered now or before. */
    internal fun register(source: ModeSource, now: () -> Long): Boolean = synchronized(this) {
        if (registered.get()) return true
        val before = CallQuiet.reports()
        try {
            source.add { mode ->
                try {
                    CallQuiet.noteMode(mode, now())
                } catch (ignored: Throwable) {
                    // Never out of a system callback.
                }
            }
        } catch (t: Throwable) {
            warn("call quiet observer not registered", t)
            return false
        }
        try {
            val mode = source.mode()
            CallQuiet.listening(mode, now(), before)
        } catch (t: Throwable) {
            warn("call quiet observer: mode not readable, removed", t)
            try {
                source.remove()
            } catch (ignored: Throwable) {
            }
            return false
        }
        registered.set(true)
        true
    }

    internal fun resetForTest() = synchronized(this) { registered.set(false) }

    /** Log.w that cannot throw (also not where android.util.Log is a stub). */
    private fun warn(message: String, t: Throwable) {
        try {
            Log.w(UPDATE_TAG, message, t)
        } catch (ignored: Throwable) {
        }
    }

    private class AudioModeSource(private val audio: AudioManager) : ModeSource {
        private var listener: AudioManager.OnModeChangedListener? = null

        override fun add(onMode: (Int) -> Unit) {
            val l = AudioManager.OnModeChangedListener { onMode(it) }
            // Called on the binder thread: CallQuiet only notes the time under its own lock.
            audio.addOnModeChangedListener({ it.run() }, l)
            listener = l
        }

        override fun remove() {
            listener?.let { audio.removeOnModeChangedListener(it) }
            listener = null
        }

        override fun mode(): Int = audio.mode
    }
}
