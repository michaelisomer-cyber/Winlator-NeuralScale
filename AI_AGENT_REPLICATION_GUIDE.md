# Complete Developer & AI Replication Guide: FSR 4.1 Full/Lite NPU, Qualcomm GMU GPU Unlock, & Universal RAM-Only Anti-Throttling

> **Purpose:** This document is a complete, mistake-proof engineering specification for any developer or AI assistant porting or replicating everything built and hardware-validated in `Winlator-Ludashi-5.0` across 5 instrumented Snapdragon 8 Elite Gen 5 (Adreno 840 / Hexagon HTP v81) test sessions.  
> Every architecture choice, sysfs path, QNN struct option, and **pitfall to avoid** is documented directly from live code and real hardware telemetry.

---

## Table of Contents

1. [System Map & Source Files](#1-system-map--source-files)
2. [AMD FSR 4.1 Full & Lite on Qualcomm Hexagon HTP NPU](#2-amd-fsr-41-full--lite-on-qualcomm-hexagon-htp-npu)
3. [Fixing Qualcomm Adreno GMU DCVS "Lazy GPU" (`655 → 1050 MHz`)](#3-fixing-qualcomm-adreno-gmu-dcvs-lazy-gpu-655--1050-mhz)
4. [Universal RAM-Only Root Thermal & Power Balancer (Zero Brick Risk)](#4-universal-ram-only-root-thermal--power-balancer-zero-brick-risk)
5. [Zero-Root Runtime Helpers & Realistic VRAM/RAM Reporting](#5-zero-root-runtime-helpers--realistic-vramram-reporting)
6. [End-User First-Launch Root Onboarding & Default Behavior](#6-end-user-first-launch-root-onboarding--default-behavior)
7. [Master Pitfall Checklist (Every Bug We Hit So You Don't)](#7-master-pitfall-checklist-every-bug-we-hit-so-you-dont)
8. [Validated Hardware Results Summary (OnePlus 15, Snapdragon 8 Elite Gen 5)](#8-validated-hardware-results-summary-oneplus-15-snapdragon-8-elite-gen-5)

---

## 1. System Map & Source Files

| Subsystem | Key Files | Root Needed? |
| :--- | :--- | :---: |
| **QNN Hexagon HTP Runtime & Power Profiles** | `app/src/main/cpp/fsr4npu/fsr4_qnn.h`<br>`app/src/main/cpp/fsr4npu/fsr4_qnn.c` | **No** |
| **FSR 4.1.1 Full Pipeline (GPU + NPU Sync/Async)** | `app/src/main/cpp/fsr4npu/fsr411_full_gpu.h`<br>`app/src/main/cpp/fsr4npu/fsr411_full_gpu.c` | **No** |
| **FSR 4.1.2 Lite Pipeline (GPU + NPU Sync/Async)** | `app/src/main/cpp/fsr4npu/fsr412_lite.h`<br>`app/src/main/cpp/fsr4npu/fsr412_lite.c` | **No** |
| **Upscaler Router & Auto-Fallback** | `app/src/main/cpp/fsr4npu/fsr4_pipeline.c`<br>`app/src/main/cpp/fsr4npu/fsr4_layer.c` | **No** |
| **VRAM/RAM Spoofing & Upscaler Config** | `app/src/main/java/com/winlator/cmod/core/Fsr4NpuManager.java` | **No** |
| **Safe Under-the-Hood Runtime Helpers** | `app/src/main/java/com/winlator/cmod/core/SafeRuntimeTuning.java`<br>`app/src/main/java/com/winlator/cmod/core/WineInfraPinner.java` | **No** |
| **Non-Root Android ADPF Game Hints** | `app/src/main/java/com/winlator/cmod/core/AdpfGameHintManager.java` | **No** |
| **Root Thermal Config, Onboarding & Cliff Storage** | `app/src/main/java/com/winlator/cmod/core/RootThermalManager.java` | **Yes** (graceful OFF without root) |
| **Closed-Loop Thermal + GPU Demand Floor + WALT Engine** | `app/src/main/java/com/winlator/cmod/core/RootThermalBalancer.java` | **Yes** (RAM-only `/sys` & `/proc`) |
| **User Settings & First-Launch Root Onboarding UI** | `app/src/main/java/com/winlator/cmod/ui/settings/RootThermalSettings.kt`<br>`app/src/main/java/com/winlator/cmod/MainActivity.java` | Both |

---

## 2. AMD FSR 4.1 Full & Lite on Qualcomm Hexagon HTP NPU

### 2.1 Zero-Copy GPU ↔ AHB ↔ Hexagon HTP Memory Architecture
To avoid 16.7 MB CPU `memcpy()` + `dc civac` cache flushes every frame, both Full and Lite share a single `AHardwareBuffer` (`AHARDWAREBUFFER_FORMAT_BLOB`) imported simultaneously into:
1. **Vulkan (`VK_ANDROID_external_memory_android_hardware_buffer`):** Adreno prepass writes INT8 input directly into `AHB + in_off`; Adreno postpass reads INT8 output directly from `AHB + out_off`.
2. **Qualcomm QNN (`QNN_TENSORMEMTYPE_MEMHANDLE` + `QNN_HTP_MEM_SHARED_BUFFER`):** Registered via extracted `dmabuf_fd` and **4096-byte page-aligned offsets**:
   * **FSR 4.1.1 Full (`fsr4_qnn.h:43-47`):** `in = 8,342,464 B`, `out = 8,342,464 B`, `out_off = 8,343,552`, `slot_stride = 16,687,104`, 2 slots = `33,374,208 B`.
   * **FSR 4.1.2 Lite (`fsr4_qnn.h:34-38`):** `in = 8,342,464 B`, `out = 8,342,464 B`, `out_off = 16,687,104`, `slot_stride = 25,030,656`, 2 slots = `50,061,312 B`.
3. **Skip `dc civac` in true zero-copy mode (`wl_fsr4_qnn_exec_offsets_zc(..., zero_copy = 1)`):** When the CPU never reads/writes the AHB buffer after init, skipping `civac_range()` over 16.7 MB saves ~0.3–0.6 ms/frame and CPU power.
4. **4-Tier Allocation Fallback (`qnn_ahb_alloc`):** AHB with GPU flag `(1ULL<<24)` → plain AHB → FastRPC `rpcmem_alloc(25, 1)` → plain heap (`QNN_TENSORMEMTYPE_RAW`).
5. **On-Device Graph Compilation (`compile_wpack_to_cache_locked`):** Preloads `libQnnHtpPrepare.so`, builds the graph from `.wpack` binary, finalizes with `QNN_HTP_GRAPH_CONFIG_OPTION_OPTIMIZATION = 3.0f` and `QNN_HTP_GRAPH_CONFIG_OPTION_VTCM_SIZE = 8u` (8 MB on-chip VTCM so intermediate U-Net activations never spill to DRAM!), falls back to default config if custom fails, and caches the compiled context binary to `v81/*.bin` on disk.

### 2.2 Sync vs. Async Execution (Why Async Is the Only User-Facing Mode!)
* **Sync mode (`ev_e1` / `ev_e2` — Hidden Debug Fallback Only):** Prepass signals `vkCmdSetEvent(ev_e1)` → GPU immediately stalls in `vkCmdWaitEvents(ev_e2)` → CPU worker runs QNN HTP (`~3.2–3.8 ms`) → CPU calls `vkSetEvent(ev_e2)` → GPU resumes postpass.
  * **Real penalty:** Measured **~6.8 ms dead GPU bubble per frame** (`4.1 ms` HTP + `~2.7 ms` pipeline drain/refill + RPC latency). Drops FPS by **−25% to −40%** (`45–52 → 32–36 FPS`) and hurts FPS/W on BOTH Full and Lite.
  * **Product decision:** Removed the Sync/Async toggle from all end-user UI (`Fsr4NpuSettings.kt`, `ModernSidebarHost.kt`, `Fsr4NpuManager.resolveNpuSync()`) so non-technical users can never accidentally tank their FPS. The C Sync path remains silently available only via `WINLATOR_FSR4_NPU_SYNC=1` for edge-case debugging.
* **Async mode (ALWAYS DEFAULT):** Double-buffered slots `cur` and `prev = cur ^ 1`:
  1. Run postpass (`pass-27` / `K1+K2`) on `prev` slot's already-finished HTP output + saved `npu_color_copy[prev]`.
  2. Run prepass (`pass-01` / `0000.spv`) for Frame `N` directly into `AHB[cur]+in_off`, write monotonic sequence `seq` into `npu_retire_buf[cur]` via `vkCmdFillBuffer`, copy native color to `npu_color_copy[cur]`, and wake worker thread.
  3. GPU immediately starts Frame `N+1` while Hexagon executes Frame `N` **in parallel** (`~4.9–5.0 ms` inside a `16.6–24 ms` frame = **0 ms GPU stall up to 120+ FPS!**).
  4. On warmup frame 0 (`!prev_ready`), finish Frame 0 on GPU into a separate `scratch` buffer so Frame 0 is never black and never races HTP.

### 2.3 Low-Power QNN Hexagon HTP Configuration (Saves ~1.6–2.4 W With 0 FPS Loss!)
**CRITICAL LESSON:** Default `"balanced"` (`PERF`, `HMX=TURBO`, `Bus=NOM..TURBO`, `rpcPoll=350 us`, no HMX timeout) wastes ~1.6–2.4 W in Async mode because Async has ~16 ms of parallel headroom!

Configure `QnnHtpPerfInfrastructure_PowerConfig_t` in `apply_power_profile()` (`fsr4_qnn.c`) with **ALL 5 options** (including option `4`!):
```c
QNN_HTP_POWER_OPT_DCVS_V3                 = 1,
QNN_HTP_POWER_OPT_RPC_CONTROL_LATENCY     = 2,
QNN_HTP_POWER_OPT_RPC_POLLING_TIME        = 3,
QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US = 4, // CRITICAL: lets HMX rail collapse after inference!
QNN_HTP_POWER_OPT_HMX_V2                  = 5,
```

| Profile | `powerMode` | `sleepLat` | `rpcPoll` | `Core/Bus` (`min→tgt→max`) | `HMX` (`min→tgt→max`, `perf`) | `hmxTimeout` | Use Case |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| **`async_eco`** | `POWER_SAVER` | `500 µs` | `0 µs` | `SVS2 → SVS → NOM` | `LOW_SVS → SVS → SVS` (`LOW`) | **`250 µs`** | Default Async (`~5.0 ms` on HTP v81!) |
| **`async_mid`** | `POWER_SAVER` | `200 µs` | `0 µs` | `SVS2 → NOM → NOM` | `LOW_SVS → NOM → NOM` (`LOW`) | `500 µs` | Auto-upshift when `htp > 0.68 × frame_ms` |
| **`balanced`** | `PERF` | `100 µs` | `150 µs` | `SVS2 → NOM → TURBO` | `LOW_SVS → NOM → TUR` (`HIGH`) | `1000 µs` | Sync mode (or 60+ FPS Async) |
| **`idle`** | `POWER_SAVER` | `500 µs` | `0 µs` | `DISABLE` | `DISABLE` | `250 µs` | >500 ms idle pause/menu (guard with `last_exec_ns`!) |

* **Graceful fallback:** Pass `{&dcvs, &lat, &poll, &hmx, &hmx_to, NULL}` first; if an older QNN driver rejects option `4`, fall back to `{&dcvs, &lat, &poll, &hmx, NULL}`, then `{&dcvs, &lat, &poll, NULL}`.
* **Adaptive Async Gear Shifting:** Measure EMA of `frame_ms` and `htp_ms`. Upshift `async_eco → async_mid → balanced` only if `htp_ms > 0.68 × frame_ms` for 10 consecutive frames; downshift if `htp_ms < 0.42 × frame_ms` for 60 frames.

### 2.4 Zero-Spin / Zero-Poll NPU Worker & Core Pinning
Never spin `sched_yield()` for 3 ms in Sync or poll `nanosleep(50 µs)` (20,000 wakeups/sec!) in Async:
1. **Pin Worker Off Prime Cores (`wl_fsr4_pin_worker_non_prime`):** Inspect `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq`, exclude the highest-frequency Prime CPUs, and call `sched_setaffinity()` so FastRPC never wakes a 4.6 GHz Prime core.
2. **Async Wait:** On the first check sleep **`1000 µs`** (GPU prepass takes ~1.5–2.5 ms anyway), then sleep **`250 µs`** until `npu_retire_buf[slot] >= seq` (cuts CPU wakeups by ~99% with zero FPS loss).
3. **Sync Wait:** Track EMA of GPU prepass arrival `ema_pre_us`; sleep `0.70 × ema_pre_us` via `clock_nanosleep(CLOCK_MONOTONIC)`, then short-spin `sched_yield()` for at most `200 µs`, then `100 µs` sleep fallback.

### 2.5 Full vs. Lite Specifics (And Why Both Share the Same Optimal `~5 ms` Curve!)
* **FSR 4.1.1 Full (`fsr411_full_gpu.c`):**
  * Must bind descriptor index `11u` (prepass/U-Net scratch) alongside `62u` (postpass) to prevent zero-input temporal ghosting.
  * Supports Ultra Performance (`533×300 → 1600×900`) natively.
  * On Snapdragon 8 Elite / Gen 5 (Hexagon HTP v79/v81, 8 MB VTCM), runs in **`~4.9–5.2 ms` (`async_eco`)** with `gpuUp = 3.8–4.8 ms`, hitting **`45–52 FPS` warm / `42–50 FPS` hot sustained** at `10.9–13.2 W` (`3.40–4.02 FPS/W`).
* **FSR 4.1.2 Lite (`fsr412_lite.c`):**
  * **CRITICAL:** Always keep `k.rcas_enabled = 0u` (`0013.spv` skips inverse Mu-Law de-log when `rcas_enabled != 0`, causing a grey/washed-out image!).
  * **Ultra Performance Support:** Lower `L4_MIN_RENDER_W = 426u, L4_MIN_RENDER_H = 240u` (was `645×360`, which rejected `533×300 → 1600×900` and forced fallback to FSR 3.1!). All Lite shaders compute `k.scale = L4_OUT / rw` dynamically.
  * **Real Hardware Verdict — Lite NPU Async CRUSHES Lite GPU:** On Adreno 840 at 1080p internal res, Lite GPU's 11 sequential DP4a compute passes cost ~6–8 ms extra GPU time (`29.7–34.9 FPS`, `3.18 FPS/W`). Offloading Lite to Hexagon in Async (`Lite NPU Async`) jumps to **`43.7 FPS` (`47.5` peak)** at **`3.44 FPS/W`** (`gpuUp = 3.97–4.12 ms`, `htp = 4.97 ms`) — **+25% faster AND better FPS/W than Lite GPU!**
  * **Why `5.0 ms @ async_eco` Beats `2.5 ms @ TURBO` on Lite (and Full!):** At 60 FPS (`16.6 ms`/frame) or even 120 FPS (`8.3 ms`/frame), `5.0 ms` in parallel Async finishes early with **zero FPS loss and zero extra latency** while cutting `1.5–2.4 W` (`P ∝ V²f`). If a game ever exceeds ~135+ FPS (`htp_ms > 0.68 × frame_ms`), adaptive gear-shifting automatically upshifts to `async_mid`/`balanced` (`~2.5–3.2 ms`).
  * **Why Full NPU Async Runs Just as Fast as Lite NPU Async on HTP v81:** Both transfer the exact same hardcoded `16.7 MB` (1080p) padded INT8 tensors across LPDDR5X (`33.4 MB/frame` total) and both run 1080p GPU pre/post passes. Because HMX inside 8 MB VTCM is memory-bandwidth-bound on both models, **Full NPU Async gives dramatically higher FSR 4.1 image quality at virtually identical FPS and FPS/W as Lite NPU Async**!
  * **CRITICAL Shared-Runtime Fix (`fsr4_qnn.c`, ALREADY APPLIED):** Full NPU (`f411_npu_exec_worker`) and Lite NPU (`l4_npu_exec_worker`) share one global `g_rt` QNN power handle. Update `g_rt.last_exec_ms = mono_ms()` around every `graphExecute` and ignore `"idle"` (`QNN_HTP_VCORNER_DISABLE`) requests in `wl_fsr4_qnn_set_power_mode()` whenever `(mono_ms() - g_rt.last_exec_ms) < 450.0`. Without this guard, switching live from Full NPU → Lite NPU lets the dormant Full worker's 500 ms timer wipe Hexagon's voltage votes, slowing Lite NPU from `4.97 ms → 10.7 ms`!

---

## 3. Fixing Qualcomm Adreno GMU DCVS "Lazy GPU" (`655 → 1050 MHz`)

### 3.1 Root Cause (Why Modern Snapdragons Leave 45% of GPU Idle in Emulators)
On Snapdragon 8 Gen 3 / 8 Elite / 8 Elite Gen 5:
* GPU scaling runs on the hardware **GMU microcontroller** (`/sys/class/kgsl/kgsl-3d0/dcvs_mode = 0x1`, `gmu_ab = 1`, `bus_split = 0` — there is NO Linux `devfreq/governor` file!).
* `gpu_busy_percentage = 84%` means *"active 84% of the time at the CURRENT clock (e.g. 655 MHz)"* — NOT 84% of 1200 MHz!
* Winlator's FEX + Wine + DXVK emits choppy batches of small draw calls with ~16% scattered 1–2 ms CPU gaps. Those micro-gaps reset GMU's busy streak (`dcvs_tuning_numbusy`), causing GMU to park Adreno at **`578–726 MHz`** even at `52°C`, while OEM GameOpt daemons (`vendor.oplus.hardware.gameopt-service`) withhold Game Mode hints from unwhitelisted emulators.

### 3.2 Closed-Loop GPU Demand Floor (`RootThermalBalancer.java`)
**DO NOT** lock `min_pwrlevel = 0` or `force_clk_on = 1` (wastes 12–15 W in menus and causes instant overheating). Instead, implement a **closed-loop dynamic floor** inside the 750 ms thermal loop:
1. **Sysfs discovery (universal Adreno):** Prefer `/sys/class/kgsl/kgsl-3d0/min_clock_mhz` → fallback `min_pwrlevel` → fallback `devfreq/min_freq`. Save original value (`origGpuFloorIdx`) and restore on exit.
2. **Mode ceilings:** `Cool = OFF`, `Balanced = max 70% of GPU max` (~826 MHz), `Max = max 88% of GPU max` (~1050 MHz). **Always clamp `floor <= gpuCapIdx - 1`** so the floor NEVER fights the thermal ceiling.
3. **Step-up trigger (2 consecutive ticks):** Active 3D (`fps > 5` and not at a 60/120 refresh cap with `< 88%` busy), `gpuBusyPct >= 78%` (`Max`) / `82%` (`Balanced`), `gpuCurHz < allowedFloorCapHz`, AND thermal headroom (`gpuTemp <= gpuTarget - 4`, `cpuTemp <= cpuTarget - 3`, `battTemp <= battTarget - 1.5`). On first step-up from stock `160 MHz`, jump directly to `nextGpuStepAboveHz(gpuCurHz)` so it wakes up immediately!
4. **Instant release to stock `160 MHz`:** Immediately whenever `gpuBusyPct < 55%` (menu/loading), `fps < 3`, `hardDanger`, `gpuTemp >= gpuTarget - 1`, `cpuTemp >= cpuTarget`, or `battTemp >= battTarget`. Gentle `-1 step` when `gpuBusyPct < 68%` for 3 ticks.
5. **CRITICAL OEM Reset Re-Assertion:** Daemons like OxygenOS `gameopt-service` silently wipe `min_clock_mhz` back to `160` after ~15 seconds! If `gpuFloorIdx > origGpuFloorIdx` while cool & actively busy and `gpuCurHz < gpuFreqsHz[gpuFloorIdx] - 20 MHz` for 2 ticks, **force-rewrite `min_clock_mhz`!**

### 3.3 WALT CPU Responsiveness Assist (With Wide Hysteresis)
On Qualcomm WALT kernels, unwhitelisted apps get `policy*/walt/hispeed_load = 90` and low `hispeed_freq` (`1.28 / 1.49 GHz`).
* Lower `policy0/walt/hispeed_load` to `75` and `policy6/walt/hispeed_load` to `78`, and raise `policy0/walt/hispeed_freq` moderately (`~52%` of max in `Max`, `~46%` in `Balanced`). Do **NOT** force `boost = 1` or raise `scaling_min_freq`.
* **Wide hysteresis (prevents chatter):** Revert to original values at `cpuTemp >= cpuTarget - 2°C`; only re-enable at **`cpuTemp <= cpuTarget - 6°C` AND `>= 15 seconds` elapsed**. Restore originals on exit.

### 3.4 Non-Root Companion (`AdpfGameHintManager.java`)
For non-rooted users, wire Android 12+ `PerformanceHintManager.createHintSession()` (ADPF) reporting actual frame duration vs. target duration so Android's PowerHAL / OEM GameOpt recognizes the app as a real 3D workload.

---

## 4. Universal RAM-Only Root Thermal & Power Balancer (Zero Brick Risk)

### 4.1 Locked-Bootloader Zero-Brick Safety Contract
* **Hardcoded write allowlist (`isAllowedWritePath`):** ONLY ever permit writes to volatile kernel RAM nodes under:
  * `/sys/devices/system/cpu/cpufreq/policy*/scaling_max_freq`
  * `/sys/devices/system/cpu/cpufreq/policy*/walt/hispeed_load`, `hispeed_freq`
  * `/sys/class/kgsl/kgsl-3d0/max_gpuclk`, `max_clock_mhz`, `max_pwrlevel`, `min_clock_mhz`, `min_pwrlevel`, `thermal_pwrlevel`
  * `/sys/class/devfreq/*/max_freq`, `min_freq`
  * `/proc/sys/walt/sched_upmigrate`, `sched_downmigrate`
  * Known OEM RAM-only bypass charging nodes (e.g., `/sys/class/oplus_chg/battery/mmi_charging_enable`, `input_suspend`, `charging_enabled`).
* **FORBIDDEN:** Never touch `/system`, `/vendor`, `/odm`, `/boot`, `/dtbo`, `/dev/block`, `/persist`, `setprop persist.*`, or `thermal_zone*/trip_point_*`.
* **Restore Guarantee:** Capture every node's original value into `originalSysfs` before first write; restore all values in `stop()` AND a JVM `Runtime.getRuntime().addShutdownHook()`.
* **Single Persistent `su` Shell:** Open ONE persistent root shell (`su`) with unique `echo ___WL_DONE_<seq>___` sentinel framing and batched reads per 750 ms tick. Spawning a new `su -c` process every tick burns CPU and kills FPS.

### 4.2 Control Loop Design (`RootThermalBalancer.java`)
1. **Dynamic Discovery (Zero Device Hardcoding):** Scan `/sys/devices/system/cpu/cpufreq/policy*` (sort by max freq → Prime vs Perf clusters), `/sys/class/kgsl/kgsl-3d0/` (or generic `devfreq`), `/sys/class/thermal/thermal_zone*` (classify Prime/Perf/GPU/NPU zones by type string), `/sys/class/thermal/cooling_device*`, and `/sys/class/power_supply/battery/`.
2. **PD Predictive Control ($T + dT/dt$):** Compute temperature slope (`°C/s`) every tick. Trim `-1 step` early if `temp >= target - 2 && slope >= +0.55°C/s` (`PREEMPT`), trim `-1` if `temp >= target && (slope > +0.05 || temp >= target + 2)` (`GUARD`), **HOLD** if at target with flat/falling slope (`HOLD EQUILIBRIUM`), and step `-2` at hard limits (`98°C` CPU / `94°C` GPU / `45.5°C` Batt).
3. **Decoupled Recovery + Equilibrium Damping (CRITICAL!):**
   * Recover CPU and GPU on **independent** counters so a warm CPU never holds a cool GPU down.
   * **Prevent GPU sawtoothing:** Record `lastGpuTrimMs` on every GPU thermal trim. Do **NOT** step GPU `cap` back up until **15 seconds** have passed since `lastGpuTrimMs`, **`gpuTemp <= gpuTarget - 4°C`**, **`gpuSlope <= 0.05°C/s`**, AND **6 consecutive calm ticks (~4.5 s)**! Without this dwell, GPU cap ping-pongs 24× per 90 seconds (`35 ↔ 45 FPS` waves).
4. **Auto-Quirk Detection (OxygenOS / HyperOS / OneUI Safe):**
   * If `scaling_max_freq < hwMax` while CPU is cold (`< 65°C`), set `oemDynamicCpuScaling = true` → suppresses false CPU cliff detection and false `UNSTUCK_CPU` spam!
   * On Adreno KGSL, writing `max_gpuclk`/`max_clock_mhz` mirrors into `thermal_pwrlevel`. Check external GPU clamp via `gpuReadMaxHz < ourCapHz * 0.92` (NEVER `tpwr > 0` alone — that causes a self-feedback GPU throttle spiral!).
5. **Self-Calibrating Live Cliff Learning & Cooler Detection:**
   * Require **2 consecutive confirmed ticks** of an external OEM clamp while hot before recording a learned cliff (`cliff - 3°C` becomes the auto target, persisted in `v2` calibration prefs).
   * If board power `> 8 W` while battery temp stays flat/falling (`< 36°C`), flag `coolerDetected = true` and relax thermal targets automatically.

---

## 5. Zero-Root Runtime Helpers & Realistic VRAM/RAM Reporting

1. **`SafeRuntimeTuning.java`:** Silently cleans legacy `VK_LAYER_WINLATOR_uma_perf` files, writes safe FEX launcher `AppConfig/*.json`, and appends `d3d11.cachedDynamicResources = a` if unset.
2. **`WineInfraPinner.java`:** Silently pins `wineserver` to Perf cores and background Wine services (`services.exe`, `winedevice.exe`, `plugplay.exe`, `rpcss.exe`) off Prime cores via `sched_setaffinity`, leaving game threads untouched and restoring on exit.
3. **Realistic Device RAM/VRAM Reporting (`Fsr4NpuManager.java`):** When spoofing NVIDIA RTX 2060 / DLSS / RDNA4, ignore stale WineD3D `videoMemorySize` when active DX wrapper is DXVK, and compute `queryDeviceAutoVramMb()` (~75% of real unified RAM, scaling cleanly down to `>= 1024 MB` devices) so games never misdetect VRAM.

---

## 6. End-User First-Launch Root Onboarding & Default Behavior

* **End-User Storage Hygiene:** Disk session telemetry logging (`root_thermal_session.log`) MUST be **OFF by default** (opt-in diagnostic toggle only; stale log deleted when disabled) so end users never accumulate debug files.
* **First-Install Root Onboarding:** On first launch, present a clear, non-technical choice:
  * **Continue With Root (Recommended if rooted):** Verifies `uid=0` via `su` (compatible with Magisk, KernelSU, APatch, and temp-root without gating on `File.exists()` because KSU/SUSFS can hide `/system/bin/su` from `stat()`). If granted, enables **Smart Balanced** Anti-Throttling & GPU Boost by default across containers. If denied/not detected, clearly instructs the user to open their root manager app (Magisk / KernelSU / APatch) and grant Superuser permission to Winlator, with a Retry button or option to continue without root.
  * **Continue Without Root:** Keeps root thermal control cleanly OFF (zero `su` calls), while explaining the major benefits of root (higher sustained FPS by waking Adreno GPU clocks, smoother anti-throttling, and bypass charging) and letting them enable it later in Settings at any time.

---

## 7. Master Pitfall Checklist (Every Bug We Hit So You Don't)

| # | Pitfall | Symptom | Exact Fix |
| :-: | :--- | :--- | :--- |
| 1 | Checking `thermal_pwrlevel > 0` as external OEM GPU clamp | GPU self-feedback spiral down to `20 FPS` | Only treat as external clamp when `gpuReadMaxHz < ourCapHz * 0.92` |
| 2 | Treating cold `scaling_max_freq < hwMax` as thermal throttling | False `82°C` CPU cliff + `578× UNSTUCK_CPU` on OnePlus | Detect `oemDynamicCpuScaling` when cold (`< 65°C`) and suppress false CPU cliff/unstick |
| 3 | Coupled CPU/GPU recovery | Warm CPU traps cool GPU at `646–726 MHz` | Independent `cpuCooldownTicks` and `gpuCooldownTicks` |
| 4 | Fast GPU step-up recovery (`2 ticks @ tgt-2°C`) | 24× GPU cap ping-pong in 92 s (`35 ↔ 45 FPS` sawtooth) | `15 s` bounce-dwell (`lastGpuTrimMs`) + `tgt-4°C` + `6` calm ticks |
| 5 | Caching `min_clock_mhz` without checking live `gpuCurHz` | OxygenOS `gameopt-service` resets `min_clock_mhz` after 15 s (`52.5 → 40 FPS`) | Re-assert `min_clock_mhz` if `gpuCurHz < floor - 20 MHz` for 2 ticks while cool & busy |
| 6 | Omitting `QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US = 4` & using `HMX TURBO` in Async | +1.6–2.4 W wasted NPU/bus heat for 0 extra FPS | Use `"async_eco"` (`POWER_SAVER`, `HMX=SVS`, `rpcPoll=0`, `hmxTimeout=250 us`) |
| 7 | Two NPU workers (Full & Lite) sharing one `g_rt` `"idle"` timeout | Switching Full → Lite drops Lite `htp` from `4.97 → 10.7 ms` | Guard `"idle"` in `fsr4_qnn.c` with `(mono_ms() - g_rt.last_exec_ms) < 450.0` (protects both Full ↔ Lite directions!) |
| 8 | 3 ms `sched_yield()` Sync spin & `50 µs` Async `nanosleep` | 0.5–1.2 W CPU waste / 20,000 wakeups/sec | Non-Prime core pinning + `1000/250 µs` Async wait + EMA hybrid Sync sleep |
| 9 | `L4_MIN_RENDER_W = 645, H = 360` on FSR 4.1.2 Lite | Ultra Performance (`533×300 → 1600×900`) falls back to FSR 3.1 | Lower to `426×240` (`k.scale` is already dynamic) |
| 10 | `k.rcas_enabled != 0` in `fsr412_lite.c` | Grey/washed-out image (skips Mu-Law inverse de-log) | Always keep `k.rcas_enabled = 0u` |
| 11 | `File.exists("/system/bin/su")` check before `exec` | Fails on KernelSU / APatch / SUSFS hidden `su` | Always probe by executing candidate `su` binaries (`su -c id`) and checking `uid=0` |

---

## 8. Validated Hardware Results Summary (OnePlus 15, Snapdragon 8 Elite Gen 5)

| Mode (Gameplay, `1600×900` Output) | Before (Run 3 Baseline) | After Full Stack (Run 4 & Run 5) | Key Gain |
| :--- | :---: | :---: | :--- |
| **Native (Upscaler OFF)** | `40.4 FPS` @ `8.1–9.2 W` (`655 MHz` lazy GPU, `4.39 FPS/W`) | **`51.3–52.4 FPS` @ `8.7–8.8 W`** (`1000 MHz` Demand Floor, **`~6.0 FPS/W`**, `59°C`) | **+12 FPS (+30%), +37% FPS/W** |
| **FSR 4.1 Full NPU Async** (`533×300→900p`) | `47.4` cool / `40.8` hot @ **`13.3–13.9 W`** (`2.93–3.56 FPS/W`, `99°C`/`95°C`) | **`45.1–52.1`** cool / **`42.1–50.0`** hot @ **`10.9–12.3 W`** (**`3.42–4.02 FPS/W`**, `98°C`/`93°C`, `0` OEM trips) | **−1.6 to −2.4 W, +13–17% FPS/W, flat plateaus** |
| **FSR 4.1 Lite NPU Async** (`533×300→900p`) | Rejected (`lite_res_unsupported` → FSR 3.1 fallback) | **`43.7 FPS` (`47.5` peak)** @ **`11.9–12.7 W`** (`3.44 FPS/W`, `4.97 ms` HTP) | **+10–13 FPS faster & better FPS/W than Lite GPU (`29.7–34.9 FPS`)** |
| **FSR 4.1 Full NPU Sync** (`533×300→900p`) | `35.6 FPS` @ `12.12 W` (`htp=4.18 ms`) | `32.8–35.9 FPS` @ **`11.06 W`** (`htp=3.71 ms`) | **−1.06 W saved** (Async still strictly superior by +30–40% FPS) |
