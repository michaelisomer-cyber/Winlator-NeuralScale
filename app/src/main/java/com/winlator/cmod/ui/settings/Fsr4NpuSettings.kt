package com.winlator.cmod.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.Fsr4NpuManager
import com.winlator.cmod.core.UpscalerGameModManager
import com.winlator.cmod.xenvironment.ImageFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val PRIMARY_OFF = "off"
private const val PRIMARY_AUTO = "auto"
private const val PRIMARY_FSR3_GPU = "fsr3_gpu"
private const val PRIMARY_SGSR2_GPU = "sgsr2_gpu"
private const val PRIMARY_FSR4_1_LITE_NPU = "fsr4_1_lite_npu"
private const val PRIMARY_FSR4_1_LITE_GPU = "fsr4_1_lite_gpu"
private const val PRIMARY_FSR4_1_FULL_NPU = "fsr4_1_full_npu"
private const val PRIMARY_FSR4_1_FULL_GPU = "fsr4_1_full_gpu"

private val primaryBackendEntries = linkedMapOf(
    PRIMARY_OFF to "Off (Normal Device \u2014 No Spoof)",
    PRIMARY_AUTO to "Automatic (Smart \u2022 30s FPS/Power/Cap)",
    PRIMARY_FSR3_GPU to "FSR 3.1 (GPU \u2022 Safe Default)",
    PRIMARY_SGSR2_GPU to "Snapdragon GSR 2 (Adreno GPU \u2022 Fastest)",
    PRIMARY_FSR4_1_LITE_NPU to "FSR 4.1.2 Lite (Hexagon NPU)",
    PRIMARY_FSR4_1_LITE_GPU to "FSR 4.1.2 Lite (Adreno GPU)",
    PRIMARY_FSR4_1_FULL_NPU to "FSR 4.1.1 Full (Hexagon NPU)",
    PRIMARY_FSR4_1_FULL_GPU to "FSR 4.1.1 Full (Adreno GPU)"
)

private val fsr4HookModeEntries = linkedMapOf(
    Fsr4NpuManager.MODE_DLSS to "DLSS + XeSS + FSR (NVIDIA RTX 2060 Spoof)",
    Fsr4NpuManager.MODE_XESS_FSR to "XeSS / FSR 2 / FSR 3 (No GPU Spoof)",
    Fsr4NpuManager.MODE_AUTO to "Auto (DLSS + XeSS + FSR, RTX 2060 Spoof)",
    Fsr4NpuManager.MODE_NATIVE to "Native FSR 4 + XeSS/FSR (AMD RDNA 4 Spoof)",
    Fsr4NpuManager.MODE_ULTRAPERF to "Ultra Performance (3\u00d7, RTX 2060 Spoof)"
)

private val fsr4PowerEntries = linkedMapOf(
    Fsr4NpuManager.POWER_BALANCED to "Balanced (Recommended \u2022 Micro-Sleep)",
    Fsr4NpuManager.POWER_LOW to "Low Power (30 FPS \u2022 Coolest)",
    Fsr4NpuManager.POWER_TURBO to "Turbo (Fast \u2022 Micro-Sleep)",
    Fsr4NpuManager.POWER_BURST to "Burst (Max Clock \u2022 Pinned)"
)

private fun toPrimaryId(normMode: String, normBackend: String): String {
    if (normMode == Fsr4NpuManager.MODE_OFF) return PRIMARY_OFF
    return when (normBackend) {
        Fsr4NpuManager.BACKEND_AUTO -> PRIMARY_AUTO
        Fsr4NpuManager.BACKEND_FSR3_GPU -> PRIMARY_FSR3_GPU
        Fsr4NpuManager.BACKEND_SGSR2_GPU -> PRIMARY_SGSR2_GPU
        Fsr4NpuManager.BACKEND_FSR4_1_LITE_NPU -> PRIMARY_FSR4_1_LITE_NPU
        Fsr4NpuManager.BACKEND_FSR4_1_LITE_GPU -> PRIMARY_FSR4_1_LITE_GPU
        Fsr4NpuManager.BACKEND_FSR4_1_FULL_NPU -> PRIMARY_FSR4_1_FULL_NPU
        Fsr4NpuManager.BACKEND_FSR4_1_FULL_GPU -> PRIMARY_FSR4_1_FULL_GPU
        else -> PRIMARY_AUTO
    }
}

