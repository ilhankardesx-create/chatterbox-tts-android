package com.acul3.chatterboxtts.tts

import android.content.Context
import kotlinx.coroutines.sync.Mutex

/** Shared by the activity and Android TTS service. Callers hold the mutex. */
object TtsRuntime {
    val mutex = Mutex()
    private var engine: ChatterboxTTS? = null
    fun engine(context: Context): ChatterboxTTS = engine ?: ChatterboxTTS(context.applicationContext).also { engine = it }
}
