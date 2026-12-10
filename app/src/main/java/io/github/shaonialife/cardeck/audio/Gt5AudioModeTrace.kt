package io.github.shaonialife.cardeck.audio

import android.content.Context
import android.media.AudioManager

/** Keep mode changes visible in the case log even after the audio sender has exited. */
internal class Gt5AudioModeTrace {
    private var owner: Any? = null
    private var unregister: (() -> Unit)? = null

    @Synchronized
    fun attach(context: Context, session: Any, isCurrent: () -> Boolean, log: (String) -> Unit) {
        if (owner === session || !isCurrent()) return
        close()
        val manager = context.getSystemService(AudioManager::class.java) ?: return
        var lastMode: Int? = null
        fun record(mode: Int) = synchronized(this) {
            if (owner === session && isCurrent() && mode != lastMode) {
                lastMode = mode
                val name = when (mode) {
                    AudioManager.MODE_NORMAL -> "normal"
                    AudioManager.MODE_RINGTONE -> "ringtone"
                    AudioManager.MODE_IN_CALL -> "in_call"
                    AudioManager.MODE_IN_COMMUNICATION -> "in_communication"
                    else -> mode.toString()
                }
                log("AUDIO: GT5/ID9 手机声音模式=$name")
            }
        }
        val listener = AudioManager.OnModeChangedListener(::record)
        owner = session
        try {
            manager.addOnModeChangedListener(context.mainExecutor, listener)
            unregister = { manager.removeOnModeChangedListener(listener) }
            record(manager.mode)
        } catch (e: RuntimeException) {
            close()
            log("AUDIO: GT5/ID9 手机声音模式不可读取 ${e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun close() {
        owner = null
        val remove = unregister
        unregister = null
        try {
            remove?.invoke()
        } catch (_: RuntimeException) {
            // A late callback is discarded by the session identity check.
        }
    }
}