/**
 * Shared NeuralScale Upscaler settings card.
 *
 * When [showGameProfileSelector] is true (per-game shortcut settings ONLY, never container settings),
 * displays the OptiScaler Compatibility List selector allowing the user to pick either
 * "Standard (Recommended)" or any specific game requiring Luma / Luma UE / REFramework / DLSS mods.
 */
@Composable
fun Fsr4NpuSettingsCard(
    mode: String,
    power: String,
    engine: String = Fsr4NpuManager.BACKEND_AUTO,
    npuSync: String = Fsr4NpuManager.SYNC_ASYNC,
    sharpnessPct: Int = Fsr4NpuManager.DEFAULT_SHARPNESS_PCT,
    antiThrottle: Boolean = false,
    fpsLimit: Int = 0,
    showGameProfileSelector: Boolean = false,
    gameProfile: String = UpscalerGameModManager.PROFILE_STANDARD,
    shortcut: Shortcut? = null,
    onModeChanged: (String) -> Unit,
    onPowerChanged: (String) -> Unit,
    onEngineChanged: (String) -> Unit = {},
    onNpuSyncChanged: (String) -> Unit = {},
    onSharpnessChanged: (Int) -> Unit = {},
    onAntiThrottleChanged: (Boolean) -> Unit = {},
    onGameProfileChanged: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val normMode = Fsr4NpuManager.normalizeMode(mode)
    val normPower = Fsr4NpuManager.normalizePower(power)
    val normBackend = Fsr4NpuManager.normalizeEngine(engine)
    val normSharp = Fsr4NpuManager.normalizeSharpnessPct(sharpnessPct)
    @Suppress("UNUSED_VARIABLE") val ignoredSync = npuSync
    @Suppress("UNUSED_VARIABLE") val ignoredSyncCb = onNpuSyncChanged
    val selectedGameProfile = remember(context, gameProfile) {
        UpscalerGameModManager.getProfile(context, gameProfile)
    }

    val primaryId = toPrimaryId(normMode, normBackend)
    val enabled = normMode != Fsr4NpuManager.MODE_OFF
    val isAuto = Fsr4NpuManager.isAutoBackend(normBackend)
    val isNpu = Fsr4NpuManager.isNpuBackend(normBackend)
    val hasNpuHw = Fsr4NpuManager.hasSupportedHexagonNpu()
    val nvidiaSpoofOn = Fsr4NpuManager.usesNvidiaSpoof(normMode)

    var showGamePicker by remember { mutableStateOf(false) }

    val description = when {
        !enabled ->
            "Normal device mode \u2014 upscaler bridge disabled, no GPU spoofing, and original Wine prefix restored."
        isAuto ->
            if (hasNpuHw)
                "Smart Automatic (Hexagon NPU detected): runs pipelined Async NPU for maximum FPS and efficiency, adapting automatically across FSR 4.1, FSR 3.1, and SGSR 2."
            else
                "Smart Automatic (GPU-only device): never enables NPU; starts safely on FSR 3.1 GPU and adapts over 30-second averages across SGSR 2, FSR 3.1, and Lite GPU."
        normBackend == Fsr4NpuManager.BACKEND_FSR3_GPU ->
            "AMD FSR 3.1 temporal upscaling directly on Adreno GPU (0 NPU W, zero handoff latency, RDR2 DLSS exposure/reactive/subrect fixed)."
        normBackend == Fsr4NpuManager.BACKEND_SGSR2_GPU ->
            "Qualcomm Snapdragon Game Super Resolution 2 (3-pass CS) on Adreno GPU \u2014 packed 32-bit YCoCg bandwidth, lowest GPU frame time."
        normBackend == Fsr4NpuManager.BACKEND_FSR4_1_LITE_NPU ->
            "AMD FSR 4.1.2 Lite INT8 on Hexagon HTP NPU \u2014 zero-copy AHB native S8 graph, inter-frame micro-sleep, direct output write."
        normBackend == Fsr4NpuManager.BACKEND_FSR4_1_LITE_GPU ->
            "AMD FSR 4.1.2 Lite INT8 pure Vulkan DP4a compute on Adreno GPU \u2014 direct output write, SPD skip, native Adreno waves."
        normBackend == Fsr4NpuManager.BACKEND_FSR4_1_FULL_NPU ->
            "AMD FSR 4.1.1 Full INT8 (12-block U-Net) on Hexagon HTP NPU \u2014 zero-copy AHB native S8 graph, fused GPU postpass, inter-frame micro-sleep."
        else ->
            "AMD FSR 4.1.1 Full INT8 (28-pass) pure Vulkan DP4a compute on Adreno GPU \u2014 direct output write and SPD skip."
    }

    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                "NeuralScale Upscaler (DLSS / XeSS / FSR)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SettingsDivider()
        SettingMappedChoice(
            label = "Upscaler Mode",
            selectedId = primaryId,
            entries = primaryBackendEntries,
            onSelectedId = { chosen ->
                if (chosen == PRIMARY_OFF) {
                    onModeChanged(Fsr4NpuManager.MODE_OFF)
                } else {
                    if (!enabled) onModeChanged(Fsr4NpuManager.MODE_DLSS)
                    val newBackend = when (chosen) {
                        PRIMARY_AUTO -> Fsr4NpuManager.BACKEND_AUTO
                        PRIMARY_FSR3_GPU -> Fsr4NpuManager.BACKEND_FSR3_GPU
                        PRIMARY_SGSR2_GPU -> Fsr4NpuManager.BACKEND_SGSR2_GPU
                        PRIMARY_FSR4_1_LITE_NPU -> Fsr4NpuManager.BACKEND_FSR4_1_LITE_NPU
                        PRIMARY_FSR4_1_LITE_GPU -> Fsr4NpuManager.BACKEND_FSR4_1_LITE_GPU
                        PRIMARY_FSR4_1_FULL_NPU -> Fsr4NpuManager.BACKEND_FSR4_1_FULL_NPU
                        else -> Fsr4NpuManager.BACKEND_FSR4_1_FULL_GPU
                    }
                    onEngineChanged(newBackend)
                }
            }
        )
        if (showGameProfileSelector) {
            SettingsDivider()
            Surface(
                onClick = { showGamePicker = true },
                modifier = Modifier.fillMaxWidth(),
                color = Color.Transparent
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Game Compatibility / Mod Hook",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            if (selectedGameProfile.isStandard)
                                "Standard (Recommended \u2022 Auto-Hook)"
                            else
                                "${selectedGameProfile.displayName} (${selectedGameProfile.modBadge})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null)
                }
            }
            if (!selectedGameProfile.isStandard) {
                GameModStatusPanel(
                    profile = selectedGameProfile,
                    shortcut = shortcut
                )
            }
        }
        if (enabled) {
            if (isAuto) {
                SettingsDivider()
                if (fpsLimit > 0) {
                    SettingToggle(
                        label = "Enable Anti-Throttling Mechanism",
                        checked = antiThrottle,
                        onChanged = onAntiThrottleChanged
                    )
                    Text(
                        "Recommended with capped FPS ($fpsLimit FPS): proactively steps to FSR 3.1 near ~42\u00b0C before OEM clock throttling and climbs back at \u226439.5\u00b0C.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                    )
                } else {
                    Text(
                        "Tip: Cap FPS (e.g. 30/40 FPS) in the sidebar or frame-rate limit to keep the GPU cooler and unlock the Anti-Throttling mechanism.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
            if (isNpu || (isAuto && hasNpuHw)) {
                SettingsDivider()
                SettingMappedChoice(
                    label = "Hexagon NPU Power Profile",
                    selectedId = normPower,
                    entries = fsr4PowerEntries,
                    onSelectedId = { onPowerChanged(Fsr4NpuManager.normalizePower(it)) }
                )
            }
            SettingsDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "RCAS Sharpness",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        if (normSharp == 0) "Off" else "$normSharp%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = normSharp.toFloat(),
                    onValueChange = { onSharpnessChanged(it.roundToInt().coerceIn(0, 100)) },
                    valueRange = 0f..100f
                )
            }
            SettingsDivider()
            SettingMappedChoice(
                label = "Game Hook / GPU Spoof",
                selectedId = normMode,
                entries = fsr4HookModeEntries,
                onSelectedId = { onModeChanged(Fsr4NpuManager.normalizeMode(it)) }
            )
            SettingsDivider()
            SettingToggle(
                label = "NVIDIA RTX 2060 / DLSS Spoofing",
                checked = nvidiaSpoofOn,
                onChanged = { enableNvSpoof ->
                    onModeChanged(
                        if (enableNvSpoof) Fsr4NpuManager.MODE_DLSS
                        else Fsr4NpuManager.MODE_XESS_FSR
                    )
                }
            )
        }
    }

    if (showGamePicker && showGameProfileSelector) {
        UpscalerGamePickerDialog(
            selectedId = selectedGameProfile.id,
            onSelected = { chosen ->
                showGamePicker = false
                onGameProfileChanged(chosen.id)
                if (!chosen.isStandard && !chosen.isNotWorking) {
                    if (!enabled) {
                        onModeChanged(
                            if (chosen.preferNoSpoof) Fsr4NpuManager.MODE_XESS_FSR
                            else Fsr4NpuManager.MODE_DLSS
                        )
                        onEngineChanged(
                            if (chosen.avoidFsr4Backend) Fsr4NpuManager.BACKEND_FSR3_GPU
                            else Fsr4NpuManager.BACKEND_AUTO
                        )
                    } else if (chosen.preferNoSpoof && nvidiaSpoofOn) {
                        onModeChanged(Fsr4NpuManager.MODE_XESS_FSR)
                    } else if (chosen.requiresNvidiaSpoof && !nvidiaSpoofOn) {
                        onModeChanged(Fsr4NpuManager.MODE_DLSS)
                    }
                }
            },
            onDismiss = { showGamePicker = false }
        )
    }
}

