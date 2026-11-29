package com.helperos.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.tabs.TabLayout
import com.helperos.app.R
import com.helperos.app.databinding.ActivityMainBinding
import com.helperos.app.databinding.DialogSystemDrawerBinding
import com.helperos.app.llm.ModelCatalog
import com.helperos.app.memory.FineTuningGuide
import com.helperos.app.model.AssistantState
import com.helperos.app.service.HelperForegroundService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: AssistantViewModel by viewModels()

    private var showCaptionOverlay = false
    private var activeDrawerDialog: BottomSheetDialog? = null
    private var activeDrawerBinding: DialogSystemDrawerBinding? = null
    private var pendingActionAfterMicPermission: (() -> Unit)? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingActionAfterMicPermission?.invoke()
            pendingActionAfterMicPermission = null
        } else {
            Toast.makeText(this, "Microphone permission is needed to talk to HELPER.", Toast.LENGTH_LONG).show()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            HelperForegroundService.start(this)
            viewModel.refreshWakeStatus()
        }
    }

    private val pickGgufLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadLocalModelUri(uri)
        }
    }

    private val pickDocLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importKnowledgeDocument(uri) { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refreshDrawerPanels()
            }
        }
    }

    private val launcherRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshDrawerPanels()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Home Launcher back-press safety: do not exit the Home screen.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (activeDrawerDialog?.isShowing == true) {
                    activeDrawerDialog?.dismiss()
                }
            }
        })

        viewModel.onRequestWriteSettingsRationale = { showWriteSettingsExplanationDialog() }
        viewModel.onRequestNotificationRationale = { showNotificationAccessExplanationDialog() }
        viewModel.onRequestAccessibilityRationale = { showAccessibilityExplanationDialog() }

        binding.digitalFaceView.setOnClickListener {
            ensureMicPermissionThen { viewModel.startVoiceTurn() }
        }

        binding.btnToggleCaption.setOnClickListener {
            showCaptionOverlay = !showCaptionOverlay
            updateCaptionVisibility()
        }

        binding.btnRepeatQuick.setOnClickListener {
            viewModel.repeatLastResponse()
        }

        binding.btnSystemDrawer.setOnClickListener {
            openSystemDrawer()
        }

        // Swipe up anywhere on the empty face background to reveal the system & apps drawer.
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dy = e1.y - e2.y
                val dx = abs(e1.x - e2.x)
                if (dy > 110 && dy > dx && abs(velocityY) > 200) {
                    openSystemDrawer()
                    return true
                }
                return false
            }
        })
        binding.rootContainer.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            false
        }

        observeViewModel()
        handleWakeIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshWakeStatus()
        viewModel.refreshInstalledApps()
        refreshDrawerPanels()
    }

    private fun handleWakeIntent(intent: Intent?) {
        if (intent?.action == HelperForegroundService.ACTION_WAKE_TRIGGERED) {
            ensureMicPermissionThen { viewModel.startVoiceTurn() }
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            viewModel.state.collectLatest { st ->
                binding.digitalFaceView.setState(st)
                val accentRes = when (st) {
                    AssistantState.IDLE -> R.color.helper_cyan_core
                    AssistantState.LISTENING -> R.color.helper_cyan_core
                    AssistantState.THINKING -> R.color.helper_amber_think
                    AssistantState.SPEAKING -> R.color.helper_emerald_speak
                    AssistantState.ERROR -> R.color.helper_rose_alert
                }
                binding.tvStateLabel.setTextColor(ContextCompat.getColor(this@MainActivity, accentRes))
            }
        }

        lifecycleScope.launch {
            viewModel.statusLine.collectLatest { line ->
                binding.tvStateLabel.text = line
            }
        }

        lifecycleScope.launch {
            viewModel.audioLevel.collectLatest { lvl ->
                binding.digitalFaceView.setAudioLevel(lvl)
            }
        }

        lifecycleScope.launch {
            viewModel.lastHeard.collectLatest { heard ->
                binding.tvHeardCaption.text = if (heard.isNotBlank()) "You: $heard" else ""
                binding.tvHeardCaption.visibility = if (heard.isNotBlank()) View.VISIBLE else View.GONE
                updateCaptionVisibility()
            }
        }

        lifecycleScope.launch {
            viewModel.lastSpoken.collectLatest { spoken ->
                binding.tvSpokenCaption.text = spoken
                binding.btnRepeatQuick.isEnabled = spoken.isNotBlank()
                updateCaptionVisibility()
            }
        }

        lifecycleScope.launch {
            viewModel.modelStatus.collectLatest { status ->
                activeDrawerBinding?.tvModelStatus?.text = status
            }
        }

        lifecycleScope.launch {
            viewModel.downloadProgress.collectLatest { pct ->
                val bar = activeDrawerBinding?.progressModelDownload ?: return@collectLatest
                if (pct == null) {
                    bar.visibility = View.GONE
                } else {
                    bar.visibility = View.VISIBLE
                    bar.progress = pct
                }
            }
        }

        lifecycleScope.launch {
            viewModel.wakeStatus.collectLatest { status ->
                activeDrawerBinding?.tvWakeWordStatus?.text = status
                activeDrawerBinding?.btnToggleWakeService?.text =
                    if (HelperForegroundService.isServiceRunning) "Stop Wake Service" else "Start Wake Service"
            }
        }
    }

    private fun updateCaptionVisibility() {
        val hasText = binding.tvHeardCaption.text.isNotBlank() || binding.tvSpokenCaption.text.isNotBlank()
        binding.captionOverlayCard.visibility = if (showCaptionOverlay && hasText) View.VISIBLE else View.GONE
    }

    private fun ensureMicPermissionThen(onGranted: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            onGranted()
            return
        }
        pendingActionAfterMicPermission = onGranted
        AlertDialog.Builder(this)
            .setTitle(R.string.permission_rationale_title)
            .setMessage(R.string.permission_rationale_body)
            .setPositiveButton(R.string.permission_grant_cta) { _, _ ->
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            .setNegativeButton(R.string.permission_cancel_cta, null)
            .show()
    }

    private fun openSystemDrawer() {
        if (activeDrawerDialog?.isShowing == true) return
        val dialog = BottomSheetDialog(this)
        val db = DialogSystemDrawerBinding.inflate(layoutInflater)
        dialog.setContentView(db.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        activeDrawerDialog = dialog
        activeDrawerBinding = db

        setupDrawerTabs(db)
        setupAppsPanel(db, dialog)
        setupModelPanel(db)
        setupMemoryPanel(db)
        setupVoicePanel(db)
        setupSystemPanel(db)
        refreshDrawerPanels()

        dialog.setOnDismissListener {
            activeDrawerDialog = null
            activeDrawerBinding = null
        }
        dialog.show()
    }

    private fun setupDrawerTabs(db: DialogSystemDrawerBinding) {
        val panels = listOf(db.panelApps, db.panelModel, db.panelMemory, db.panelVoice, db.panelSystem)
        db.drawerTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                panels.forEachIndexed { idx, view ->
                    view.visibility = if (idx == tab.position) View.VISIBLE else View.GONE
                }
                refreshDrawerPanels()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    private fun setupAppsPanel(db: DialogSystemDrawerBinding, dialog: BottomSheetDialog) {
        val adapter = InstalledAppsAdapter(viewModel.launcherRepository) { app ->
            viewModel.launcherRepository.launchPackage(app.packageName)
            dialog.dismiss()
        }
        db.rvInstalledApps.layoutManager = LinearLayoutManager(this)
        db.rvInstalledApps.adapter = adapter
        adapter.submitApps(viewModel.installedApps.value)

        lifecycleScope.launch {
            viewModel.installedApps.collectLatest { list ->
                adapter.submitApps(list)
            }
        }

        db.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        db.btnSetDefaultLauncher.setOnClickListener {
            launcherRoleLauncher.launch(viewModel.launcherRepository.buildRequestDefaultLauncherIntent())
        }
    }

    private fun setupModelPanel(db: DialogSystemDrawerBinding) {
        val ctxOptions = listOf(1024, 2048, 4096)
        val labels = ctxOptions.map { "$it tokens" }
        db.spinnerContextSize.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val initialIdx = ctxOptions.indexOf(viewModel.getContextSize()).coerceAtLeast(1)
        db.spinnerContextSize.setSelection(initialIdx)
        db.spinnerContextSize.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                viewModel.setContextSize(ctxOptions[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        db.btnPickGgufFile.setOnClickListener {
            pickGgufLauncher.launch(arrayOf("*/*"))
        }
        db.btnUnloadGguf.setOnClickListener {
            viewModel.unloadModel()
        }
        db.btnDownloadQwen15B.setOnClickListener {
            viewModel.downloadAndLoadModel(ModelCatalog.QWEN_1_5B)
        }
        db.btnDownloadQwen05B.setOnClickListener {
            viewModel.downloadAndLoadModel(ModelCatalog.QWEN_0_5B)
        }
        db.tvModelStatus.text = viewModel.modelStatus.value
        db.tvModelDirectoryHint.text =
            "Vault path: ${ModelCatalog.modelsDir(this).absolutePath}\nFree RAM: ${viewModel.llamaEngine.availableRamMb()} MB"
    }

    private fun setupMemoryPanel(db: DialogSystemDrawerBinding) {
        db.btnImportDocument.setOnClickListener {
            pickDocLauncher.launch(arrayOf("text/plain", "application/pdf", "text/*"))
        }
        db.btnClearAllMemory.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Long-Term Memory & Knowledge Base?")
                .setMessage("This removes stored SQLite user facts, conversation history, and imported TXT/PDF chunks.")
                .setPositiveButton("Clear") { _, _ ->
                    viewModel.memoryRepository.clearAllMemory()
                    viewModel.knowledgeBaseManager.clearKnowledgeBase()
                    refreshDrawerPanels()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun setupVoicePanel(db: DialogSystemDrawerBinding) {
        val voices = viewModel.voiceOutputManager.refreshVoices()
        val voiceLabels = if (voices.isEmpty()) {
            listOf("System Default English Voice")
        } else {
            voices.map {
                val mode = if (it.isNetworkConnectionRequired) "Network" else "Offline"
                "${it.locale.displayCountry.ifBlank { it.locale.language }} · ${it.name} ($mode)"
            }
        }
        db.spinnerEnglishVoices.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, voiceLabels)
        val activeIdx = voices.indexOfFirst { it.name == viewModel.voiceOutputManager.getActiveVoiceName() }.coerceAtLeast(0)
        db.spinnerEnglishVoices.setSelection(activeIdx)
        db.spinnerEnglishVoices.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (voices.isNotEmpty()) {
                    viewModel.voiceOutputManager.selectVoiceByName(voices[position].name)
                    db.tvVoiceDiagText.text = viewModel.voiceOutputManager.getDiagnosticsSummary()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        db.seekSpeechRate.progress = ((viewModel.voiceOutputManager.getSpeechRate() - 0.6f) * 100f).toInt().coerceIn(0, 100)
        db.seekSpeechPitch.progress = ((viewModel.voiceOutputManager.getPitch() - 0.7f) * 100f).toInt().coerceIn(0, 60)

        val sliderListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val rate = 0.6f + db.seekSpeechRate.progress / 100f
                val pitch = 0.7f + db.seekSpeechPitch.progress / 100f
                viewModel.voiceOutputManager.setRateAndPitch(rate, pitch)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }
        db.seekSpeechRate.setOnSeekBarChangeListener(sliderListener)
        db.seekSpeechPitch.setOnSeekBarChangeListener(sliderListener)

        db.btnTestVoice.setOnClickListener {
            viewModel.voiceOutputManager.speak("Hello, I am HELPER. Voice output calibration is active.")
        }

        db.btnDownloadVoskModel.setOnClickListener {
            viewModel.downloadVoskWakeModel()
        }

        db.btnToggleWakeService.setOnClickListener {
            if (HelperForegroundService.isServiceRunning) {
                HelperForegroundService.stop(this)
                viewModel.refreshWakeStatus()
            } else {
                ensureMicPermissionThen {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        HelperForegroundService.start(this)
                        viewModel.refreshWakeStatus()
                    }
                }
            }
        }
    }

    private fun setupSystemPanel(db: DialogSystemDrawerBinding) {
        db.btnOpenWriteSettings.setOnClickListener { showWriteSettingsExplanationDialog() }
        db.btnOpenNotificationAccess.setOnClickListener { showNotificationAccessExplanationDialog() }
        db.btnOpenAccessibility.setOnClickListener { showAccessibilityExplanationDialog() }
        db.btnSwitchLauncher.setOnClickListener {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        db.tvLoraGuide.text = FineTuningGuide.buildSummary()
    }

    private fun refreshDrawerPanels() {
        val db = activeDrawerBinding ?: return
        db.tvDrawerClock.text = SimpleDateFormat("EEE, MMM d · h:mm a", Locale.ENGLISH).format(Date())
        db.tvDrawerTelemetry.text =
            "${viewModel.toolExecutor.getBatterySummary()} · ${viewModel.toolExecutor.getNetworkSummary()}"
        db.btnSetDefaultLauncher.visibility =
            if (viewModel.launcherRepository.isDefaultHomeLauncher()) View.GONE else View.VISIBLE

        val facts = viewModel.memoryRepository.getAllFacts(20)
        db.tvFactsSummary.text = if (facts.isEmpty()) {
            "Stored Facts (0): Talk to HELPER about your preferences or name to remember them."
        } else {
            "Stored Facts (${facts.size}):\n" + facts.joinToString("\n") { "• ${it.key}: ${it.value}" }
        }

        val docs = viewModel.knowledgeBaseManager.listDocuments()
        db.tvDocsSummary.text = if (docs.isEmpty()) {
            "Local Knowledge Base (0 docs): Import .txt or .pdf files for offline RAG."
        } else {
            "Local Knowledge Base (${docs.size} docs):\n" + docs.joinToString("\n") {
                "• ${it.title} (${it.chunkCount} chunks)"
            }
        }

        db.tvVoiceDiagText.text = viewModel.voiceOutputManager.getDiagnosticsSummary()
        viewModel.refreshWakeStatus()
        db.tvWakeWordStatus.text = viewModel.wakeStatus.value

        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        db.tvPermissionsSummary.text = viewModel.toolExecutor.describePermissionsStatus(micGranted)
    }

    private fun showWriteSettingsExplanationDialog() {
        AlertDialog.Builder(this)
            .setTitle("System Brightness Permission")
            .setMessage("HELPER needs Android's Modify System Settings toggle solely so spoken commands like \"set brightness to 40 percent\" work. You can revoke this anytime.")
            .setPositiveButton(R.string.permission_settings_cta) { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            .setNegativeButton(R.string.permission_cancel_cta, null)
            .show()
    }

    private fun showNotificationAccessExplanationDialog() {
        AlertDialog.Builder(this)
            .setTitle("Notification Listener Access")
            .setMessage("Optional: Grant Notification Access only if you want HELPER to read or clear notifications when you explicitly ask. Notifications are never sent outside your phone.")
            .setPositiveButton(R.string.permission_settings_cta) { _, _ ->
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            .setNegativeButton(R.string.permission_cancel_cta, null)
            .show()
    }

    private fun showAccessibilityExplanationDialog() {
        AlertDialog.Builder(this)
            .setTitle("Optional Accessibility Navigation")
            .setMessage(getString(R.string.accessibility_service_description))
            .setPositiveButton(R.string.permission_settings_cta) { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton(R.string.permission_cancel_cta, null)
            .show()
    }
}
