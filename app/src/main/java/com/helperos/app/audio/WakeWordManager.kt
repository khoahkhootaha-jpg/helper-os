package com.helperos.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.helperos.app.llm.ModelCatalog
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class WakeWordManager(
    private val context: Context,
    private val onWakeDetected: () -> Unit,
    private val onStatusChanged: (String) -> Unit
) {
    private var voskModel: Model? = null
    private var recognizer: Recognizer? = null
    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private var lastTriggerMs = 0L

    fun isModelInstalled(): Boolean {
        val dir = ModelCatalog.voskModelDir(context)
        return dir.exists() && dir.isDirectory && File(dir, "am/final.mdl").exists()
    }

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.get()) return true
        val modelDir = ModelCatalog.voskModelDir(context)
        if (!isModelInstalled()) {
            onStatusChanged("Offline Vosk wake model missing. Download it in Voice & Wake.")
            return false
        }

        return try {
            val model = Model(modelDir.absolutePath)
            val rec = Recognizer(model, SAMPLE_RATE.toFloat(), WAKE_GRAMMAR_JSON)
            voskModel = model
            recognizer = rec
            paused.set(false)
            running.set(true)

            val thread = Thread({ captureLoop(rec) }, "HelperWakeWordLoop")
            workerThread = thread
            thread.start()
            onStatusChanged("Listening offline for \"Hey Helper\"")
            true
        } catch (e: Exception) {
            stop()
            onStatusChanged("Wake engine failed to start: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun pauseForSpeechCapture() {
        paused.set(true)
        releaseAudioRecord()
    }

    fun resumeAfterSpeechCapture() {
        if (!running.get()) return
        recognizer?.reset()
        paused.set(false)
    }

    fun stop() {
        running.set(false)
        paused.set(true)
        try {
            workerThread?.join(500)
        } catch (_: InterruptedException) {
        }
        workerThread = null
        releaseAudioRecord()
        recognizer?.close()
        recognizer = null
        voskModel?.close()
        voskModel = null
        onStatusChanged("Wake-word listener stopped")
    }

    @SuppressLint("MissingPermission")
    private fun captureLoop(rec: Recognizer) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val buffer = ShortArray(minBuf / 2)

        while (running.get()) {
            if (paused.get()) {
                releaseAudioRecord()
                try {
                    Thread.sleep(120)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            if (audioRecord == null) {
                val created = createAudioRecord(minBuf)
                if (created == null) {
                    try {
                        Thread.sleep(400)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                audioRecord = created
                created.startRecording()
            }

            val record = audioRecord ?: continue
            val read = record.read(buffer, 0, buffer.size)
            if (read <= 0) continue

            val isFinal = rec.acceptWaveForm(buffer, read)
            val json = if (isFinal) rec.result else rec.partialResult
            val key = if (isFinal) "text" else "partial"
            val heard = parseField(json, key)
            if (matchesTrigger(heard)) {
                val now = System.currentTimeMillis()
                if (now - lastTriggerMs > TRIGGER_COOLDOWN_MS) {
                    lastTriggerMs = now
                    rec.reset()
                    pauseForSpeechCapture()
                    onWakeDetected()
                }
            }
        }
        releaseAudioRecord()
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord? {
        return try {
            val ar = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes * 2
            )
            if (ar.state == AudioRecord.STATE_INITIALIZED) ar else {
                ar.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseAudioRecord() {
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val TRIGGER_COOLDOWN_MS = 2500L
        private const val WAKE_GRAMMAR_JSON = "[\"hey helper\", \"helper\", \"[unk]\"]"

        fun parseField(json: String, field: String): String {
            return try {
                JSONObject(json).optString(field, "").trim().lowercase()
            } catch (_: Exception) {
                ""
            }
        }

        fun matchesTrigger(phrase: String): Boolean {
            if (phrase.isEmpty()) return false
            return phrase == "hey helper" ||
                phrase.contains("hey helper") ||
                phrase == "helper"
        }
    }
}