@Composable
private fun GameModStatusPanel(
    profile: UpscalerGameModManager.GameModProfile,
    shortcut: Shortcut?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember(profile.id) { mutableStateOf<String?>(null) }

    val imageFs = remember(context) { runCatching { ImageFs.find(context) }.getOrNull() }
    val exeDir = remember(shortcut, imageFs, refreshTick) {
        if (shortcut != null) UpscalerGameModManager.resolveShortcutExeDir(imageFs, shortcut.container, shortcut) else null
    }
    val requiresExtMod = profile.requiresExternalMod()
    val cached = remember(profile.id, refreshTick) {
        UpscalerGameModManager.isModCachedOrDropPresent(context, profile)
    }
    val staged = remember(shortcut, exeDir, refreshTick) {
        shortcut != null && UpscalerGameModManager.isModStagedInGameDir(imageFs, shortcut.container, shortcut)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (profile.isNotWorking)
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        else
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    buildString {
                        if (profile.optiPatcher) append("\u2728 ")
                        append(profile.modBadge)
                        if (profile.upscalerInputs.isNotEmpty()) {
                            append(" \u2022 ")
                            append(profile.upscalerInputs)
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (profile.isNotWorking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        profile.isNotWorking -> "Not Supported"
                        profile.isSingleOs -> "OS-Limited"
                        !requiresExtMod -> if (staged) "DLL Staged" else "Ready (Auto)"
                        staged -> "Staged in Game"
                        profile.hasBundledAsset() -> "Built-In Ready"
                        cached -> "Mod Cached"
                        profile.hasDirectDownload() -> "Download Needed"
                        else -> "Manual Mod"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        profile.isNotWorking -> MaterialTheme.colorScheme.error
                        profile.isSingleOs -> MaterialTheme.colorScheme.tertiary
                        !requiresExtMod || staged || cached -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.error
                    }
                )
            }

            val autoSummary = buildList {
                if (profile.launchArgs.isNotEmpty()) add("Launch arg: ${profile.launchArgs}")
                if (profile.dllOverrides.isNotEmpty()) add("DLLs: ${profile.dllOverrides}")
                if (profile.nonLinearColorSpace.isNotEmpty()) add("Non-Linear ${profile.nonLinearColorSpace.uppercase()}")
                if (profile.forceAutoExposure) add("AutoExposure ON")
                if (profile.disableDisplayResMv) add("No DispRes MV")
                if (profile.preferNoSpoof) add("No GPU Spoof")
                else if (profile.requiresNvidiaSpoof) add("RTX Spoof")
                if (profile.stageNgxBridgeInGameDir && !requiresExtMod) add("Stages nvngx_dlss.dll")
                if (profile.disableFsr2Inputs) add("FSR2 hook OFF")
                if (profile.disableFsr3Inputs) add("FSR3 hook OFF")
                if (profile.engineIniRelPath.isNotEmpty() && profile.engineIniPatch.isNotEmpty()) {
                    add(if (profile.engineIniReadOnly) "Auto Engine.ini (RO)" else "Auto Engine.ini")
                }
                if (profile.avoidFsr4Backend) add("FSR 3.1/SGSR2 safe guard")
            }.joinToString(" \u2022 ")
            if (autoSummary.isNotEmpty()) {
                Text(
                    autoSummary,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                profile.instructions,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (profile.secondaryModNote.isNotEmpty()) {
                Text(
                    profile.secondaryModNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            statusMessage?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (profile.hasBundledAsset() && !staged && exeDir != null) {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusMessage = "Installing built-in ${profile.modBadge}..."
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    UpscalerGameModManager.stageModIntoGameDir(context, profile, exeDir)
                                }
                                statusMessage = if (ok) {
                                    "Installed built-in mod into game folder."
                                } else {
                                    "Will install automatically on game launch."
                                }
                                busy = false
                                refreshTick++
                            }
                        }
                    ) {
                        Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Install Built-In")
                    }
                } else if (profile.hasDirectDownload()) {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusMessage = "Downloading ${profile.modBadge}..."
                            scope.launch {
                                val err = withContext(Dispatchers.IO) {
                                    UpscalerGameModManager.downloadModArchive(context, profile)
                                }
                                if (err != null) {
                                    statusMessage = "Download failed: $err"
                                } else {
                                    val stagedNow = withContext(Dispatchers.IO) {
                                        exeDir != null && UpscalerGameModManager.stageModIntoGameDir(context, profile, exeDir)
                                    }
                                    statusMessage = if (stagedNow) {
                                        "Downloaded and installed into game folder."
                                    } else {
                                        "Downloaded to cache (will install automatically on game launch)."
                                    }
                                }
                                busy = false
                                refreshTick++
                            }
                        }
                    ) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        } else {
                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (profile.hasBundledAsset() || cached) "Update Mod" else "Download & Install")
                    }
                }

                if (profile.modInfoUrl.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(profile.modInfoUrl))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                !requiresExtMod -> "Wiki Entry"
                                profile.hasDirectDownload() -> "Wiki"
                                else -> "Get Mod"
                            }
                        )
                    }
                }

                if (staged && exeDir != null) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            UpscalerGameModManager.restoreStagedModFiles(exeDir)
                            statusMessage = "Restored original game files."
                            refreshTick++
                        }
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restore")
                    }
                }
            }
        }
    }
}

