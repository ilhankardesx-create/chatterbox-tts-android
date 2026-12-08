package com.acul3.chatterboxtts.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.util.Log
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import java.text.BreakIterator
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

internal object TtsLanguages {
    val supported = "en fr de es pt it nl pl cs ro hu fi da sv tr ru zh ja ko ms id th vi".split(" ")
    private val codes = supported.associateBy { Locale(it).getISO3Language() }
    fun code(lang: String?): String? = lang?.lowercase(Locale.ROOT)?.let { if (it in supported) it else codes[it] }
}
class AndroidTtsService : TextToSpeechService() {
    private val epoch = AtomicLong(0)
    @Volatile private var currentLanguage = "tr"
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int =
        if (TtsLanguages.code(lang) == null) TextToSpeech.LANG_NOT_SUPPORTED
        else if (!ModelManager(this).allModelsReady()) TextToSpeech.LANG_MISSING_DATA
        else TextToSpeech.LANG_AVAILABLE
    override fun onGetLanguage(): Array<String> = arrayOf(Locale(currentLanguage).getISO3Language(), "", "")
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val status = onIsLanguageAvailable(lang, country, variant)
        if (status >= TextToSpeech.LANG_AVAILABLE) currentLanguage = TtsLanguages.code(lang)!!
        return status
    }
    override fun onStop() { epoch.incrementAndGet() }
    private class Stopped : RuntimeException()

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val ticket = epoch.get()
        fun checkStop() { if (epoch.get() != ticket) throw Stopped() }
        val lang = TtsLanguages.code(request.language)
        if (lang == null) { callback.error(TextToSpeech.ERROR_INVALID_REQUEST); return }
        if (!ModelManager(this).allModelsReady()) { callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET); return }
        try {
            runBlocking {
                TtsRuntime.mutex.withLock {
                    checkStop()
                    val engine = TtsRuntime.engine(applicationContext)
                    engine.loadModels { _, _ -> checkStop() }
                    checkStop()
                    // PCM rate adjustment changes speed and pitch together.
                    val rate = (Constants.S3GEN_SR * request.speechRate.coerceIn(50, 200) / 100.0).roundToInt()
                    if (callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) throw Stopped()
                    for (part in chunks(request.charSequenceText.toString(), lang)) {
                        checkStop()
                        val wav = engine.generate(part, lang) { _, _ -> checkStop() }
                        require(wav.size > 44 && (wav.size - 44) % 2 == 0) { "Invalid PCM WAV" }
                        val max = callback.maxBufferSize and -2
                        require(max >= 2)
                        var offset = 44
                        while (offset < wav.size) {
                            checkStop()
                            val count = minOf(max, wav.size - offset)
                            if (callback.audioAvailable(wav, offset, count) != TextToSpeech.SUCCESS) throw Stopped()
                            offset += count
                        }
                    }
                    checkStop()
                    callback.done()
                }
            }
        } catch (_: Stopped) {
            // Android cancels the request; do not report success.
        } catch (e: Exception) {
            Log.e("ChatterboxSystemTTS", "Synthesis failed", e)
            if (epoch.get() == ticket) callback.error(TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    private fun chunks(text: String, language: String): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        val sentences = BreakIterator.getSentenceInstance(Locale(language))
        sentences.setText(cleaned)
        val out = mutableListOf<String>()
        var start = sentences.first()
        var end = sentences.next()
        while (end != BreakIterator.DONE) {
            var remaining = cleaned.substring(start, end).trim()
            while (remaining.length > 120) {
                var cut = remaining.lastIndexOf(' ', 120)
                if (cut <= 0) cut = 120
                if (Character.isHighSurrogate(remaining[cut - 1])) cut--
                out.add(remaining.substring(0, cut).trim())
                remaining = remaining.substring(cut).trimStart()
            }
            if (remaining.isNotBlank()) out.add(remaining)
            start = end
            end = sentences.next()
        }
        return out
    }
}
