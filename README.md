<p align="center">
  <img src="logo.png" alt="Winlator NeuralScale (FSR 4.1 Full & Lite NPU/GPU + GPU Boost + Universal Anti-Throttling + SGSR 2 + FSR 3.1 Fork)" width="600">
</p>

# Winlator NeuralScale

**Winlator NeuralScale** is a performance-focused fork of [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (`5.0` / Winlator Bionic) featuring a **live-switchable NeuralScale upscaler suite** powered by **Qualcomm Hexagon HTP NPU offload (AMD FSR 4.1.1 Full & FSR 4.1.2 Lite)**, **Adreno Vulkan DP4a compute shaders**, **Qualcomm Snapdragon GSR 2**, and **AMD FSR 3.1**, alongside a **Universal RAM-Only Root Anti-Throttling & Adreno GPU Boost engine**, a **Reflex-style low-latency Vulkan FPS limiter**, **RTX 2060 DLSS spoofing**, and **realistic Android VRAM/RAM reporting** for PC games running under Wine / DXVK / vkd3d-proton.

> Hardware-validated across 5 instrumented benchmark sessions on **Snapdragon 8 Elite Gen 5 (Adreno 840 + Hexagon HTP v81)** running **Cyberpunk 2077 (DX12)** and **Red Dead Redemption 2 (Vulkan)**.
>
> **Developers & AI Agents:** Want to port our Hexagon NPU offload, Adreno GMU GPU clock unlock, or Universal RAM-Only Anti-Throttling stack? Read the complete, mistake-proof blueprint in [**`AI_AGENT_REPLICATION_GUIDE.md`**](AI_AGENT_REPLICATION_GUIDE.md) (and additional deep dives in [`docs/`](docs/)).

---

## Why Use Root? (Measured Performance & Anti-Throttling Gains)

Winlator NeuralScale works great **without root** (all Low-Power Async FSR 4.1 Full & Lite NPU optimizations, ADPF game hints, and runtime helpers are 100% root-free). However, if your phone is rooted (Magisk, KernelSU / KernelSU Next, APatch, or temporary root), enabling Root on first launch unlocks **massive, hardware-measured gains**:

| Metric (Measured on Snapdragon 8 Elite Gen 5, `1600×900`) | Stock Android (No Root) | **With Root Enabled (RAM-Only)** | Real Gain |
| :--- | :---: | :---: | :--- |
| **Native FPS (Upscaler Off)** | `40.4 FPS` @ `8.1–9.2 W` *(GPU asleep at `655 MHz`)* | **`51.3–52.4 FPS`** @ **`8.7–8.8 W`** *(GPU `1000 MHz`, `59°C`)* | **+25–30% FPS & +37% FPS/W** |
| **Sustained Thermal Stability** | Sudden OEM hard-throttle drops (`45 → 20 FPS` slams) | **Smooth flat plateaus** (`0` OEM hard-throttle trips) | **Zero stutter / zero cliff drops** |
| **Plugged-In Battery Temp** | Heats rapidly (`40–44°C` battery while charging) | **Auto Bypass Charging** (`27–32°C` battery while plugged in) | **Cooler & healthier battery** |
| **Device Safety (Locked Bootloader)** | — | **100% RAM-only** (`/sys` & `/proc`), auto-restores on exit | **Zero brick risk (resets on reboot)** |

### Why Root Makes Such a Huge Difference on Modern Phones
1. **Wakes Up "Sleepy" Snapdragon GPUs (+25–30% FPS in Every Game):** Modern Qualcomm Adreno GPUs (`dcvs_mode=0x1`) misread choppy FEX/Wine/DXVK draw calls as light workloads and park at **`~600–680 MHz`** (leaving ~45% of your GPU unused even at `52°C`!). Our **Closed-Loop GPU Demand Floor** gently steps `min_clock_mhz` up only during active 3D gameplay (and re-asserts against OEM GameOpt resets), then drops right back to `160 MHz` in menus, loading screens, or heat.
2. **Stops Harsh OEM Thermal Throttling Before It Hits:** Instead of letting your phone overheat and violently slash clocks, our **Equilibrium-Damped PD Thermal Balancer** watches live CPU, GPU, and battery temperature slopes (`T + dT/dt`), trims clocks smoothly by 1 step before the cliff, auto-learns your specific phone's thermal limits, adapts automatically when you attach a phone cooler, and clears sticky OEM slowdowns once cooled.
3. **Smoother Frame Pacing (WALT CPU Assist):** Fixes conservative OEM scheduler settings (`hispeed_load = 90` on unwhitelisted apps like Winlator) so draw-call bursts feed the GPU smoothly.
4. **Automatic Bypass Charging:** Powers the phone directly from your charger while gaming (on supported devices like OnePlus/Oppo/Xiaomi/etc.), eliminating charging heat completely.
5. **100% Safe & Automatic:** Never touches `/system`, `/vendor`, `/boot`, `/persist`, or hardware thermal shutdown trips. On rooted devices, **Smart Balanced** Anti-Throttling is enabled automatically after you accept the first-launch Root setup dialog.

---

## What This Fork Adds

### 1. Live-Switchable NeuralScale Upscaler Suite (In-Game Sidebar)
Route game **DLSS / NVNGX**, **AMD FSR 4 (FidelityFX API 2.0)**, **FSR 3 / FSR 2**, and **Intel XeSS** calls across DX12 (via `vkd3d-proton` zero-copy Vulkan interop) and Vulkan games into any of these active modes — switchable **live mid-game** from Winlator's left sidebar without restarting:

| Mode | Execution Target | What It Runs |
| :--- | :--- | :--- |
| **Off** | Passthrough | Clean bilinear bypass (zero upscaler overhead) |
| **FSR 4.1.1 Full (NPU)** *(Recommended on HTP v79/v81)* | **Hexagon HTP NPU (Async)** + GPU pre/post | Full 12-block AMD FSR 4.1.1 INT8 U-Net compiled on-device via Qualcomm QNN into **8 MB VTCM** with zero-copy `AHardwareBuffer` sharing, fixed descriptor bindings (`11u` + `62u`, zero ghosting), low-power `async_eco` (`~5.0 ms` HTP / `~3.8 ms` GPU), and Ultra Performance (`3×`) support. On HTP v81, runs virtually as fast as Lite NPU Async while delivering full FSR 4.1 image quality! |
| **FSR 4.1.1 Full (GPU)** | Adreno GPU DP4a | Full 28-pass AMD FSR 4.1.1 INT8 pipeline running on GPU DP4a shaders with Tier 1.1 direct output write and Tier 1.2 SPD skip |
| **FSR 4.1.2 Lite (NPU)** | **Hexagon HTP NPU (Async)** + GPU pre/post | Genuine AMD FidelityFX 2.4.0 FSR 4.1.2 Lite INT8 model compiled on-device via QNN with zero-copy `AHardwareBuffer` scratch, native signed `SFIXED_POINT_8` graph, Ultra Performance (`426×240` min) support, and `async_eco` low-power scheduling (+25% faster & better FPS/W than Lite GPU!) |
| **FSR 4.1.2 Lite (GPU)** | Adreno GPU DP4a | Same genuine AMD FSR 4.1.2 Lite INT8 model running 100% on GPU SPIR-V DP4a shaders with direct output write, SPD skip, and native Adreno wave widths |
| **FSR 3.1 (GPU)** | Adreno GPU | Analytical temporal upscaling + RCAS sharpening on GPU with 3×3 closest-depth MV dilation, YCoCg variance neighborhood clipping, and RDR2 DLSS exposure / reactive mask / subrect fixes |
| **Snapdragon GSR 2 (GPU)** | Adreno GPU | Qualcomm Snapdragon Game Super Resolution 2 (3-pass packed 32-bit YCoCg compute shaders) — lowest GPU frame time & memory bandwidth |

### 2. Low-Power Non-Blocking GPU-Event Async Hexagon NPU (Zero Root Needed!)
- **Always-On Non-Blocking GPU-Event Async Execution (Sync Removed):** Double-buffered zero-copy `AHardwareBuffer` slots synchronize Hexagon HTP with the GPU strictly via GPU-side `vkCmdWaitEvents` / `vkCmdResetEvent` (`cpuWait = 0.00 ms`, GPU busy **96–99%**). Legacy blocking Sync mode has been removed from both FSR 4.1 Full and FSR 4.1 Lite so every user automatically gets peak non-blocking Async performance, alongside batched Vulkan image layout transitions (cutting 12 barriers/frame down to 2).
- **3-Layer RAM-Only KGSL GPU Clock Control (Root):** Locks all 3 RAM-only KGSL ceiling nodes (`devfreq/max_freq` / `max_gpuclk`, `max_clock_mhz`, `max_pwrlevel`), actively snaps back OEM upward clock spikes without mis-blaming our own cap, clears downward OEM thermal clamps when safely under ceiling, and runs thermodynamic die targets (`93–95°C` GPU / `95–97°C` CPU, hard safety `97°C` GPU / `99°C` CPU / `44.8°C` battery) — 100% volatile RAM-only with automatic restore on exit.
- **External Controller Fixes & In-Game Side Menu Setup:** Fixed custom controller bindings breaking unmapped sticks/triggers/buttons, fixed hybrid/touchpad controllers (DualSense, PS4, Flydigi, GameSir, 8BitDo) being rejected by `SOURCE_MOUSE`, added universal `"Any External Controller"` wildcard mapping + manual button/axis picker + 1-tap Xbox Defaults, and added a dedicated **External Controllers** card directly in the in-game **Input** side menu (live slots, Rescan, Add/Map, Block/Unblock, Vibration Slots).
- **Adaptive `async_eco` QNN Power Profiles + `HMX_TIMEOUT_INTERVAL_US`:** Exploits Async's parallel frame slack by running Hexagon HTP & HMX at `POWER_SAVER` / `SVS` with `rpcPoll = 0` and `HMX_TIMEOUT = 250 µs` (saving **~1.6–2.4 W** with zero FPS loss), while automatically upshifting if a light game exceeds ~135+ FPS.
- **Zero-Spin / Zero-Poll NPU Worker:** Worker threads are pinned off Prime cores (`sched_setaffinity`) and replace busy-spinning / 50 µs timer storms with adaptive sleep waits.
- **Cross-Worker Idle Guard (`last_exec_ms`):** Switching live between **FSR 4.1 Full NPU ↔ FSR 4.1 Lite NPU** keeps both at `~4.0–5.5 ms` without dormant worker timers wiping shared HTP voltage corners.

### 3. Reflex-Style FPS Limiter, Safe Runtime Helpers & VRAM Fixes
- **Pre-Frame Vulkan FPS Limiter:** Enforces max 1 frame in flight and paces *before* input capture and rendering (eliminating Winlator's 3–4 frame swapchain queue latency at 30/40 FPS).
- **Safe Under-the-Hood Zero-Root Helpers:** `SafeRuntimeTuning` (FEX launcher config & `d3d11.cachedDynamicResources = a`), `WineInfraPinner` (pins `wineserver` & background Wine services off Prime cores without touching game threads), and Android 12+ **ADPF (`PerformanceHintManager`)** hints for non-rooted devices.
- **RTX 2060 DLSS Spoof + Realistic Device VRAM/RAM Reporting:** Preserves Arxan-safe Vulkan DLSS unlocking (e.g., Red Dead Redemption 2) while reporting realistic unified Android RAM/VRAM cleanly across all devices under DXVK/vkd3d-proton.

---

## Device Compatibility (Adreno 8xx, 7xx, and Non-Elite Devices)

| Snapdragon SoC / GPU | Hexagon HTP | FSR 4.1 Full & Lite **(NPU Async)** | FSR 4.1 Full & Lite **(GPU)** | SGSR 2 & FSR 3.1 **(GPU)** | Root Anti-Throttling & GPU Boost |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **8 Elite Gen 5** (Adreno 840) | **v81** | **Works out of the box** (`V81` bundled) | **Yes** | **Yes** | **100% Supported** (Optional Root) |
| **8 Elite** (Adreno 830) | **v79** | **Works out of the box** (`V79` bundled, auto-compiles on-device) | **Yes** | **Yes** | **100% Supported** (Optional Root) |
| **8 Gen 3 / 8s Gen 4** (Adreno 750 / 825) | **v75** | **Falls back to GPU** *(needs `V75` QNN skel/stub)* | **Yes** (Turnip / newer stock driver) | **Yes** | **100% Supported** (Optional Root) |
| **8 Gen 2 / 8s Gen 3** (Adreno 740 / 735) | **v73** | **Falls back to GPU** *(needs `V73` QNN skel/stub)* | **Yes** (Turnip) | **Yes** | **100% Supported** (Optional Root) |
| **Adreno 730 / 6xx / Mali / Xclipse** | v69 / other | **Falls back to GPU** | Requires Vulkan DP4a + FP16 + INT8 | **Yes** | **CPU Thermal + Generic Devfreq** |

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

1. Download and install the latest APK from this repository's [**Releases**](https://github.com/michaelisomer-cyber/Winlator-NeuralScale/releases) section.
2. Launch Winlator and wait for the initial container/asset extraction to complete.
3. On the **Choose Your Performance Mode** popup, tap **Continue with Root (Recommended)** if your phone is rooted (automatically enables **Smart Balanced** Anti-Throttling & GPU Boost), or **Continue without Root** to run with standard Android permissions.
4. Open your Container or Shortcut settings → **NeuralScale Upscaler** to pick your mode and hook:
   - **DLSS + XeSS + FSR (RTX 2060 Spoof)** for DLSS games (e.g., Red Dead Redemption 2, Cyberpunk 2077).
   - **XeSS / FSR 2 / FSR 3 (No GPU Spoof)** for games that already expose FSR/XeSS natively.
5. Once in-game, swipe open the left Winlator sidebar to live-switch between **FSR 4.1.1 Full NPU**, **FSR 4.1.2 Lite NPU**, **FSR 3.1**, and **Snapdragon GSR 2**, adjust **RCAS sharpness**, toggle **Smart Balanced / Max Performance / Cool & Quiet / Bypass Charging**, and monitor live `GPU ms` / `NPU ms` in the HUD.

---

## Documentation & Engineering Guides
- [**`Winlator_NeuralScale_User_Report.pdf`**](docs/Winlator_NeuralScale_User_Report.pdf) — Plain-English, visually illustrated 8-page PDF report for everyday gamers (with charts, Root vs. No-Root comparison, safety promise, and 5-minute setup guide).
- [**`AI_AGENT_REPLICATION_GUIDE.md`**](AI_AGENT_REPLICATION_GUIDE.md) — Complete, mistake-proof replication guide for developers and AI agents (Full & Lite NPU, Adreno GMU GPU Demand Floor, Universal RAM-Only Anti-Throttling, and Master Pitfall Checklist).
- [`docs/FSR4_NPU_QUALCOMM_ONEPLUS_THERMAL_ANALYSIS.md`](docs/FSR4_NPU_QUALCOMM_ONEPLUS_THERMAL_ANALYSIS.md) — Full hardware telemetry deep dive across Snapdragon 8 Elite Gen 5 & OxygenOS.
- [`docs/OPTIMIZATION_SOLUTION_BLUEPRINT.md`](docs/OPTIMIZATION_SOLUTION_BLUEPRINT.md) — Multi-pillar engineering architecture & A/B validation protocol.
- [`docs/TINY_POLISH_HANDOFF.md`](docs/TINY_POLISH_HANDOFF.md) — Tightly scoped future polish notes.

---

## Upstream Winlator Ludashi & Credits

This project is forked from [StevenMXZ/Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi) (based on [Pipetto-crypto/winlator](https://github.com/Pipetto-crypto/winlator) and [brunodev85/winlator](https://github.com/brunodev85/winlator)).

### Upscaler & NPU Credits
- **AMD FidelityFX SDK (FSR 3.1 / FSR 4.1.1 Full / FSR 4.1.2 Lite):** [GPUOpen FidelityFX-SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK)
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