private enum class GameFilterTab(val label: String) {
    ALL("All"),
    MODS("Mods & Luma"),
    LUMA_UE("Luma UE"),
    QUIRKS("Workarounds"),
    OPTIPATCHER("OptiPatcher \u2728"),
    VERIFIED("Verified"),
}

@Composable
private fun UpscalerGamePickerDialog(
    selectedId: String,
    onSelected: (UpscalerGameModManager.GameModProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var activeTab by remember { mutableStateOf(GameFilterTab.ALL) }
    val allProfiles = remember(context) { UpscalerGameModManager.getAllProfiles(context) }
    val standardProfile = allProfiles.first()
    val nonStandard = remember(allProfiles) { allProfiles.drop(1) }

    val filteredProfiles = remember(query, activeTab, nonStandard) {
        val q = query.trim().lowercase()
        nonStandard.filter { p ->
            val tabMatch = when (activeTab) {
                GameFilterTab.ALL -> true
                GameFilterTab.MODS ->
                    p.category == UpscalerGameModManager.CAT_UPSCALER_MODS ||
                        p.category == UpscalerGameModManager.CAT_REFRAMEWORK
                GameFilterTab.LUMA_UE -> p.category == UpscalerGameModManager.CAT_LUMA_UE
                GameFilterTab.QUIRKS -> p.category == UpscalerGameModManager.CAT_NATIVE_QUIRKS
                GameFilterTab.OPTIPATCHER -> p.optiPatcher
                GameFilterTab.VERIFIED -> p.category == UpscalerGameModManager.CAT_NATIVE_VERIFIED
            }
            if (!tabMatch) return@filter false
            if (q.isEmpty()) return@filter true
            p.displayName.lowercase().contains(q) ||
                p.modBadge.lowercase().contains(q) ||
                p.category.lowercase().contains(q) ||
                p.upscalerInputs.lowercase().contains(q) ||
                p.instructions.lowercase().contains(q)
        }
    }
    val grouped = remember(filteredProfiles) {
        filteredProfiles.groupBy { it.category }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Select Upscaler Game Mode", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Standard auto-hooks native upscalers, or select any of ${nonStandard.size} games from the OptiScaler Compatibility List (mods, Luma UE, REFramework, launch flags, color-space & INI fixes).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search ${nonStandard.size} games, Luma, REFramework, -dx12...") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) }
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GameFilterTab.entries.forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            label = { Text(tab.label, maxLines = 1) }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    item(key = "standard_header") {
                        GamePickerRow(
                            profile = standardProfile,
                            selected = selectedId == standardProfile.id,
                            onClick = { onSelected(standardProfile) }
                        )
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    }
                    if (filteredProfiles.isEmpty()) {
                        item(key = "empty_search") {
                            Text(
                                "No matching games in this filter.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        grouped.forEach { (category, profiles) ->
                            item(key = "cat_$category") {
                                Text(
                                    "$category (${profiles.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp)
                                )
                            }
                            items(profiles, key = { it.id }) { profile ->
                                GamePickerRow(
                                    profile = profile,
                                    selected = selectedId == profile.id,
                                    onClick = { onSelected(profile) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun GamePickerRow(
    profile: UpscalerGameModManager.GameModProfile,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    buildString {
                        when {
                            profile.isNotWorking -> append("\u274c ")
                            profile.isSingleOs -> append("\u26a0\ufe0f ")
                            profile.optiPatcher -> append("\u2728 ")
                        }
                        append(profile.displayName)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected || profile.isStandard) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (profile.isNotWorking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    buildString {
                        append(profile.modBadge)
                        if (profile.upscalerInputs.isNotEmpty()) {
                            append(" \u2022 ")
                            append(profile.upscalerInputs)
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
