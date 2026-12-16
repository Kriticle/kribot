package com.kribot.companion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kribot.companion.behavior.RobotController
import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.PendingApproval
import com.kribot.companion.domain.RobotUiState
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.TransportMode
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompanionDashboardScreen(
    state: RobotUiState,
    controller: RobotController,
    onPushToListenClick: () -> Unit,
    onToggleForegroundService: (Boolean) -> Unit,
    onRequestBlePermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var commandText by remember { mutableStateOf("") }
    var showPlanJson by remember { mutableStateOf(false) }
    var showRealArmDialog by remember { mutableStateOf(false) }

    val tabs = listOf("Controls", "Hardware", "Memory", "Personality", "Settings & Log")

    if (showRealArmDialog) {
        AlertDialog(
            onDismissRequest = { showRealArmDialog = false },
            title = { Text("Confirm Physical Hardware Arm") },
            text = {
                Text(
                    "Real BLE hardware mode is selected. Confirm the robot is on the floor (not a desk), " +
                        "motor driver power/polarity are verified, and you are ready to supervise movement."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRealArmDialog = false
                        controller.arm()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                ) {
                    Text("ARM HARDWARE")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRealArmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF101318))
            .padding(10.dp)
    ) {
        // Persistent Safety Top Bar
        SafetyHeaderBar(
            state = state,
            onStopClick = { controller.emergencyStop("UI_STOP_BUTTON") },
            onArmToggleClick = {
                if (state.armingState == ArmingState.ARMED) {
                    controller.disarm("UI_DISARM")
                } else if (state.transportMode == TransportMode.BLE_REAL) {
                    showRealArmDialog = true
                } else {
                    controller.arm()
                }
            }
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Scrollable body
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 320x240 Logical Eye Preview
            EyeCanvas(
                expression = state.currentExpression,
                connectionState = state.connectionState
            )

            // Status strip below eyes
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "State: ${state.interactionState.name} | Eye: ${state.currentExpression.name}",
                            color = Color(0xFF9BE7FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Act: ${state.currentAction.name}",
                            color = Color(0xFFFFD180),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = state.statusText,
                        color = Color(0xFFE0E6ED),
                        fontSize = 12.sp
                    )
                    Text(
                        text = if (state.settings.useLiveGroq && state.settings.groqKeyConfigured) {
                            "AI Brain: Live Groq (openai/gpt-oss-20b)"
                        } else {
                            "AI Brain: Offline Demo (enter free Groq key in Settings & Log for live AI)"
                        },
                        color = if (state.settings.useLiveGroq && state.settings.groqKeyConfigured) {
                            Color(0xFF81C784)
                        } else {
                            Color(0xFFFFD54F)
                        },
                        fontSize = 11.sp
                    )
                    if (state.lastTranscript.isNotBlank()) {
                        Text(
                            text = "Last input: \"${state.lastTranscript}\" [${state.lastPlannerSource}]",
                            color = Color(0xFFAAB4C0),
                            fontSize = 11.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (state.speechOnDevice) "Speech: on-device" else "Speech: OS service (may use network)",
                            color = Color(0xFF8C97A4),
                            fontSize = 11.sp
                        )
                        TextButton(onClick = { showPlanJson = !showPlanJson }) {
                            Text(if (showPlanJson) "Hide Last Plan" else "Show Last Plan", fontSize = 11.sp)
                        }
                    }
                    if (showPlanJson && state.lastPlanJson.isNotBlank()) {
                        Text(
                            text = state.lastPlanJson,
                            color = Color(0xFFA5D6A7),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF0C0F14), RoundedCornerShape(6.dp))
                                .padding(8.dp)
                        )
                    }
                }
            }

            // Input & Push-to-Listen
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = commandText,
                    onValueChange = { commandText = it },
                    placeholder = { Text("Say e.g. 'act like a cat' or 'when I say potato, dance'", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        if (commandText.isNotBlank()) {
                            controller.submitUserInput(commandText)
                            commandText = ""
                        }
                    }
                ) {
                    Text("Send")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onPushToListenClick,
                    enabled = state.settings.microphoneEnabled && state.speechAvailable,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isListening) Color(0xFFE65100) else Color(0xFF283593),
                        contentColor = Color.White
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (state.isListening) "Listening... (Tap to Stop)" else "Push to Listen")
                }
                OutlinedButton(
                    onClick = { controller.submitUserInput("act like a cat") }
                ) {
                    Text("Demo: Cat", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { controller.submitUserInput("when I say potato, dance") }
                ) {
                    Text("Teach", fontSize = 12.sp)
                }
            }

            // Dashboard Tabs
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color(0xFF1A2029),
                edgePadding = 4.dp
            ) {
                tabs.forEachIndexed { idx, title ->
                    val badge = if (idx == 2 && state.pendingApprovals.isNotEmpty()) {
                        " (${state.pendingApprovals.size})"
                    } else ""
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text("$title$badge", fontSize = 12.sp) }
                    )
                }
            }

            when (selectedTab) {
                0 -> ControlsTab(state, controller)
                1 -> HardwareTab(state, controller, onRequestBlePermissions, onToggleForegroundService)
                2 -> MemoryAndRoutinesTab(state, controller)
                3 -> PersonalityTab(state, controller)
                4 -> SettingsAndLogTab(state, controller)
            }
        }
    }
}

