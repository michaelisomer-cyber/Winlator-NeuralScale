package com.winlator.cmod.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.winlator.cmod.core.RootThermalManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RootThermalSettingsCard(
    mode: String,
    allowInherit: Boolean,
    containerMode: String = RootThermalManager.MODE_OFF,
    antiSticky: Boolean,
    waltPrime: Boolean,
    bypassCharging: Boolean,
    cpuTargetC: Int,
    battTargetC: Int,
    onModeChanged: (String) -> Unit,
    onAntiStickyChanged: (Boolean) -> Unit,
    onWaltPrimeChanged: (Boolean) -> Unit,
    onBypassChargingChanged: (Boolean) -> Unit,
    onCpuTargetChanged: (Int) -> Unit,
    onBattTargetChanged: (Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingMode by remember { mutableStateOf<String?>(null) }
    var probingRoot by remember { mutableStateOf(false) }
    var rootDeniedHelp by remember { mutableStateOf<String?>(null) }
    var rootError by remember { mutableStateOf<String?>(null) }
    var calRevision by remember { mutableIntStateOf(0) }
    var debugLogEnabled by remember { mutableStateOf(RootThermalManager.isDebugLogEnabled(context)) }
    val cal = remember(calRevision) { RootThermalManager.readCalibration(context) }

    val resolvedContainerMode = if (containerMode == RootThermalManager.MODE_OFF &&
        RootThermalManager.isRootConfirmedByUser(context)
    ) {
        RootThermalManager.MODE_BALANCED
    } else {
        RootThermalManager.normalizeMode(containerMode, false)
    }

    val effectiveMode = if (allowInherit && mode == RootThermalManager.MODE_INHERIT) {
        resolvedContainerMode
    } else {
        RootThermalManager.normalizeMode(mode, false)
    }
    val isActive = effectiveMode != RootThermalManager.MODE_OFF
    val rootGranted = RootThermalManager.isRootConfirmedByUser(context)

    val modeOptions = remember(allowInherit, resolvedContainerMode, rootGranted) {
        buildMap {
            if (allowInherit) {
                put(
                    RootThermalManager.MODE_INHERIT,
                    "Use Container Setting (${RootThermalManager.modeDisplayName(resolvedContainerMode)})"
                )
            }
            put(RootThermalManager.MODE_OFF, if (rootGranted) "Off" else "Off (No Root)")
            put(RootThermalManager.MODE_BALANCED, "Smart Balanced (Recommended)")
            put(RootThermalManager.MODE_MAX, "Max Performance (Best With Cooler)")
            put(RootThermalManager.MODE_COOL, "Cool & Quiet (Long Battery)")
        }
    }

    val cpuTargetOptions = remember {
        linkedMapOf(
            "0" to "Auto (Learns Your Phone Automatically)",
            "84" to "84°C (Cool)",
            "88" to "88°C",
            "91" to "91°C (Balanced)",
            "94" to "94°C",
            "96" to "96°C (Max Performance)"
        )
    }

    val battTargetOptions = remember {
        linkedMapOf(
            "0" to "Auto (Recommended)",
            "39" to "39°C (Cool)",
            "41" to "41°C",
            "42" to "42°C (Balanced)",
            "44" to "44°C (Max)"
        )
    }

    fun requestModeChange(selected: String) {
        rootError = null
        rootDeniedHelp = null
        if (selected == RootThermalManager.MODE_OFF || selected == RootThermalManager.MODE_INHERIT) {
            onModeChanged(selected)
            return
        }
        if (!RootThermalManager.isRootConfirmedByUser(context)) {
            pendingMode = selected
        } else {
            onModeChanged(selected)
        }
    }

    SettingsCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                "Anti-Throttling & GPU Boost (Root)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (rootGranted) {
                    "Active on rooted devices by default. Unlocks full GPU speed, prevents sudden overheating FPS drops, and automatically restores all phone settings when you exit a game (100% safe, temporary in RAM)."
                } else {
                    "Optional Root feature: unlocks much higher FPS by waking sleepy mobile GPUs, prevents harsh thermal slowdowns, and enables Bypass Charging. Safe & temporary (RAM-only, resets on reboot)."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (rootError != null) {
                Text(
                    rootError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        SettingsDivider()
        SettingMappedChoice(
            "Performance & Cooling Mode",
            mode,
            modeOptions
        ) { selected -> requestModeChange(selected) }

        if (isActive) {
            SettingsDivider()
            SettingToggle("Prevent Stuck Slowdowns", antiSticky) { onAntiStickyChanged(it) }
            SettingsDivider()
            SettingToggle("Smoother Frame Pacing (CPU Boost)", waltPrime) { onWaltPrimeChanged(it) }
            SettingsDivider()
            SettingToggle("Bypass Charging While Plugged In", bypassCharging) { onBypassChargingChanged(it) }
            SettingsDivider()
            SettingMappedChoice(
                "Chip Temp Limit",
                cpuTargetC.toString(),
                cpuTargetOptions
            ) { onCpuTargetChanged(it.toIntOrNull() ?: 0) }
            SettingsDivider()
            SettingMappedChoice(
                "Battery Temp Limit",
                battTargetC.toString(),
                battTargetOptions
            ) { onBattTargetChanged(it.toIntOrNull() ?: 0) }
            SettingsDivider()
            SettingToggle("Save Diagnostic Log (Developers)", debugLogEnabled) { enabled ->
                debugLogEnabled = enabled
                RootThermalManager.setDebugLogEnabled(context, enabled)
            }

            if (cal.cpuCliffC > 0 || cal.gpuCliffC > 0 || cal.battCliffC > 0f) {
                SettingsDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val calText = buildString {
                        append("Auto-Tuned Limits: ")
                        val parts = mutableListOf<String>()
                        if (cal.cpuCliffC > 0) parts.add("CPU ${cal.cpuCliffC}°C→${cal.cpuCliffC - 3}°C")
                        if (cal.gpuCliffC > 0) parts.add("GPU ${cal.gpuCliffC}°C")
                        if (cal.battCliffC > 0f) parts.add("Batt ${"%.1f".format(cal.battCliffC)}°C")
                        append(parts.joinToString(" • "))
                    }
                    Text(
                        calText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF81C995),
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    OutlinedButton(onClick = {
                        RootThermalManager.resetCalibration(context)
                        calRevision++
                        Toast.makeText(context, "Auto-tuned thermal limits reset", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Reset")
                    }
                }
            }
        }
    }

    if (pendingMode != null) {
        val targetMode = pendingMode!!
        AlertDialog(
            onDismissRequest = { if (!probingRoot) { pendingMode = null; rootDeniedHelp = null } },
            title = {
                Text(if (rootDeniedHelp == null) "Enable Root Performance?" else "Root Permission Needed")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (rootDeniedHelp == null) {
                        Text(
                            "Granting Root unlocks much higher & steadier FPS by keeping your GPU awake, stopping sudden thermal drops, and enabling Bypass Charging.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "100% safe (zero brick risk): all changes live temporarily in RAM only, restore when your game closes, and reset automatically on reboot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "Root access wasn't detected yet. If your phone is rooted, open your root manager app (Magisk, KernelSU, or APatch), grant Superuser permission to Winlator, and tap Try Again.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "If your phone is not rooted, tap Continue Without Root to keep this feature off.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (probingRoot) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Checking root permission...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !probingRoot,
                    onClick = {
                        RootThermalManager.setRootConfirmedByUser(context, false, "")
                        pendingMode = null
                        rootDeniedHelp = null
                        onModeChanged(RootThermalManager.MODE_OFF)
                    }
                ) {
                    Text("Continue Without Root")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !probingRoot,
                    onClick = {
                        probingRoot = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                RootThermalManager.probeRoot(context)
                            }
                            probingRoot = false
                            if (res.granted) {
                                rootError = null
                                rootDeniedHelp = null
                                pendingMode = null
                                RootThermalManager.markRootOnboardingComplete(context)
                                onModeChanged(targetMode)
                                Toast.makeText(context, "Root verified — Smart Anti-Throttling enabled!", Toast.LENGTH_SHORT).show()
                            } else {
                                RootThermalManager.setRootConfirmedByUser(context, false, "")
                                rootDeniedHelp = res.detail
                                rootError = "Root not detected — open your root manager app (Magisk / KernelSU / APatch) to grant Superuser permission to Winlator."
                                onModeChanged(RootThermalManager.MODE_OFF)
                            }
                        }
                    }
                ) {
                    Text(if (rootDeniedHelp == null) "Continue With Root" else "Try Again")
                }
            }
        )
    }
}
