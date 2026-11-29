<p align="center">
  <img src="logo.png" alt="Winlator NeuralScale (Ludashi FSR 4 NPU & Multi-Upscaler Fork)" width="600">
</p>

# Winlator NeuralScale

**Winlator NeuralScale** is a performance-focused fork of [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (`5.0` / Winlator Bionic) featuring a **complete, live-switchable multi-backend upscaler suite** powered by **Qualcomm Hexagon HTP NPU offload**, **Adreno Vulkan DP4a compute shaders**, and **Intel XeSS 3.0**, alongside **RTX 2060 DLSS spoofing** and **Winlator VRAM override fixes** for PC games running under Wine / DXVK / vkd3d-proton.

> Tested and verified on **Snapdragon 8 Elite Gen 5 (Adreno 840 + Hexagon HTP v81)** running **Cyberpunk 2077 (DX12)** and **Red Dead Redemption 2 (Vulkan)**.

---

## What This Fork Adds

### 1. Multi-Backend Upscaler Suite (Live In-Game Sidebar Switching)
Route game **DLSS / NVNGX**, **AMD FSR 4 (FidelityFX API 2.0)**, **FSR 3 / FSR 2**, and **Intel XeSS** calls across DX12 (via `vkd3d-proton` zero-copy Vulkan interop) and Vulkan games into any of these backends — switchable **live mid-game** from Winlator's left sidebar without restarting:

| Backend | Execution Target | What It Runs |
| :--- | :--- | :--- |
| **Off** | Passthrough | Clean bilinear bypass (zero upscaler overhead) |
| **FSR 3.1 (GPU)** | Adreno GPU | Analytical temporal upscaling + RCAS sharpening on GPU (also acts as automatic crash-free fallback) |
| **XeSS 3.0 DP4a (GPU)** | Adreno GPU | Official Intel XeSS 3.0 SDK (`libxess.dll`) DP4a compute shaders routed from FFX, FSR 2/3, DLSS, and XeSS games |
| **FSR 4.0.2 INT8 (NPU)** | **Hexagon HTP NPU** + GPU pre/post | Genuine AMD FSR 4.0.2 103-op INT8 neural network compiled on-device via Qualcomm QNN (`libQnnHtpPrepare.so`) with zero-copy `AHardwareBuffer` handoff |
| **FSR 4.1.2 Lite INT8 (NPU)** | **Hexagon HTP NPU** + GPU pre/post | Genuine AMD FidelityFX 2.4.0 FSR 4.1.2 Lite 31-op INT8 neural network running on Hexagon HTP NPU |
| **FSR 4.1.2 Lite INT8 (GPU)** | Adreno GPU DP4a | Same genuine AMD FSR 4.1.2 Lite INT8 model running 100% on GPU SPIR-V DP4a shaders (zero NPU handoff latency) |
| **FSR 4.1.1 Full INT8 (GPU)** | Adreno GPU DP4a | Full 28-pass genuine AMD FSR 4.1.1 INT8 DP4a compute pipeline running directly on Adreno Vulkan |
| **FSR 4.1.1 Full INT8 (NPU)** | **Hexagon HTP NPU** | Uses optional external BananaNative v81 HTP pack if installed, otherwise automatically runs **FSR 4.1.2 Lite on Hexagon NPU** |

### 2. Live Controls & Real-Time HUD Telemetry
- **In-game sidebar controls:** Switch upscaler backend live, toggle **NPU Sync** (zero-frame-delay low-latency) vs **NPU Async** (pipelined concurrent NPU execution), and adjust **RCAS sharpness** on the fly.
- **Live HUD telemetry:** Shows the exact active backend (`FSR4.0-NPU`, `FSR4.1-Lite-NPU`, `FSR4.1-Lite-GPU`, `FSR4.1-Full-GPU`, `XeSS3-DP4a`, `FSR3.1-GPU`, or fallback reason), actual `render → output` resolution, and per-frame **GPU ms** & **NPU ms** timings so you can benchmark every mode side by side.
- **Safe automatic fallback:** If any backend or driver extension is unavailable on a given game/device, the layer falls back cleanly to **FSR 3.1 GPU** instead of crashing or rendering a black screen.

### 3. GPU Spoofing, VRAM Override & Game Compatibility Fixes
- **RTX 2060 DLSS Spoof + Winlator VRAM Override Fix:** Preserves Arxan-safe Vulkan DLSS unlocking (e.g., Red Dead Redemption 2) while properly respecting Winlator's configured Video Memory capacity override (`vkGetPhysicalDeviceMemoryProperties` / DXGI VRAM reporting) instead of capping games at incorrect VRAM limits.
- **Native FidelityFX 2.0 (FSR 4) + FSR 2/3 + XeSS + NGX Bridges:** Automatically intercepts `amd_fidelityfx_{dx12,vk}.dll`, `ffx_fsr3upscaler_x64.dll`, `ffx_fsr2_api_x64.dll`, `libxess.dll`, and `nvngx.dll` via `WINEDLLPATH` + `WINEDLLOVERRIDES` without modifying game directories.
- **Zero-copy Vulkan Layer Injection (`VK_LAYER_WINLATOR_fsr4_npu`):** Automatically injects required Adreno/Turnip Vulkan extensions (`VK_KHR_shader_integer_dot_product`, `VK_KHR_shader_float16_int8`, `VK_KHR_8bit_storage`, `VK_KHR_16bit_storage`, `VK_KHR_buffer_device_address`, `VK_EXT_descriptor_buffer`, `VK_EXT_mutable_descriptor_type`, `VK_KHR_compute_shader_derivatives`, `VK_ANDROID_external_memory_android_hardware_buffer`).

---

## Device Compatibility (Adreno 8xx, 7xx, and Non-Elite Devices)

| Snapdragon SoC / GPU | Hexagon HTP | FSR 4.0.2 & 4.1.2 Lite **(NPU)** | FSR 4.1.2 Lite **(GPU)** & XeSS 3.0 | FSR 4.1.1 Full **(GPU)** | FSR 3.1 **(GPU)** |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **8 Elite Gen 5** (Adreno 840) | **v81** | **Works out of the box** (`V81` bundled) | **Yes** | **Yes** | **Yes** |
| **8 Elite** (Adreno 830) | **v79** | **Works out of the box** (`V79` bundled, auto-compiles on-device) | **Yes** | **Yes** | **Yes** |
| **8 Gen 3 / 8s Gen 4** (Adreno 750 / 825) | **v75** | **Falls back to GPU** *(needs `V75` QNN skel/stub)* | **Yes** (Turnip / newer stock driver) | **Yes** on Turnip *(auto-fallbacks if driver lacks `descriptor_buffer`)* | **Yes** |
| **8 Gen 2 / 8s Gen 3** (Adreno 740 / 735) | **v73** | **Falls back to GPU** *(needs `V73` QNN skel/stub)* | **Yes** (Turnip) | **Yes** on Turnip | **Yes** |
| **Adreno 730 / 6xx / Mali / Xclipse** | v69 / other | **Falls back to GPU** | Requires Vulkan DP4a + FP16 + INT8 | Usually falls back to Lite / FSR 3.1 | **Yes** |

### What Non-8-Elite / Non-8-Elite-Gen-5 Users Should Do Right Now
1. **Adreno 740 / 750 / 825 (Snapdragon 8 Gen 2, 8s Gen 3, 8 Gen 3, 8s Gen 4):**
   - Use a recent **Mesa Turnip** driver (or latest Qualcomm Vulkan driver) so `VK_KHR_shader_integer_dot_product` (DP4a), `shaderFloat16`, `shaderInt8`, `8bit_storage`, and `descriptor_buffer` are exposed.
   - Select **FSR 4.1.2 Lite (GPU)**, **FSR 4.1.1 Full (GPU)**, **XeSS 3.0 DP4a (GPU)**, or **FSR 3.1 (GPU)** — all GPU upscalers work without needing Hexagon v79/v81.
   - If you select an NPU mode on a v73/v75 chip with the current APK, it will **not crash** — it cleanly falls back to GPU until `V73`/`V75` QNN stubs & skels are added (see contributor guide below).
2. **Adreno 6xx / Mali / Xclipse / older devices:**
   - Use **FSR 3.1 (GPU)** (works on virtually any Vulkan 1.1+ GPU), or test **FSR 4.1.2 Lite (GPU)** / **XeSS 3.0 DP4a (GPU)** if your Vulkan driver supports integer dot product (`DP4a`) + FP16/INT8.

---

## Contributor Guide: Adding Full Support for All Devices (AI Agent Prompt)

Because this fork compiles the genuine AMD FSR 4.0.2 and FSR 4.1.2 Lite `.wpack` graphs **on-device** via `libQnnHtpPrepare.so`, extending NPU support to **Snapdragon 8 Gen 3 (HTP v75)**, **Snapdragon 8 Gen 2 / 8s Gen 3 (HTP v73)**, **Snapdragon 7+ Gen 2 / 7 Gen 3 (HTP v69/v73)**, or non-Qualcomm NPUs (MediaTek NeuroPilot / Samsung Exynos / NNAPI) is very straightforward.

If you are a contributor using an AI coding agent (Claude Code, Cursor, Antigravity, Copilot, Codex, etc.), you can clone this repo and paste the prompt below directly into your agent:

```text
Inspect this Winlator-Ludashi fork's multi-backend upscaler implementation in:
- app/src/main/cpp/fsr4npu/fsr4_qnn.c (Qualcomm QNN HTP runtime & on-device .wpack compiler)
- app/src/main/cpp/fsr4npu/fsr4_builtin.c (FSR 4.0.2 NPU pipeline)
- app/src/main/cpp/fsr4npu/fsr412_lite.c (FSR 4.1.2 Lite NPU + GPU pipeline)
- app/src/main/cpp/fsr4npu/fsr411_full_gpu.c (FSR 4.1.1 Full GPU DP4a pipeline)
- app/src/main/cpp/fsr4npu/fsr4_layer.c (Vulkan layer & feature/extension negotiation)
- app/src/main/java/com/winlator/cmod/core/Fsr4NpuManager.java (asset extraction & env setup)

Goal: Extend NPU and GPU upscaler support to Snapdragon 8 Gen 3 (Hexagon HTP v75),
Snapdragon 8 Gen 2 / 8s Gen 3 (Hexagon HTP v73), and other Adreno 7xx / non-Qualcomm devices:

1. Hexagon HTP v73 / v75 NPU support:
   - Bundle matching Qualcomm QAIRT SDK libraries:
     * app/src/main/jniLibs/arm64-v8a/libQnnHtpV75Stub.so and libQnnHtpV73Stub.so
     * app/src/main/assets/fsr4/adsp/libQnnHtpV75Skel.so and libQnnHtpV73Skel.so
   - Register the new skel files in Fsr4NpuManager.java (QNN_NPU_FILES) and bump SHADER_PACK_VERSION.
   - In fsr4_qnn.c, detect the device's Hexagon HTP architecture/VTCM size at runtime instead of
     hardcoding vtcmSizeInMB = 8 and cache subfolder "v81/":
     * Use per-arch cache paths (e.g. v73/, v75/, v79/, v81/) so caches never collide.
     * Cap vtcmSizeInMB to the SoC's available VTCM (e.g. 4 MB on v73, 8 MB on v75/v79/v81) and
       fall back gracefully if graphFinalize rejects custom HTP optimization flags.
2. Adreno 7xx / Mali / Xclipse GPU compatibility:
   - In fsr4_layer.c, verify feature probing for drivers without VK_EXT_descriptor_buffer or
     VK_KHR_compute_shader_derivatives so FSR 4.1.2 Lite GPU works even when 4.1.1 Full GPU
     is unsupported, and add an optional FP16 fallback path for GPUs without DP4a.
3. Optional: Add MediaTek NeuroPilot / Android NNAPI / Vulkan Cooperative Matrix backends using
   the exact same .wpack graph definitions in pack_fsr412_lite_weights.py.
4. Keep all genuine weights untouched (no fake/stubbed weights), verify with ./gradlew :app:assembleDebug
   and apksigner verify, and test fallback behavior when NPU init fails.
```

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
3. Open your Container or Shortcut settings → **Upscaler / FSR 4** to choose your hook mode:
   - **Native FSR 4 / Universal** for games with built-in FSR 4 / FSR 3 / FSR 2 / XeSS (e.g. Cyberpunk 2077).
   - **DLSS Spoof (RTX 2060)** for DLSS games (e.g. Red Dead Redemption 2).
4. Once in-game, swipe open the left Winlator sidebar to live-switch between **Off**, **FSR 3.1 (GPU)**, **XeSS 3.0 DP4a (GPU)**, **FSR 4.0.2 (NPU)**, **FSR 4.1.2 Lite (NPU / GPU)**, and **FSR 4.1.1 Full (GPU)**, toggle **Sync / Async**, and monitor live `GPU ms` / `NPU ms` in the HUD!

---

## Upstream Winlator Ludashi & Credits

This project is forked from [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (based on [Pipetto-crypto/winlator](https://github.com/Pipetto-crypto/winlator) and [brunodev85/winlator](https://github.com/brunodev85/winlator)).

### Upscaler & NPU Credits
- **AMD FidelityFX SDK (FSR 3.1 / FSR 4.0.2 / FSR 4.1.x):** [GPUOpen FidelityFX-SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK)
- **Intel XeSS 3.0 SDK:** [intel/xess](https://github.com/intel/xess)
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