@Composable
private fun SafetyHeaderBar(
    state: RobotUiState,
    onStopClick: () -> Unit,
    onArmToggleClick: () -> Unit
) {
    val armColor = when (state.armingState) {
        ArmingState.ARMED -> Color(0xFF2E7D32)
        ArmingState.DISARMED -> Color(0xFF455A64)
        ArmingState.FAULT_LATCHED -> Color(0xFFE65100)
    }
    val modeLabel = if (state.transportMode == TransportMode.MOCK) "MOCK" else "REAL BLE"

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171C24)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$modeLabel • ${state.connectionState.name}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${state.armingState.name} • Bat ${state.batteryPercent}% • ${if (state.networkOnline) "Net OK" else "Offline"}",
                    color = Color(0xFFB0BEC5),
                    fontSize = 11.sp
                )
            }

            Button(
                onClick = onArmToggleClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = armColor,
                    contentColor = Color.White
                ),
                modifier = Modifier.padding(end = 6.dp)
            ) {
                Text(
                    text = if (state.armingState == ArmingState.ARMED) "DISARM" else "ARM",
                    fontSize = 12.sp
                )
            }

            Button(
                onClick = onStopClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD50000))
            ) {
                Text("STOP", fontWeight = FontWeight.ExtraBold, color = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlsTab(state: RobotUiState, controller: RobotController) {
    val isMock = state.transportMode == TransportMode.MOCK
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = if (isMock) "Manual Movements (Simulated Mock Mode)" else "Manual Movements (Real Hardware)",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MovementAction.entries.forEach { action ->
                val enabled = state.capabilities.enabledActions.contains(action) &&
                    (action == MovementAction.STOP || state.armingState == ArmingState.ARMED)
                OutlinedButton(
                    onClick = { controller.triggerManualAction(action) },
                    enabled = enabled
                ) {
                    Text(
                        text = if (isMock && action != MovementAction.STOP) "${action.name} (Sim)" else action.name,
                        fontSize = 11.sp
                    )
                }
            }
        }

        HorizontalDivider(color = Color(0xFF2B3440))
        Text("Expressions (320×240 Preview)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Expression.entries.forEach { expr ->
                FilterChip(
                    selected = state.currentExpression == expr,
                    onClick = { controller.previewExpression(expr) },
                    label = { Text(expr.name, fontSize = 11.sp) }
                )
            }
        }

        HorizontalDivider(color = Color(0xFF2B3440))
        Text("Synthesized Sound Presets (AudioTrack)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SoundPreset.entries.forEach { sound ->
                OutlinedButton(onClick = { controller.previewSound(sound) }) {
                    Text(sound.name, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun HardwareTab(
    state: RobotUiState,
    controller: RobotController,
    onRequestBlePermissions: () -> Unit,
    onToggleForegroundService: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Transport Mode", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.transportMode == TransportMode.MOCK,
                onClick = { controller.switchTransportMode(TransportMode.MOCK) },
                label = { Text("Mock Coordinator (Default)") }
            )
            FilterChip(
                selected = state.transportMode == TransportMode.BLE_REAL,
                onClick = { controller.switchTransportMode(TransportMode.BLE_REAL) },
                label = { Text("Real ESP32 BLE") }
            )
        }

        if (state.transportMode == TransportMode.MOCK) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Simulated Sensors (Obstacle threshold <= 20 cm)",
                        color = Color(0xFF9BE7FF),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    )
                    Text(
                        "Ultrasonic Distance: ${state.sensors.distanceCm} cm",
                        color = Color.White,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = state.sensors.distanceCm.coerceIn(0, 200).toFloat(),
                        onValueChange = { dist ->
                            controller.updateSimulatedSensors(dist.toInt(), state.sensors.cliffDetected, state.sensors.sensorValid)
                        },
                        valueRange = 0f..200f
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Downward Cliff Detected", color = Color.White, fontSize = 12.sp)
                        Switch(
                            checked = state.sensors.cliffDetected,
                            onCheckedChange = { cliff ->
                                controller.updateSimulatedSensors(state.sensors.distanceCm, cliff, state.sensors.sensorValid)
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Sensors Valid", color = Color.White, fontSize = 12.sp)
                        Switch(
                            checked = state.sensors.sensorValid,
                            onCheckedChange = { valid ->
                                controller.updateSimulatedSensors(state.sensors.distanceCm, state.sensors.cliffDetected, valid)
                            }
                        )
                    }
                    Text("Fault Injection (M4 Tests)", color = Color(0xFFFFAB91), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { controller.injectDropNextAck() }) {
                            Text("Drop ACK", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { controller.injectDropNextDone() }) {
                            Text("Drop DONE", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { controller.injectSimulatedDisconnect() }) {
                            Text("Disconnect", fontSize = 11.sp)
                        }
                    }
                    if (state.connectionState == ConnectionState.DISCONNECTED) {
                        Button(onClick = { controller.reconnectCurrentTransport() }) {
                            Text("Reconnect Mock Session")
                        }
                    }
                }
            }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ESP32 BLE Central", color = Color(0xFF9BE7FF), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = onRequestBlePermissions) { Text("BLE Perms", fontSize = 11.sp) }
                        Button(onClick = { controller.startBleScan() }) { Text("Scan", fontSize = 11.sp) }
                        OutlinedButton(onClick = { controller.reconnectCurrentTransport() }) { Text("Connect", fontSize = 11.sp) }
                    }
                    state.discoveredBleDevices.forEach { dev ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${dev.name} (${dev.address}) ${dev.rssi}dBm", color = Color.White, fontSize = 11.sp)
                            TextButton(onClick = { controller.selectBleDevice(dev.address) }) {
                                Text(if (state.selectedBleAddress == dev.address) "Selected" else "Select")
                            }
                        }
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Foreground Companion Service", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Shows persistent notification with urgent STOP action", color = Color(0xFFAAB4C0), fontSize = 11.sp)
                }
                Switch(
                    checked = state.foregroundServiceRunning,
                    onCheckedChange = onToggleForegroundService
                )
            }
        }
    }
}

