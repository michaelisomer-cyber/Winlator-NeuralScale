<p align="center">
  <img src="logo.png" alt="Winlator NeuralScale (FSR 4.1.2 Lite NPU/GPU + Snapdragon GSR 2 + FSR 3.1 Fork)" width="600">
</p>

# Winlator NeuralScale

**Winlator NeuralScale** is a performance-focused fork of [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (`5.0` / Winlator Bionic) featuring a **live-switchable NeuralScale upscaler suite** powered by **Qualcomm Hexagon HTP NPU offload (AMD FSR 4.1.1 Full & FSR 4.1.2 Lite)**, **Qualcomm Snapdragon GSR 2**, **Adreno Vulkan DP4a compute shaders**, and **AMD FSR 3.1**, alongside **Smart Automatic 30s switching**, a **Reflex-style low-latency Vulkan FPS limiter**, **RTX 2060 DLSS spoofing**, and **Winlator VRAM override fixes** for PC games running under Wine / DXVK / vkd3d-proton.

> Tested and verified on **Snapdragon 8 Elite Gen 5 (Adreno 840 + Hexagon HTP v81)** running **Cyberpunk 2077 (DX12)** and **Red Dead Redemption 2 (Vulkan)**.

---

## What This Fork Adds

### 1. Live-Switchable NeuralScale Upscaler Suite (In-Game Sidebar)
Route game **DLSS / NVNGX**, **AMD FSR 4 (FidelityFX API 2.0)**, **FSR 3 / FSR 2**, and **Intel XeSS** calls across DX12 (via `vkd3d-proton` zero-copy Vulkan interop) and Vulkan games into any of these modes — switchable **live mid-game** from Winlator's left sidebar without restarting:

| Mode | Execution Target | What It Runs |
| :--- | :--- | :--- |
| **Off** | Passthrough | Clean bilinear bypass (zero upscaler overhead) |
| **Automatic (Smart)** | Hardware + 30s Adaptive | Detects Hexagon NPU support (8 Elite / 8 Elite Gen 5 vs GPU-only chips). On NPU devices, starts on **FSR 4.1.1 Full (NPU Sync when capped, Async uncapped)** and adapts over 30-second averages across Full NPU → Lite NPU → FSR 3.1 → SGSR 2 with wide hysteresis and permanent per-session fault blacklisting. On non-NPU chips, never activates NPU and adapts across FSR 3.1 / SGSR 2 / Lite GPU / Full GPU |
| **FSR 4.1.1 Full (NPU)** | **Hexagon HTP NPU** + 2–3 GPU passes | **Genuine 12-block AMD FSR 4.1.1 Full INT8 neural network** compiled on-device via Qualcomm QNN (`libQnnHtpPrepare.so`) with **zero-copy `AHardwareBuffer` scratch**, native symmetric `SFIXED_POINT_8` graph (109 ops, 0 `Convert` passes, 0 CPU cache flushes), direct output write, SPD auto-exposure skip, and inter-frame Hexagon micro-sleep — saves ~8–10 ms GPU time vs Full GPU! |
| **FSR 4.1.1 Full (GPU)** | Adreno GPU DP4a | Genuine 28-pass AMD FSR 4.1.1 Full INT8 model on GPU DP4a shaders with Tier 1 direct output write (0 `CmdBlitImage`) and conditional SPD skip |
| **FSR 4.1.2 Lite (NPU)** | **Hexagon HTP NPU** + GPU pre/post | Genuine AMD FidelityFX 2.4.0 FSR 4.1.2 Lite INT8 neural network compiled on-device via Qualcomm QNN with zero-copy `AHardwareBuffer` scratch, native signed `SFIXED_POINT_8` graph, direct output write, SPD skip, and inter-frame micro-sleep |
| **FSR 4.1.2 Lite (GPU)** | Adreno GPU DP4a | Same genuine AMD FSR 4.1.2 Lite INT8 model running 100% on GPU SPIR-V DP4a shaders with direct output write, SPD skip, trimmed barriers, and native Adreno wave widths |
| **FSR 3.1 (GPU)** | Adreno GPU | Analytical temporal upscaling + RCAS sharpening on GPU with RDR2 DLSS exposure/reactive/subrect fixes (default on non-NPU devices & universal fallback) |
| **Snapdragon GSR 2 (GPU)** | Adreno GPU | Qualcomm Snapdragon Game Super Resolution 2 (3-pass packed 32-bit YCoCg compute shaders) — lowest GPU frame time & bandwidth |

### 2. Low-Latency Pre-Frame FPS Limiter + NPU Power Profiles
- **Reflex-style Vulkan FPS pacer:** Enforces max 1 frame in flight and sleeps *before* the game grabs input and renders the next frame (fixing Winlator's ~100 ms 3–4 frame swapchain queue stacking at 30/40 FPS and stopping mailbox burst-discarded GPU/NPU frames). Works both with upscalers active and in passive mode when upscalers are Off.
- **Hexagon NPU Micro-Sleep (`Balanced` / `Low` / `Turbo` / `Burst`):** Lets Hexagon HTP clock-gate and power-collapse between frames (`sleepDisable = 0`) instead of burning full-voltage idle heat between 30–60 FPS frames.
- **Live Controls & Real-Time HUD Telemetry:** Switch between all 4 modes live, toggle **NPU Sync** (zero-frame-delay low latency) vs **NPU Async** (pipelined concurrent execution), adjust **RCAS sharpness**, and monitor live `GPU ms` / `NPU ms` timings and `render → output` resolution in the HUD.

### 3. GPU Spoofing, VRAM Override & Game Compatibility Fixes
- **RTX 2060 DLSS Spoof + Winlator VRAM Override Fix:** Preserves Arxan-safe Vulkan DLSS unlocking (e.g., Red Dead Redemption 2) while properly respecting Winlator's configured Video Memory capacity override (`vkGetPhysicalDeviceMemoryProperties` / DXGI VRAM reporting).
- **Native FidelityFX 2.0 (FSR 4) + FSR 2/3 + XeSS + NGX Bridges:** Automatically intercepts `amd_fidelityfx_{dx12,vk}.dll`, `ffx_fsr3upscaler_x64.dll`, `ffx_fsr2_api_x64.dll`, `libxess.dll`, and `nvngx.dll` via `WINEDLLPATH` + `WINEDLLOVERRIDES` without modifying game directories.
- **Zero-copy Vulkan Layer Injection (`VK_LAYER_WINLATOR_fsr4_npu`):** Automatically negotiates required Adreno/Turnip Vulkan extensions (`VK_KHR_shader_integer_dot_product`, `VK_KHR_shader_float16_int8`, `VK_KHR_8bit_storage`, `VK_KHR_16bit_storage`, `VK_KHR_buffer_device_address`, `VK_KHR_compute_shader_derivatives`, `VK_ANDROID_external_memory_android_hardware_buffer`).

---

## Device Compatibility (Adreno 8xx, 7xx, and Non-Elite Devices)

| Snapdragon SoC / GPU | Hexagon HTP | FSR 4.1.2 Lite **(NPU)** | FSR 4.1.2 Lite **(GPU)** | Snapdragon GSR 2 **(GPU)** | FSR 3.1 **(GPU)** |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **8 Elite Gen 5** (Adreno 840) | **v81** | **Works out of the box** (`V81` bundled) | **Yes** | **Yes** | **Yes** |
| **8 Elite** (Adreno 830) | **v79** | **Works out of the box** (`V79` bundled, auto-compiles on-device) | **Yes** | **Yes** | **Yes** |
| **8 Gen 3 / 8s Gen 4** (Adreno 750 / 825) | **v75** | **Falls back to GPU** *(needs `V75` QNN skel/stub)* | **Yes** (Turnip / newer stock driver) | **Yes** | **Yes** |
| **8 Gen 2 / 8s Gen 3** (Adreno 740 / 735) | **v73** | **Falls back to GPU** *(needs `V73` QNN skel/stub)* | **Yes** (Turnip) | **Yes** | **Yes** |
| **Adreno 730 / 6xx / Mali / Xclipse** | v69 / other | **Falls back to GPU** | Requires Vulkan DP4a + FP16 + INT8 | **Yes** | **Yes** |

### Recommendations by Device
- **Snapdragon 8 Elite & 8 Elite Gen 5:** Use **FSR 4.1.2 Lite (NPU)** on **Balanced** power mode (especially paired with the new 30/40 FPS limiter + **NPU Sync**).
- **Snapdragon 8 Gen 2 / 8s Gen 3 / 8 Gen 3 / 8s Gen 4 & older GPUs:** Use **Snapdragon GSR 2** or **FSR 3.1** for maximum FPS, or **FSR 4.1.2 Lite (GPU)** with Mesa Turnip / newer Adreno drivers when you have extra GPU headroom.

---

## Contributor Guide: Adding Older Hexagon NPU Support (v73 / v75)

Because this fork compiles the genuine AMD FSR 4.1.2 Lite `.wpack` graph **on-device** via `libQnnHtpPrepare.so`, extending NPU support to **Snapdragon 8 Gen 3 (HTP v75)** or **Snapdragon 8 Gen 2 / 8s Gen 3 (HTP v73)** is straightforward:

1. Bundle matching Qualcomm QAIRT SDK libraries:
   - `app/src/main/jniLibs/arm64-v8a/libQnnHtpV75Stub.so` / `libQnnHtpV73Stub.so`
   - `app/src/main/assets/fsr4/adsp/libQnnHtpV75Skel.so` / `libQnnHtpV73Skel.so`
2. Register the new skels in `Fsr4NpuManager.java` (`QNN_NPU_FILES`) and bump `SHADER_PACK_VERSION`.
3. In `fsr4_qnn.c`, detect the Hexagon HTP arch & VTCM size at runtime (e.g. `4 MB` on v73, `8 MB` on v75/v79/v81) and use per-arch cache subfolders (`v73/`, `v75/`, `v79/`, `v81/`).

---

## Building From Source

1. Install **Android SDK / NDK** and **MinGW-w64 (`x86_64-w64-mingw32-gcc`)** (only needed if modifying the Windows bridge DLLs in `app/src/main/cpp/fsr4npu_win/`).
2. *(Optional)* Rebuild Windows bridge DLLs:
   ```powershell
   app\src\main\cpp\fsr4npu_win\build_win_dlls.ps1
   ```
3. Build the APK (Gradle automatically downloads `imagefs.tar.zst` and `proton-11.0-7-arm64ec.tar.zst`):
   ```bash
   ./gradlew :app:assembleDebug
   ```
4. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

---

## Installation

1. Download and install the latest APK from this repository's **Releases** section.
2. Launch Winlator and wait for the initial container/asset extraction to complete.
3. Open your Container or Shortcut settings → **NeuralScale Upscaler** to choose your mode and hook:
   - **DLSS + XeSS + FSR (RTX 2060 Spoof)** for DLSS games (e.g. Red Dead Redemption 2, Cyberpunk 2077).
   - **XeSS / FSR 2 / FSR 3 (No GPU Spoof)** for games that already expose FSR/XeSS natively.
4. Once in-game, swipe open the left Winlator sidebar to live-switch between **FSR 3.1**, **Snapdragon GSR 2**, **FSR 4.1 Lite NPU**, and **FSR 4.1 Lite GPU**, toggle **NPU Sync / Async**, set a low-latency **FPS limit**, and monitor live `GPU ms` / `NPU ms` in the HUD.

---

## Upstream Winlator Ludashi & Credits

This project is forked from [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (based on [Pipetto-crypto/winlator](https://github.com/Pipetto-crypto/winlator) and [brunodev85/winlator](https://github.com/brunodev85/winlator)).

### Upscaler & NPU Credits
- **AMD FidelityFX SDK (FSR 3.1 / FSR 4.1.2 Lite):** [GPUOpen FidelityFX-SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK)
- **Qualcomm Snapdragon Game Super Resolution 2 (SGSR 2):** [SnapdragonStudios/snapdragon-gsr](https://github.com/SnapdragonStudios/snapdragon-gsr)
- **OptiScaler:** [optiscaler/OptiScaler](https://github.com/optiscaler/OptiScaler)
- **FSR 4 Vulkan DP4a Reference Pipelines:** [dvj5411/fsr4vk](https://github.com/dvj5411/fsr4vk), [zrprod9-cmyk/vela](https://github.com/zrprod9-cmyk/vela), [puzzled-pancake/fsr4-hexagon](https://github.com/puzzled-pancake/fsr4-hexagon)
- **Qualcomm QNN / QAIRT HTP Runtime:** Qualcomm AI Engine Direct SDK

### Core Winlator Credits
- **Original Winlator** by [brunodev85](https://github.com/brunodev85/winlator)
- **Original Winlator Bionic** by [Pipetto-crypto](https://github.com/Pipetto-crypto/winlator)
- **Winlator Ludashi** by [StevenMXZ](https://github.com/StevenMXZ/Winlator-Ludashi)
- **Winlator (coffincolors fork)** by [coffincolors](https://github.com/coffincolors/winlator)
- Wine, Box86/Box64 ([ptitSeb](https://github.com/ptitSeb)), FEX-Emu, PRoot, Mesa Turnip, DXVK, vkd3d-proton, D8VK, CNC DDraw, Eden LSFG, WinNative, Bannerlator, and DroidDeck.

## License

Winlator Ludashi is licensed under the [GNU General Public License v3.0](LICENSE). Third-party licenses and notices are preserved in [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt).
