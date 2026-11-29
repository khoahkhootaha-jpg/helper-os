package com.helperos.app.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID

class VoiceOutputManager(
    context: Context,
    private val onReadyChanged: (Boolean) -> Unit,
    private val onSpeakingStateChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var isInitialized = false
    private var englishVoices: List<Voice> = emptyList()
    private var activeVoiceName: String? = null
    private var speechRate: Float = 1.0f
    private var pitch: Float = 0.98f

    var lastSpokenText: String = ""
        private set

    override fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            isInitialized = false
            onReadyChanged(false)
            onError("Android TextToSpeech initialization failed ($status).")
            return
        }

        val langRes = engine.setLanguage(Locale.US)
        if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.ENGLISH)
        }

        engine.setSpeechRate(speechRate)
        engine.setPitch(pitch)
        refreshVoices()

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                onSpeakingStateChanged(true)
            }

            override fun onDone(utteranceId: String?) {
                onSpeakingStateChanged(false)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onSpeakingStateChanged(false)
                onError("Voice playback failed.")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                onSpeakingStateChanged(false)
                onError("Voice playback error ($errorCode).")
            }
        })

        isInitialized = true
        onReadyChanged(true)
    }

    fun refreshVoices(): List<Voice> {
        val engine = tts ?: return emptyList()
        val all = engine.voices?.toList().orEmpty()
        englishVoices = all
            .filter { it.locale.language.equals("en", ignoreCase = true) }
            .sortedWith(
                compareBy<Voice> { it.isNetworkConnectionRequired }
                    .thenByDescending { it.quality }
                    .thenBy { it.name }
            )

        val current = activeVoiceName?.let { name -> englishVoices.firstOrNull { it.name == name } }
            ?: englishVoices.firstOrNull { !it.isNetworkConnectionRequired }
            ?: englishVoices.firstOrNull()

        if (current != null) {
            engine.voice = current
            activeVoiceName = current.name
        }
        return englishVoices
    }

    fun getEnglishVoices(): List<Voice> = englishVoices

    fun selectVoiceByName(name: String): Boolean {
        val voice = englishVoices.firstOrNull { it.name == name } ?: return false
        tts?.voice = voice
        activeVoiceName = voice.name
        return true
    }

    fun setRateAndPitch(rate: Float, newPitch: Float) {
        speechRate = rate.coerceIn(0.6f, 1.6f)
        pitch = newPitch.coerceIn(0.7f, 1.3f)
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(pitch)
    }

    fun getSpeechRate(): Float = speechRate
    fun getPitch(): Float = pitch
    fun getActiveVoiceName(): String = activeVoiceName ?: "System Default"

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastSpokenText = clean

        val engine = tts
        if (!isInitialized || engine == null) {
            onError("TextToSpeech engine is not ready yet.")
            return
        }

        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, UUID.randomUUID().toString())
        }
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, UUID.randomUUID().toString())
    }

    fun repeatLast() {
        if (lastSpokenText.isNotBlank()) {
            speak(lastSpokenText)
        }
    }

    fun stop() {
        tts?.stop()
        onSpeakingStateChanged(false)
    }

    fun getDiagnosticsSummary(): String {
        val offlineCount = englishVoices.count { !it.isNetworkConnectionRequired }
        val active = englishVoices.firstOrNull { it.name == activeVoiceName }
        val offlineLabel = when {
            active == null -> "Default"
            !active.isNetworkConnectionRequired -> "Offline Installed"
            else -> "Network Voice"
        }
        return "English voices: ${englishVoices.size} ($offlineCount offline) | Active: ${getActiveVoiceName()} ($offlineLabel)"
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        isInitialized = false
    }
}