@Composable
private fun MemoryAndRoutinesTab(state: RobotUiState, controller: RobotController) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Pending Learning Approvals (${state.pendingApprovals.size})", color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        if (state.pendingApprovals.isEmpty()) {
            Text("No pending approvals. Try: \"when I say potato, dance\" or \"my name is Alex\".", color = Color(0xFF90A4AE), fontSize = 12.sp)
        }
        state.pendingApprovals.forEach { pending ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2430))) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (pending) {
                        is PendingApproval.MemoryApproval -> {
                            Text("Memory Candidate [${pending.memory.type.name}]${if (pending.memory.sensitive) " (SENSITIVE)" else ""}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(pending.memory.text, color = Color(0xFFCFD8DC), fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { controller.approveMemory(pending.id) }) { Text("Approve") }
                                OutlinedButton(onClick = { controller.rejectMemory(pending.id) }) { Text("Reject") }
                            }
                        }
                        is PendingApproval.RoutineApproval -> {
                            Text("Routine Candidate: \"${pending.routine.rawTrigger}\"", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(pending.routine.planJson, color = Color(0xFFA5D6A7), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { controller.approveRoutine(pending.id) }) { Text("Approve") }
                                OutlinedButton(onClick = { controller.rejectRoutine(pending.id) }) { Text("Reject") }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = Color(0xFF2B3440))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Approved Memories (${state.approvedMemories.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            if (state.approvedMemories.isNotEmpty()) {
                TextButton(onClick = { controller.clearAllMemories() }) { Text("Clear All") }
            }
        }
        state.approvedMemories.forEach { mem ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("[${mem.type.name}] ${mem.text}", color = Color.White, fontSize = 12.sp)
                        Text(mem.provenance, color = Color(0xFF78909C), fontSize = 10.sp)
                    }
                    TextButton(onClick = { controller.deleteMemory(mem.id) }) { Text("Delete") }
                }
            }
        }

        HorizontalDivider(color = Color(0xFF2B3440))
        Text("Approved Learned Routines (${state.approvedRoutines.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        state.approvedRoutines.forEach { routine ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Trigger: \"${routine.normalizedTrigger}\"", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        Switch(
                            checked = routine.enabled,
                            onCheckedChange = { controller.setRoutineEnabled(routine.id, it) }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { controller.submitUserInput(routine.rawTrigger) }) { Text("Test Trigger", fontSize = 11.sp) }
                        TextButton(onClick = { controller.deleteRoutine(routine.id) }) { Text("Delete", fontSize = 11.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonalityTab(state: RobotUiState, controller: RobotController) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Simulated Mood Dimensions", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        MoodBar("Happiness", state.mood.happiness, Color(0xFF66BB6A))
        MoodBar("Energy", state.mood.energy, Color(0xFF42A5F5))
        MoodBar("Curiosity", state.mood.curiosity, Color(0xFFFFCA28))
        MoodBar("Boredom", state.mood.boredom, Color(0xFFAB47BC))

        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Autonomy & Quiet Hours", color = Color(0xFF9BE7FF), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Quiet Mode (No idle sound/LLM)", color = Color.White, fontSize = 12.sp)
                    Switch(
                        checked = state.settings.quietModeEnabled,
                        onCheckedChange = { enabled ->
                            controller.updateSettings { it.copy(quietModeEnabled = enabled) }
                        }
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Autonomous Groq Consults (Opt-in, >=60s)", color = Color.White, fontSize = 12.sp)
                    Switch(
                        checked = state.settings.autonomousConsultsEnabled,
                        onCheckedChange = { enabled ->
                            controller.updateSettings { it.copy(autonomousConsultsEnabled = enabled) }
                        }
                    )
                }
            }
        }

        Text("Recent Events (${state.recentEvents.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        state.recentEvents.take(10).forEach { ev ->
            Text(
                text = "[${ev.eventType}] ${ev.summary} -> ${ev.outcome} (${ev.planId ?: "-"})",
                color = Color(0xFFB0BEC5),
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun MoodBar(label: String, value: Float, color: Color) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Color.White, fontSize = 12.sp)
            Text(String.format(Locale.US, "%.2f", value), color = Color(0xFFB0BEC5), fontSize = 12.sp)
        }
        LinearProgressIndicator(
            progress = { value.coerceIn(0f, 1f) },
            color = color,
            trackColor = Color(0xFF263238),
            modifier = Modifier.fillMaxWidth().height(8.dp)
        )
    }
}

