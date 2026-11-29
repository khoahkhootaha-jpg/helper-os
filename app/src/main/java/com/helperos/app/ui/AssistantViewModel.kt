package com.helperos.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.helperos.app.audio.SpeechInputManager
import com.helperos.app.audio.VoiceOutputManager
import com.helperos.app.launcher.LauncherRepository
import com.helperos.app.llm.HelperIdentityPrompt
import com.helperos.app.llm.LocalLlamaEngine
import com.helperos.app.llm.ModelCatalog
import com.helperos.app.memory.AssistantMemoryRepository
import com.helperos.app.memory.KnowledgeBaseManager
import com.helperos.app.model.AssistantState
import com.helperos.app.model.InstalledAppInfo
import com.helperos.app.model.ModelProfile
import com.helperos.app.service.HelperForegroundService
import com.helperos.app.tools.AndroidToolExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class AssistantViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext

    val memoryRepository = AssistantMemoryRepository(appContext)
    val knowledgeBaseManager = KnowledgeBaseManager(appContext)
    val launcherRepository = LauncherRepository(appContext)
    val llamaEngine = LocalLlamaEngine(appContext)

    private val _state = MutableStateFlow(AssistantState.IDLE)
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    private val _statusLine = MutableStateFlow("Tap face or say \"Hey Helper\"")
    val statusLine: StateFlow<String> = _statusLine.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _lastHeard = MutableStateFlow("")
    val lastHeard: StateFlow<String> = _lastHeard.asStateFlow()

    private val _lastSpoken = MutableStateFlow("")
    val lastSpoken: StateFlow<String> = _lastSpoken.asStateFlow()

    private val _modelStatus = MutableStateFlow("No GGUF model loaded")
    val modelStatus: StateFlow<String> = _modelStatus.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Int?>(null)
    val downloadProgress: StateFlow<Int?> = _downloadProgress.asStateFlow()

    private val _wakeStatus = MutableStateFlow("Wake-word inactive")
    val wakeStatus: StateFlow<String> = _wakeStatus.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    var onRequestWriteSettingsRationale: (() -> Unit)? = null
    var onRequestNotificationRationale: (() -> Unit)? = null
    var onRequestAccessibilityRationale: (() -> Unit)? = null

    private var activeGenerationJob: Job? = null
    private var selectedContextSize: Int = 2048

    val toolExecutor = AndroidToolExecutor(
        context = appContext,
        launcherRepository = launcherRepository,
        onRequestWriteSettingsRationale = { onRequestWriteSettingsRationale?.invoke() },
        onRequestNotificationRationale = { onRequestNotificationRationale?.invoke() },
        onRequestAccessibilityRationale = { onRequestAccessibilityRationale?.invoke() }
    )

    val voiceOutputManager = VoiceOutputManager(
        context = appContext,
        onReadyChanged = { ready ->
            if (!ready) {
                _statusLine.value = "TextToSpeech engine unavailable"
            }
        },
        onSpeakingStateChanged = { speaking ->
            if (speaking) {
                _state.value = AssistantState.SPEAKING
                _statusLine.value = "Speaking"
            } else {
                if (_state.value == AssistantState.SPEAKING) {
                    _state.value = AssistantState.IDLE
                    _statusLine.value = defaultIdleStatus()
                }
                HelperForegroundService.resumeMic(appContext)
            }
        },
        onError = { err ->
            _state.value = AssistantState.ERROR
            _statusLine.value = err
            HelperForegroundService.resumeMic(appContext)
        }
    )

    val speechInputManager = SpeechInputManager(
        context = appContext,
        onReady = {
            _state.value = AssistantState.LISTENING
            _statusLine.value = "Listening…"
        },
        onRmsNormalized = { level ->
            _audioLevel.value = level
        },
        onPartialText = { partial ->
            _lastHeard.value = partial
        },
        onFinalText = { finalText ->
            _lastHeard.value = finalText
            handleUserUtterance(finalText)
        },
        onErrorMessage = { err ->
            _audioLevel.value = 0f
            _state.value = AssistantState.ERROR
            _statusLine.value = err
            HelperForegroundService.resumeMic(appContext)
        }
    )

    init {
        refreshInstalledApps()
        refreshWakeStatus()
        autoLoadBestModelIfPresent()
    }

    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = launcherRepository.loadLaunchableApps()
        }
    }

    fun refreshWakeStatus() {
        val modelReady = File(ModelCatalog.voskModelDir(appContext), "am/final.mdl").exists()
        _wakeStatus.value = when {
            HelperForegroundService.isServiceRunning -> "Active: listening offline for \"Hey Helper\""
            modelReady -> "Offline Vosk wake model ready (service stopped)"
            else -> "Wake model not downloaded (~40 MB)"
        }
    }

    fun setContextSize(contextSize: Int) {
        selectedContextSize = contextSize.coerceIn(512, 4096)
    }

    fun getContextSize(): Int = selectedContextSize

    fun startVoiceTurn() {
        when (_state.value) {
            AssistantState.LISTENING -> {
                speechInputManager.stopListening()
                _state.value = AssistantState.IDLE
                _statusLine.value = defaultIdleStatus()
                HelperForegroundService.resumeMic(appContext)
                return
            }
            AssistantState.THINKING, AssistantState.SPEAKING -> {
                interruptAssistant()
                return
            }
            else -> Unit
        }

        HelperForegroundService.pauseMic(appContext)
        _state.value = AssistantState.LISTENING
        _statusLine.value = "Listening…"
        speechInputManager.startListening()
    }

    fun interruptAssistant() {
        speechInputManager.stopListening()
        activeGenerationJob?.cancel()
        llamaEngine.abortGeneration()
        voiceOutputManager.stop()
        _audioLevel.value = 0f
        _state.value = AssistantState.IDLE
        _statusLine.value = "Interrupted · ${defaultIdleStatus()}"
        HelperForegroundService.resumeMic(appContext)
    }

    fun repeatLastResponse() {
        if (voiceOutputManager.lastSpokenText.isBlank()) return
        HelperForegroundService.pauseMic(appContext)
        voiceOutputManager.repeatLast()
    }

    private fun handleUserUtterance(userText: String) {
        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            _state.value = AssistantState.THINKING
            _statusLine.value = "Thinking locally…"

            if (!llamaEngine.isModelLoaded) {
                val msg = "Hello, I am HELPER. No local GGUF model is loaded yet. Open the bottom-right drawer and select Model GGUF to download or pick Qwen 2.5."
                _lastSpoken.value = msg
                voiceOutputManager.speak(msg)
                return@launch
            }

            val facts = withContext(Dispatchers.IO) { memoryRepository.searchFacts(userText, 12) }
            val ragChunks = withContext(Dispatchers.IO) { knowledgeBaseManager.searchRelevantChunks(userText, 3) }
            val recentTurns = withContext(Dispatchers.IO) { memoryRepository.formatRecentTurns(6) }
            val telemetry = toolExecutor.buildTelemetrySummary()
            val appsSample = _installedApps.value.map { it.label }

            val systemPrompt = HelperIdentityPrompt.buildSystemPrompt(
                facts = facts,
                knowledgeChunks = ragChunks,
                deviceStateSummary = telemetry,
                installedAppsSample = appsSample
            )
            val firstUserPrompt = HelperIdentityPrompt.buildUserPrompt(recentTurns, userText)

            val streamedPreview = StringBuilder()
            val firstPass = llamaEngine.generateStreaming(
                systemPrompt = systemPrompt,
                userPrompt = firstUserPrompt,
                maxTokens = 260,
                temperature = 0.65f
            ) { token ->
                streamedPreview.append(token)
                val cleanLive = LocalLlamaEngine.stripInternalTags(streamedPreview.toString())
                if (cleanLive.isNotEmpty()) {
                    _lastSpoken.value = cleanLive
                }
            }

            if (firstPass.isFailure) {
                val err = firstPass.exceptionOrNull()?.message ?: "Local GGUF inference failed."
                _state.value = AssistantState.ERROR
                _statusLine.value = err
                HelperForegroundService.resumeMic(appContext)
                return@launch
            }

            val rawFirst = firstPass.getOrThrow()
            withContext(Dispatchers.IO) {
                LocalLlamaEngine.extractRememberFacts(rawFirst).forEach { (key, category, value) ->
                    memoryRepository.upsertFact(key, value, category)
                }
            }

            val toolCall = LocalLlamaEngine.parseToolCall(rawFirst)
            val finalReply = if (toolCall != null) {
                _statusLine.value = "Running ${toolCall.name}…"
                val toolResult = withContext(Dispatchers.Main) {
                    toolExecutor.execute(toolCall)
                }
                val secondUserPrompt = HelperIdentityPrompt.buildUserPrompt(
                    recentTurnsFormatted = recentTurns,
                    latestUserInput = userText,
                    toolObservation = toolResult.summary
                )
                val secondPreview = StringBuilder()
                val secondPass = llamaEngine.generateStreaming(
                    systemPrompt = systemPrompt,
                    userPrompt = secondUserPrompt,
                    maxTokens = 180,
                    temperature = 0.55f
                ) { token ->
                    secondPreview.append(token)
                    val cleanLive = LocalLlamaEngine.stripInternalTags(secondPreview.toString())
                    if (cleanLive.isNotEmpty()) {
                        _lastSpoken.value = cleanLive
                    }
                }
                LocalLlamaEngine.stripInternalTags(
                    secondPass.getOrNull()?.takeIf { it.isNotBlank() } ?: toolResult.summary
                )
            } else {
                LocalLlamaEngine.stripInternalTags(rawFirst)
            }.ifBlank { "Done." }

            withContext(Dispatchers.IO) {
                memoryRepository.appendTurn("user", userText)
                memoryRepository.appendTurn("assistant", finalReply)
            }

            _lastSpoken.value = finalReply
            voiceOutputManager.speak(finalReply)
        }
    }

    private fun autoLoadBestModelIfPresent() {
        viewModelScope.launch(Dispatchers.IO) {
            val best = ModelCatalog.findBestLocalModel(appContext) ?: return@launch
            _modelStatus.value = "Loading ${best.name}…"
            val res = llamaEngine.loadModel(best.absolutePath, selectedContextSize)
            _modelStatus.value = res.fold(
                onSuccess = { info -> "Loaded: $info" },
                onFailure = { e -> "Load error: ${e.message}" }
            )
        }
    }

    fun loadLocalModelUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _modelStatus.value = "Copying selected GGUF into app vault…"
            _downloadProgress.value = 0
            try {
                val fileName = resolveDisplayName(uri) ?: "custom_model.gguf"
                if (!fileName.endsWith(".gguf", ignoreCase = true)) {
                    _modelStatus.value = "Selected file is not a .gguf model."
                    _downloadProgress.value = null
                    return@launch
                }
                val destFile = File(ModelCatalog.modelsDir(appContext), fileName)
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            copied += n
                        }
                    }
                } ?: error("Cannot read selected file.")

                if (!ModelCatalog.isValidGgufFile(destFile)) {
                    destFile.delete()
                    _modelStatus.value = "Invalid GGUF header. File rejected."
                    _downloadProgress.value = null
                    return@launch
                }

                _downloadProgress.value = null
                _modelStatus.value = "Loading ${destFile.name}…"
                val res = llamaEngine.loadModel(destFile.absolutePath, selectedContextSize)
                _modelStatus.value = res.fold(
                    onSuccess = { info -> "Loaded: $info" },
                    onFailure = { e -> "Load failed: ${e.message}" }
                )
            } catch (e: Exception) {
                _downloadProgress.value = null
                _modelStatus.value = "Import error: ${e.message}"
            }
        }
    }

    fun downloadAndLoadModel(profile: ModelProfile) {
        viewModelScope.launch(Dispatchers.IO) {
            val target = File(ModelCatalog.modelsDir(appContext), profile.fileName)
            val tmp = File(ModelCatalog.modelsDir(appContext), "${profile.fileName}.part")
            _modelStatus.value = "Downloading ${profile.displayName}…"
            _downloadProgress.value = 0

            try {
                val conn = (URL(profile.downloadUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20000
                    readTimeout = 30000
                }
                val total = conn.contentLengthLong
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (total > 0) {
                                _downloadProgress.value = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            }
                        }
                    }
                }
                if (target.exists()) target.delete()
                tmp.renameTo(target)

                if (!ModelCatalog.isValidGgufFile(target)) {
                    target.delete()
                    _downloadProgress.value = null
                    _modelStatus.value = "Downloaded file failed GGUF verification."
                    return@launch
                }

                _downloadProgress.value = null
                _modelStatus.value = "Loading ${profile.displayName}…"
                val res = llamaEngine.loadModel(target.absolutePath, selectedContextSize)
                _modelStatus.value = res.fold(
                    onSuccess = { info -> "Loaded: $info" },
                    onFailure = { e -> "Load failed: ${e.message}" }
                )
            } catch (e: Exception) {
                tmp.delete()
                _downloadProgress.value = null
                _modelStatus.value = "Download failed: ${e.message}"
            }
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            llamaEngine.unloadModel()
            _modelStatus.value = "GGUF model unloaded (RAM freed)"
        }
    }

    fun downloadVoskWakeModel() {
        viewModelScope.launch(Dispatchers.IO) {
            _wakeStatus.value = "Downloading Vosk offline wake model (~40 MB)…"
            _downloadProgress.value = 0
            val zipFile = File(appContext.cacheDir, "vosk-model-small-en-us-0.15.zip")
            val destDir = ModelCatalog.voskModelDir(appContext)
            try {
                val conn = (URL(ModelCatalog.VOSK_SMALL_EN_URL).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20000
                    readTimeout = 30000
                }
                val total = conn.contentLengthLong
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(zipFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (total > 0) {
                                _downloadProgress.value = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            }
                        }
                    }
                }

                if (destDir.exists()) destDir.deleteRecursively()
                destDir.mkdirs()

                ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
                    val rootPrefix = "vosk-model-small-en-us-0.15/"
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val rel = entry.name.removePrefix(rootPrefix)
                        if (rel.isEmpty()) continue
                        val outFile = File(destDir, rel)
                        if (!outFile.canonicalPath.startsWith(destDir.canonicalPath)) continue
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                zis.copyTo(fos)
                            }
                        }
                    }
                }
                zipFile.delete()
                _downloadProgress.value = null
                refreshWakeStatus()
            } catch (e: Exception) {
                zipFile.delete()
                _downloadProgress.value = null
                _wakeStatus.value = "Wake model download error: ${e.message}"
            }
        }
    }

    fun importKnowledgeDocument(uri: Uri, onComplete: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = knowledgeBaseManager.importFromUri(uri)
            val msg = res.fold(
                onSuccess = { doc -> "Imported ${doc.title} (${doc.chunkCount} chunks indexed)." },
                onFailure = { e -> "Import failed: ${e.message}" }
            )
            withContext(Dispatchers.Main) {
                onComplete(msg)
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun defaultIdleStatus(): String {
        return if (HelperForegroundService.isServiceRunning) {
            "Tap face or say \"Hey Helper\""
        } else {
            "Tap face to speak"
        }
    }

    override fun onCleared() {
        speechInputManager.destroy()
        voiceOutputManager.shutdown()
        llamaEngine.shutdown()
        super.onCleared()
    }
}
