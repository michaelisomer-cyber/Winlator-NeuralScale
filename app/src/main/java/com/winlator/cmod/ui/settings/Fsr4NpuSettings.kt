package com.winlator.cmod.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.winlator.cmod.core.Fsr4NpuManager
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
    PRIMARY_FSR4_1_FULL_NPU to "FSR 4.1.1 Full (Hexagon NPU \u2022 Best Quality)",
    PRIMARY_FSR4_1_FULL_GPU to "FSR 4.1.1 Full (Adreno GPU \u2022 Optimized)"
)

private val npuSyncEntries = linkedMapOf(
    Fsr4NpuManager.SYNC_SYNC to "Sync (Low Latency \u2022 Same Frame)",
    Fsr4NpuManager.SYNC_ASYNC to "Async (Pipelined \u2022 Higher Throughput)"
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

/** Shared NeuralScale Upscaler settings card (Automatic + 6 manual modes). */
@Composable
fun Fsr4NpuSettingsCard(
    mode: String,
    power: String,
    engine: String = Fsr4NpuManager.BACKEND_AUTO,
    npuSync: String = Fsr4NpuManager.SYNC_ASYNC,
    sharpnessPct: Int = Fsr4NpuManager.DEFAULT_SHARPNESS_PCT,
    antiThrottle: Boolean = false,
    fpsLimit: Int = 0,
    onModeChanged: (String) -> Unit,
    onPowerChanged: (String) -> Unit,
    onEngineChanged: (String) -> Unit = {},
    onNpuSyncChanged: (String) -> Unit = {},
    onSharpnessChanged: (Int) -> Unit = {},
    onAntiThrottleChanged: (Boolean) -> Unit = {},
) {
    val normMode = Fsr4NpuManager.normalizeMode(mode)
    val normPower = Fsr4NpuManager.normalizePower(power)
    val normBackend = Fsr4NpuManager.normalizeEngine(engine)
    val normSync = Fsr4NpuManager.normalizeNpuSync(npuSync)
    val normSharp = Fsr4NpuManager.normalizeSharpnessPct(sharpnessPct)

    val primaryId = toPrimaryId(normMode, normBackend)
    val enabled = normMode != Fsr4NpuManager.MODE_OFF
    val isAuto = Fsr4NpuManager.isAutoBackend(normBackend)
    val isNpu = Fsr4NpuManager.isNpuBackend(normBackend)
    val hasNpuHw = Fsr4NpuManager.hasSupportedHexagonNpu()
    val nvidiaSpoofOn = Fsr4NpuManager.usesNvidiaSpoof(normMode)

    val description = when {
        !enabled ->
            "Normal device mode \u2014 upscaler bridge disabled, no GPU spoofing, and original Wine prefix restored."
        isAuto ->
            if (hasNpuHw)
                "Smart Automatic (Hexagon NPU detected): starts on FSR 4.1.1 Full NPU (Sync when capped, Async uncapped) and adapts over 30-second averages across Full NPU, Lite NPU, FSR 3.1, and SGSR 2 with loop-proof blacklisting."
            else
                "Smart Automatic (GPU-only device): never enables NPU; starts safely on FSR 3.1 GPU and adapts over 30-second averages across SGSR 2, FSR 3.1, Lite GPU, and Full GPU."
        normBackend == Fsr4NpuManager.BACKEND_FSR3_GPU ->
            "AMD FSR 3.1 temporal upscaling directly on Adreno GPU (0 NPU W, zero handoff latency, RDR2 DLSS exposure/reactive/subrect fixed)."
        normBackend == Fsr4NpuManager.BACKEND_SGSR2_GPU ->
            "Qualcomm Snapdragon Game Super Resolution 2 (3-pass CS) on Adreno GPU \u2014 packed 32-bit YCoCg bandwidth, lowest GPU frame time."
        normBackend == Fsr4NpuManager.BACKEND_FSR4_1_FULL_NPU ->
            "Genuine 12-block AMD FSR 4.1.1 Full INT8 on Hexagon HTP NPU \u2014 zero-copy AHB native S8 graph, only 2\u20133 GPU passes (~8\u201310 ms saved vs Full GPU), inter-frame micro-sleep, direct output write."
        normBackend == Fsr4NpuManager.BACKEND_FSR4_1_FULL_GPU ->
            "Genuine 28-pass AMD FSR 4.1.1 Full INT8 on Adreno GPU DP4a \u2014 highest fidelity GPU fallback with Tier 1 direct output write and conditional SPD skip."
        normBackend == Fsr4NpuManager.BACKEND_FSR4_1_LITE_NPU ->
            "AMD FSR 4.1.2 Lite INT8 on Hexagon HTP NPU \u2014 zero-copy AHB native S8 graph, inter-frame micro-sleep, direct output write."
        else ->
            "AMD FSR 4.1.2 Lite INT8 pure Vulkan DP4a compute on Adreno GPU \u2014 direct output write, SPD skip, native Adreno waves."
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
            if (isNpu) {
                SettingsDivider()
                SettingMappedChoice(
                    label = "NPU Sync Mode",
                    selectedId = normSync,
                    entries = npuSyncEntries,
                    onSelectedId = { onNpuSyncChanged(Fsr4NpuManager.normalizeNpuSync(it)) }
                )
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
}