@Composable
private fun SettingsAndLogTab(state: RobotUiState, controller: RobotController) {
    var apiKeyInput by remember { mutableStateOf("") }
    var testResultText by remember { mutableStateOf<String?>(null) }
    val uiScope = rememberCoroutineScope()
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2029))) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Groq Planner (openai/gpt-oss-20b)", color = Color(0xFF9BE7FF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    text = if (state.settings.groqKeyConfigured) {
                        "Stored Key (Android Keystore encrypted): ${state.settings.groqKeyHint ?: "****"}"
                    } else {
                        "No API key stored — FakePlanner active offline."
                    },
                    color = Color(0xFFCFD8DC),
                    fontSize = 11.sp
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("Groq API Key (gsk_...)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            controller.saveGroqApiKey(apiKeyInput)
                            apiKeyInput = ""
                        }
                    ) { Text("Save Key", fontSize = 11.sp) }
                    OutlinedButton(onClick = { controller.clearGroqApiKey() }) {
                        Text("Clear", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            testResultText = "Testing..."
                            uiScope.launch {
                                val res = controller.testGroqConnection(apiKeyInput.takeIf { it.isNotBlank() })
                                testResultText = res.fold(
                                    onSuccess = { it },
                                    onFailure = { "Failed: ${it.message}" }
                                )
                            }
                        }
                    ) { Text("Test Conn", fontSize = 11.sp) }
                }
                testResultText?.let {
                    Text(it, color = Color(0xFFFFD54F), fontSize = 11.sp)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Use Live Groq API (when key set)", color = Color.White, fontSize = 12.sp)
                    Switch(
                        checked = state.settings.useLiveGroq,
                        enabled = state.settings.groqKeyConfigured,
                        onCheckedChange = { enabled ->
                            controller.updateSettings { it.copy(useLiveGroq = enabled) }
                        }
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Consent to send transcripts to Groq", color = Color.White, fontSize = 12.sp)
                    Switch(
                        checked = state.settings.cloudTranscriptConsent,
                        onCheckedChange = { enabled ->
                            controller.updateSettings { it.copy(cloudTranscriptConsent = enabled) }
                        }
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Enable Push-to-Listen Microphone", color = Color.White, fontSize = 12.sp)
                    Switch(
                        checked = state.settings.microphoneEnabled,
                        onCheckedChange = { enabled ->
                            controller.updateSettings { it.copy(microphoneEnabled = enabled) }
                        }
                    )
                }

                Text(
                    text = "Local Quota: ${state.quota.requestsToday}/${state.quota.maxPerDay} today • " +
                        "${state.quota.requestsThisMinute}/${state.quota.maxPerMinute} this min " +
                        "(user reserve ${state.quota.reservedForUserToday})",
                    color = Color(0xFFAAB4C0),
                    fontSize = 11.sp
                )
            }
        }

        Text("Debug Log (latest ${state.debugLogs.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Surface(
            color = Color(0xFF0B0E12),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                state.debugLogs.take(40).forEach { entry ->
                    val ts = timeFormat.format(Date(entry.timestampMs))
                    Text(
                        text = "$ts [${entry.sessionId}/${entry.planId ?: "-"}] ${entry.tag}: ${entry.message}",
                        color = Color(0xFFB2DFDB),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}
