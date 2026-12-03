<p align="center">
  <img src="logo.png" alt="Winlator NeuralScale (Smart Auto + Anti-Throttling + FSR 3.1 + Snapdragon GSR 2 Fork)" width="600">
</p>

# Winlator NeuralScale

**Winlator NeuralScale** is a performance-focused fork of [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (`5.0` / Winlator Bionic) featuring a **live-switchable temporal upscaler suite** powered by **AMD FSR 3.1 (Adreno GPU)** and **Qualcomm Snapdragon GSR 2 (Adreno GPU)**, alongside **Smart Automatic (30s) switching**, a **proactive thermal Anti-Throttling mechanism** (under Automatic + capped FPS), a **Reflex-style low-latency Vulkan FPS limiter**, **RTX 2060 DLSS spoofing**, and **Winlator VRAM override fixes** for PC games running under Wine / DXVK / vkd3d-proton.

> Tested and verified on **Snapdragon 8 Elite Gen 5 (Adreno 840)** running **Cyberpunk 2077 (DX12)** and **Red Dead Redemption 2 (Vulkan)**.

---

## What This Fork Adds

### 1. Live-Switchable Upscaler Suite (In-Game Sidebar)
Route game **DLSS / NVNGX**, **AMD FSR 4 (FidelityFX API 2.0)**, **FSR 3 / FSR 2**, and **Intel XeSS** calls across DX12 (via `vkd3d-proton` zero-copy Vulkan interop) and Vulkan games into any of these active modes — switchable **live mid-game** from Winlator's left sidebar without restarting:

| Mode | Execution Target | What It Runs |
| :--- | :--- | :--- |
| **Off** | Passthrough | Clean bilinear bypass (zero upscaler overhead) |
| **Automatic (Smart 30s)** | Adaptive GPU + Anti-Throttling | Starts on **FSR 3.1 (GPU)** and adapts over 30-second gameplay averages between **FSR 3.1** and **Snapdragon GSR 2** with wide hysteresis and loop-proof blacklisting. When FPS is capped, unlocks **Enable Anti-Throttling Mechanism** to proactively drop to **Snapdragon GSR 2** near ~42 °C (`getThermalHeadroom() >= 0.88`) before OEM throttling hits, then climbs back to **FSR 3.1** once cooled (`<= 39.5 °C`) |
| **FSR 3.1 (GPU)** | Adreno GPU | Analytical temporal upscaling + RCAS sharpening on GPU with 3×3 closest-depth MV dilation, YCoCg variance neighborhood clipping, and RDR2 DLSS exposure / `BiasCurrentColorMask` reactive mask / subrect fixes |
| **Snapdragon GSR 2 (GPU)** | Adreno GPU | Qualcomm Snapdragon Game Super Resolution 2 (3-pass packed 32-bit YCoCg compute shaders) — lowest GPU frame time & memory bandwidth |

### Deprecated / Disabled: AMD FSR 4.1 (Full 4.1.1 & Lite 4.1.2 — NPU & GPU)
> **Status:** The full FSR 4.1 source code, SPIR-V shaders, and optimized **87-op zero-copy Hexagon HTP v81/v79 NPU graph** (`~4.0 ms` HTP / `~3.5 ms` GPU on Snapdragon 8 Elite Gen 5) are preserved in this repository (`fsr411_full_gpu.c`, `fsr412_lite.c`, `fsr4_qnn.c`, `pack_fsr411_full_npu.py`), **but FSR 4.1 NPU & GPU options are disabled in the UI and runtime** (`WL_ENABLE_DEPRECATED_FSR41 = 0`, `ENABLE_DEPRECATED_FSR41 = false`).
>
> **Why disabled (Ghosting / Temporal Trailing Bug):** While static image quality and sharpness are excellent, **both the NPU and GPU FSR 4.1 paths suffer from heavy moving-object ghosting (multiple trailing afterimages / double-vision behind fast-moving objects)** in DLSS/NGX games such as Red Dead Redemption 2 (Vulkan). Unlike FSR 3.1 (which applies subrect offsets, reads the game's `BiasCurrentColorMask` reactive mask, and uses aggressive YCoCg variance AABB neighborhood clipping to discard mismatched history), the bundled single-variant FSR 4.1 prepass SPIR-V relies strictly on motion-vector reprojection of `img_hist` and `img_recurrent` without a reactive mask, and legacy DLSS 2.x NGX parameter gaps (`MV.Scale` / `Jitter.Offset` / `Create.Flags` legacy `#\x..` keys and fixed depth/subrect assumptions) cause broken history reprojection on fast motion.

### 2. Low-Latency Pre-Frame FPS Limiter + Proactive Anti-Throttling
- **Reflex-style Vulkan FPS pacer:** Enforces max 1 frame in flight and sleeps *before* the game grabs input and renders the next frame (fixing Winlator's ~100 ms 3–4 frame swapchain queue stacking at 30/40 FPS and stopping mailbox burst-discarded frames). Works both with upscalers active and in passive mode when upscalers are Off.
- **Proactive Anti-Throttling Mechanism (Automatic Mode + Capped FPS only):** Polls Android's `PowerManager.getThermalHeadroom(10)` and battery temperature without root. Stepping down before the ~43–44 °C OEM clock-throttling cliff keeps frame pacing flat instead of letting the OS violently slash Adreno clocks.
- **Live Controls & Real-Time HUD Telemetry:** Switch modes live, adjust **RCAS sharpness**, set a low-latency **FPS limit**, and monitor live `GPU ms` timings and `render → output` resolution in the HUD.

### 3. GPU Spoofing, VRAM Override & Game Compatibility Fixes
- **RTX 2060 DLSS Spoof + Winlator VRAM Override Fix:** Preserves Arxan-safe Vulkan DLSS unlocking (e.g., Red Dead Redemption 2) while properly respecting Winlator's configured Video Memory capacity override (`vkGetPhysicalDeviceMemoryProperties` / DXGI VRAM reporting).
- **Native FidelityFX 2.0 (FSR 4) + FSR 2/3 + XeSS + NGX Bridges:** Automatically intercepts `amd_fidelityfx_{dx12,vk}.dll`, `ffx_fsr3upscaler_x64.dll`, `ffx_fsr2_api_x64.dll`, `libxess.dll`, and `nvngx.dll` via `WINEDLLPATH` + `WINEDLLOVERRIDES` without modifying game directories.
- **Zero-copy Vulkan Layer Injection (`VK_LAYER_WINLATOR_fsr4_npu`):** Automatically negotiates required Adreno/Turnip Vulkan extensions.

---

## Device Compatibility

| GPU / SoC | FSR 3.1 **(GPU)** | Snapdragon GSR 2 **(GPU)** | Smart Automatic + Anti-Throttling |
| :--- | :---: | :---: | :---: |
| **Snapdragon 8 Elite Gen 5** (Adreno 840) | **Yes** | **Yes** | **Yes** |
| **Snapdragon 8 Elite** (Adreno 830) | **Yes** | **Yes** | **Yes** |
| **Snapdragon 8 Gen 3 / 8s Gen 4** (Adreno 750 / 825) | **Yes** | **Yes** | **Yes** |
| **Snapdragon 8 Gen 2 / 8s Gen 3** (Adreno 740 / 735) | **Yes** | **Yes** | **Yes** |
| **Adreno 730 / 6xx / Mali / Xclipse** | **Yes** | **Yes** | **Yes** |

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
4. Once in-game, swipe open the left Winlator sidebar to live-switch between **Automatic (Smart 30s)**, **FSR 3.1**, and **Snapdragon GSR 2**, set a low-latency **FPS limit** (which also unlocks **Anti-Throttling** in Automatic mode), and monitor live `GPU ms` in the HUD.

---

## Upstream Winlator Ludashi & Credits

This project is forked from [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (based on [Pipetto-crypto/winlator](https://github.com/Pipetto-crypto/winlator) and [brunodev85/winlator](https://github.com/brunodev85/winlator)).

### Upscaler & NPU Credits
- **AMD FidelityFX SDK (FSR 3.1 / FSR 4.1):** [GPUOpen FidelityFX-SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK)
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
