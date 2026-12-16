package com.kribot.companion

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.room.Room
import com.kribot.companion.audio.AndroidAudioTrackPlayer
import com.kribot.companion.audio.SpeechInputController
import com.kribot.companion.behavior.RobotController
import com.kribot.companion.brain.AndroidKeystoreApiKeyStore
import com.kribot.companion.brain.GroqBehaviorPlanner
import com.kribot.companion.brain.QuotaTracker
import com.kribot.companion.domain.SystemTimeProvider
import com.kribot.companion.hardware.BleRobotTransport
import com.kribot.companion.hardware.MockRobotTransport
import com.kribot.companion.memory.KribotDatabase
import com.kribot.companion.memory.RoomRobotRepository
import com.kribot.companion.service.CompanionForegroundService
import com.kribot.companion.ui.CompanionDashboardScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: RobotController
    private lateinit var speechController: SpeechInputController
    private lateinit var audioPlayer: AndroidAudioTrackPlayer
    private lateinit var bleTransport: BleRobotTransport

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            speechController.startListening()
        } else {
            controller.updateListeningState(false, false, true, "Microphone permission denied")
        }
    }

    private val blePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // BLE permissions handled on next scan/connect
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCompanionService()
        }
    }

    private val urgentStopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == CompanionForegroundService.BROADCAST_URGENT_STOP) {
                controller.emergencyStop("NOTIFICATION_STOP")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val db = Room.databaseBuilder(
            applicationContext,
            KribotDatabase::class.java,
            "kribot_companion.db"
        ).build()
        val repository = RoomRobotRepository(db)
        val clock = SystemTimeProvider
        val keyStore = AndroidKeystoreApiKeyStore(applicationContext)
        val quotaTracker = QuotaTracker(clock, repository)
        val mockTransport = MockRobotTransport(clock)
        bleTransport = BleRobotTransport(applicationContext, clock)
        audioPlayer = AndroidAudioTrackPlayer(appScope)

        controller = RobotController(
            scope = appScope,
            clock = clock,
            repository = repository,
            mockTransport = mockTransport,
            bleTransport = bleTransport,
            soundPlayer = audioPlayer,
            keyStore = keyStore,
            quotaTracker = quotaTracker,
            livePlannerFactory = {
                GroqBehaviorPlanner(keyStore = keyStore, quotaTracker = quotaTracker, clock = clock)
            }
        )

        speechController = SpeechInputController(
            context = applicationContext,
            onPartialTranscript = { partial ->
                controller.updateListeningState(
                    listening = true,
                    onDevice = speechController.status.value.isOnDevice,
                    available = speechController.status.value.available,
                    statusMsg = "Hearing: $partial"
                )
            },
            onFinalTranscript = { finalText ->
                controller.updateListeningState(
                    listening = false,
                    onDevice = speechController.status.value.isOnDevice,
                    available = speechController.status.value.available,
                    statusMsg = "Ready"
                )
                controller.submitUserInput(finalText)
            },
            onStopPhraseDetected = {
                controller.emergencyStop("VOICE_STOP")
            },
            onError = { err ->
                controller.updateListeningState(
                    listening = false,
                    onDevice = speechController.status.value.isOnDevice,
                    available = speechController.status.value.available,
                    statusMsg = err
                )
            }
        )
        speechController.refreshAvailability()

        val filter = IntentFilter(CompanionForegroundService.BROADCAST_URGENT_STOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(urgentStopReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(urgentStopReceiver, filter)
        }

        setContent {
            val uiState by controller.uiState.collectAsState()
            val speechStatus by speechController.status.collectAsState()

            // Prevent self-triggering: stop microphone if robot audio is playing
            LaunchedEffect(uiState.isAudioPlaying, speechStatus.isListening) {
                if (uiState.isAudioPlaying && speechStatus.isListening) {
                    speechController.stopListening()
                }
            }

            LaunchedEffect(Unit) {
                while (true) {
                    controller.updateBatteryAndNetwork(readBatteryPercent(), isNetworkAvailable())
                    delay(10_000L)
                }
            }

            MaterialTheme(colorScheme = darkColorScheme()) {
                CompanionDashboardScreen(
                    state = uiState,
                    controller = controller,
                    onPushToListenClick = { handlePushToListen() },
                    onToggleForegroundService = { enable -> toggleForegroundService(enable) },
                    onRequestBlePermissions = { requestBlePermissions() },
                    modifier = Modifier.safeDrawingPadding()
                )
            }
        }
    }

    private fun handlePushToListen() {
        if (speechController.status.value.isListening) {
            speechController.stopListening()
            controller.updateListeningState(
                listening = false,
                onDevice = speechController.status.value.isOnDevice,
                available = speechController.status.value.available,
                statusMsg = "Ready"
            )
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            audioPlayer.cancelAll()
            speechController.startListening()
            val st = speechController.status.value
            controller.updateListeningState(st.isListening, st.isOnDevice, st.available, st.statusText)
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun toggleForegroundService(enable: Boolean) {
        if (!enable) {
            startService(
                Intent(this, CompanionForegroundService::class.java)
                    .setAction(CompanionForegroundService.ACTION_SHUTDOWN)
            )
            controller.updateForegroundServiceRunning(false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startCompanionService()
        }
    }

    private fun startCompanionService() {
        val intent = Intent(this, CompanionForegroundService::class.java)
            .setAction(CompanionForegroundService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
        controller.updateForegroundServiceRunning(true)
    }

    private fun requestBlePermissions() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        blePermissionsLauncher.launch(perms)
    }

    private fun readBatteryPercent(): Int {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: 100
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(urgentStopReceiver)
        } catch (_: Exception) {
        }
        speechController.release()
        audioPlayer.cancelAll()
        appScope.cancel()
    }
}
