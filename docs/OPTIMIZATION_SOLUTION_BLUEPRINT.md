# Engineering Solution Blueprint: Efficient Universal GPU Utilization & Low-Power FSR 4.1 Full NPU

> **Companion Report:** [`FSR4_NPU_QUALCOMM_ONEPLUS_THERMAL_ANALYSIS.md`](file:///c:/Users/omeru/OneDrive/Desktop/print/Winlator-Ludashi-5.0/docs/FSR4_NPU_QUALCOMM_ONEPLUS_THERMAL_ANALYSIS.md)  
> **Goals:**
> 1. Fix Qualcomm Adreno GMU DCVS "sleepy GPU" behavior (`629–682 MHz` @ `84%` busy) and OnePlus/OEM WALT sluggishness **for ALL games** (Native, FSR 3.1, Lite GPU, FSR 4.1 Full) — **without** dumb fixed-max overclocking or battery burn in menus.
> 2. Cut **~1.5–3.0 W** off **FSR 4.1 Full NPU Async** while keeping **47–52 FPS** (zero FPS loss!) by exploiting its **~16 ms parallel frame slack**, configuring `HMX_TIMEOUT_INTERVAL_US`, eliminating CPU worker spin/polling, and eventually matching NPU tensor resolution to output resolution.
> 3. Maintain **100% RAM-only, locked-bootloader-safe, zero-brick** guarantees across every Snapdragon Android phone (OnePlus, Samsung, Xiaomi, RedMagic, etc.).

---

## Architecture Overview: How All Four Pillars Fit Together

```mermaid
flowchart TD
    A["Pillar 1: Closed-Loop GPU Demand Floor\n(RootThermalBalancer.java)"] -->|"Wakes Adreno GMU DCVS cleanly\nwhen gpu_busy >= 78% & cool;\ndrops to 160MHz in menus/hot"| G["Adreno GPU\nExact Clock Needed\n(No Lazy 655MHz, No Dumb 1200MHz Lock)"]
    B["Pillar 2: WALT Responsiveness Assist\n(RootThermalBalancer.java)"] -->|"hispeed_load 90 -> 75\n(Smooths FEX/DXVK draw calls\nwithout raising max clocks)"| G
    C["Pillar 3: Async Low-Power HTP + HMX Timeout\n(fsr4_qnn.c / fsr4_qnn.h)"] -->|"POWER_SAVER + HMX=SVS + Bus=SVS\n+ rpcPoll=0 + HMX_TIMEOUT=250us\n+ Auto-Upshift if htp > 70% frame"| N["Hexagon HTP v81\nCruises at ~9-12ms inside 21ms Frame\n(~40-55% Lower NPU Power, 0 FPS Loss)"]
    D["Pillar 4: Zero-Spin / Zero-Poll NPU Worker\n(fsr411_full_gpu.c / fsr412_lite.c)"] -->|"Replaces 3ms sched_yield & 50us poll\nwith Timeline Sem / Adaptive Wait\n+ Perf-Core Pinning"| C
    E["Pillar 5 (Phase 2): Native 720p/900p HTP Graphs\n(fsr4_qnn.c / fsr411_full_gpu.c)"] -->|"Cuts LPDDR5X traffic 31-55%\n+ Enables Tier 1.1 direct_out (0 Blit)"| N
```

---

## Pillar 1: Closed-Loop GPU Demand Floor ("Anti-Laziness" GMU Assist)

### Problem Solved
On Snapdragon 8 Gen 3 / 8 Elite / 8 Elite Gen 5 (`dcvs_mode = 0x1`, `gmu_ab = 1`, `bus_split = 0`), Winlator's choppy FEX/Wine/DXVK submission tricks GMU DCVS into sitting at **`578–726 MHz`** even when `gpu_busy = 84%` and `gpu_temp = 52°C`.

### Why NOT Fixed `min_pwrlevel = 0` / `force_clk_on = 1`
Pinning `1200 MHz` or `force_no_nap = 1` burns 12–15 W in menus, ruins efficiency in light 2D/capped-FPS scenes, and triggers thermal throttling in seconds.

### Exact Closed-Loop Control Algorithm (`RootThermalBalancer.java`)

Every `750 ms` tick (already running in our persistent `su` loop), maintain a dynamic floor index `gpuFloorIdx` (starting at `gpuSteps.length - 1`, i.e., stock `160 MHz` / `min_pwrlevel = 17`):

1. **Sysfs Discovery & Allowlist (Universal Across Adreno Devices):**
   * Primary floor node: `/sys/class/kgsl/kgsl-3d0/min_clock_mhz` (verified writable on OnePlus 15, takes MHz integer e.g. `726`).
   * Secondary/paired node: `/sys/class/kgsl/kgsl-3d0/min_pwrlevel` (verified writable, `0 = max`, `num_pwrlevels - 1 = min`; note KGSL keeps `min_clock_mhz` and `min_pwrlevel` synchronized — write `min_clock_mhz` when present, else `min_pwrlevel`, else `devfreq/min_freq`).
   * Record original value at session start (`origGpuMinMhz` / `origGpuMinPwrlevel`) and **always restore on exit**.

2. **Mode-Aware Maximum Allowed Floor (Never Over-Drives Efficiency Modes):**
   * `Cool` preset: **Disabled** (keep stock `160 MHz` floor).
   * `Balanced` preset: Allow dynamic floor up to **~70% of GPU max** (on OnePlus 15: up to `826 MHz` — right in Adreno's sweet-spot efficiency knee!).
   * `Max` preset: Allow dynamic floor up to **~85–90% of GPU max** (on OnePlus 15: up to `1000–1050 MHz`), always clamped `<= currentGpuCapMhz - 1 step` so floor **never** fights the thermal ceiling!

3. **Step-Up Rule (Only When GMU Is Provably Lazy & Cool):**
   Require **2 consecutive ticks (1.5 s)** where ALL hold:
   * Active 3D rendering: `fps > 5.0` (and not locked at a display-refresh cap like `59.5–60.5` or `119.5–120.5` with low demand).
   * GPU genuinely busy: `gpuBusyPct >= 78` (in `Max`) or `>= 82` (in `Balanced`).
   * GMU is leaving clocks on the table: `gpuCurMhz < allowedFloorCapMhz` AND `gpuCurMhz < currentGpuCapMhz`.
   * Thermal headroom exists: `gpuTempC <= gpuTargetC - 4` AND `cpuTempC <= cpuTargetC - 3` AND `battTempC <= battTargetC - 1.5`.
   * **Action:** Jump floor first to `max(gpuCurMhz, nextStepAbove(gpuCurMhz))` (so it doesn't waste 8 ticks stepping through `160 → 191 → ... → 578 MHz` when GPU is already at `646 MHz`!), then step up by **+1 frequency step per 2 ticks** until `gpuBusyPct < 74%` or ceiling reached.

4. **Instant Release / Step-Down Rule (Zero Wasted Power in Menus or Heat):**
   * **Immediate full drop to stock (`160 MHz`)** if:
     * `gpuBusyPct < 55%` (menu, pause screen, loading screen, 2D scene), OR
     * `fps < 3.0` (game paused/loading), OR
     * `gpuTempC >= gpuTargetC - 1` or `cpuTempC >= cpuTargetC` (thermal guard takes strict priority!).
   * **Gentle step-down (-1 step)** if `gpuBusyPct < 68%` for 3 consecutive ticks (GPU has excess clock margin → save $V^2 f$ watts!).

5. **Telemetry Additions:**
   Log `flr=<MHz>` inside `gpu=...(cur=...,flr=...,cap=...,ext=...,busy=...)` in `root_thermal_session.log` so every A/B test clearly shows when the Demand Floor engaged and dropped back.

### Expected Impact
* **Native / Upscaler OFF / FSR 3.1 / Lite GPU:** Unlocks Adreno from lazy `629–682 MHz` up to **`826–1050 MHz`** during active 3D gameplay (+20–35% native FPS!), while instantly dropping to `160 MHz` in menus and gently backing off before thermal throttling.

---

## Pillar 2: WALT CPU Responsiveness Assist (Fixing OnePlus / OEM Unwhitelisted App Sluggishness)

### Problem Solved
On OnePlus OxygenOS (and similar OEMs like Xiaomi HyperOS / Vivo OriginOS), unwhitelisted apps like `com.winlator.cmod` get left with conservative CPU WALT settings (`policy0/walt/hispeed_load = 90`, `policy6/walt/hispeed_load = 90`, `hispeed_freq = 1.28 / 1.49 GHz`), causing choppy FEX/DXVK draw-call bursts that starve Adreno.

### Exact Implementation (`RootThermalBalancer.java`)
When `waltBoost` is enabled (already wired into `RootThermalSettings.kt` + `RootThermalBalancer.java`) and mode is `Balanced` or `Max`:
1. Probe & backup original values of:
   * `/sys/devices/system/cpu/cpufreq/policy0/walt/hispeed_load` (stock `90` → set **`75`**)
   * `/sys/devices/system/cpu/cpufreq/policy6/walt/hispeed_load` (stock `90` → set **`78`**)
   * `/sys/devices/system/cpu/cpufreq/policy0/walt/hispeed_freq` (stock `1286400` → set **`1900800`** in `Max`, **`1670400`** in `Balanced`)
2. **Do NOT force `boost = 1` or raise `scaling_min_freq`:** Lowering `hispeed_load` only makes WALT respond faster to real DXVK/FEX render-thread bursts — when the game is idle or in a menu, CPUs still drop all the way down to `787 / 883 MHz`.
3. **Auto-revert to stock `90`** whenever `cpuTempC >= cpuTargetC - 2` (so WALT never fights thermal control!) and always restore originals on session exit.

---

## Pillar 3: Async-Aware Low-Power Hexagon HTP + `HMX_TIMEOUT_INTERVAL_US` + Adaptive Voltage

### Problem Solved
In **FSR 4.1 Full NPU Async**, Hexagon finishes in **`4.3–4.5 ms`** inside a **`21–24 ms`** frame (**~16 ms of free unused slack**), yet `"balanced"` burns peak voltage (`HMX = TURBO`, `Bus/Core = NOM..TURBO`, `rpcPoll = 350 us`, no `HMX_TIMEOUT_INTERVAL_US`).

### Exact Code Changes (`fsr4_qnn.h`, `fsr4_qnn.c`, `fsr411_full_gpu.c`, `fsr412_lite.c`)

#### Step 3.1 — Add Missing `QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US` (`fsr4_qnn.h` & `fsr4_qnn.c`)
In `fsr4_qnn.h` (`L284-L288`), add the missing enum value `4`:
```c
QNN_HTP_POWER_OPT_DCVS_V3                 = 1,
QNN_HTP_POWER_OPT_RPC_CONTROL_LATENCY     = 2,
QNN_HTP_POWER_OPT_RPC_POLLING_TIME        = 3,
QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US = 4, // <-- WAS MISSING!
QNN_HTP_POWER_OPT_HMX_V2                  = 5,
```
In `apply_power_profile()` (`fsr4_qnn.c:467-505`), add `QnnHtpPerfInfrastructure_PowerConfig_t hmx_to`:
```c
memset(&hmx_to, 0, sizeof hmx_to);
hmx_to.option = QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US;
hmx_to.hmxTimeoutIntervalUsConfig = hmx_timeout_us; // e.g. 250 us in low/async, 1000 us in balanced/sync
```
Pass `{&dcvs, &lat, &poll, &hmx, &hmx_to, NULL}` with graceful fallback to `{&dcvs, &lat, &poll, &hmx, NULL}` if an older QNN driver rejects option `4`. This lets Qualcomm's HMX matrix engine **power-collapse 0.25 ms after each inference** instead of idling powered-on across frames.

#### Step 3.2 — Add Runtime Profile Switching (`wl_fsr4_qnn_set_power_mode()`) + `"async_eco"` Profile
Currently `apply_power_profile()` is only called once at `rt_acquire_locked()`! Adding a lightweight `wl_fsr4_qnn_set_power_mode(const char *mode)` lets us dynamically match Hexagon's voltage to **Sync vs. Async AND live frame time**:

| Profile | When Used | `powerMode` | `sleepLat` | `rpcPoll` | `Core/Bus` (`min→tgt→max`) | `HMX` (`min→tgt`) | `hmxTimeout` | Est. `htp` (Full) |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **`"async_eco"`** (NEW) | Async default (`fps < 55`, plenty of slack) | `POWER_SAVER` | `500 µs` | **`0 µs`** | `SVS2 → SVS → NOM` | `LOW_SVS → SVS` (`CLK_PERF_LOW`) | **`250 µs`** | ~8–11 ms (0 FPS loss!) |
| **`"async_mid"`** (NEW) | Async auto-upshift if `htp_ms > 0.65 × frame_ms` | `POWER_SAVER` | `200 µs` | **`0 µs`** | `SVS2 → NOM → NOM` | `LOW_SVS → NOM` (`CLK_PERF_LOW`) | **`500 µs`** | ~6–7 ms |
| **`"balanced"`** | Sync default (or 60+ FPS Async) | `PERF` | `100 µs` | `150 µs`* | `SVS2 → NOM → TURBO` | `LOW_SVS → NOM/TUR` | **`1000 µs`** | ~4.2–4.8 ms |

*\*Even in `"balanced"` (Sync), reducing `rpcPoll` from `350 µs → 150 µs` and adding `HMX_TIMEOUT = 1000 µs` cuts idle FastRPC/HMX drain with negligible latency impact.*

#### Step 3.3 — Closed-Loop Adaptive HTP Gear Shifting (Zero Manual Tuning!)
Inside `f411_npu_exec_worker` (`fsr411_full_gpu.c`), track an EMA of `frame_ms` (time between consecutive NPU dispatches) and `htp_ms`:
* **In Async mode:** Start at `"async_eco"`.
  * If `htp_ms > 0.68 × frame_ms` for 10 consecutive frames (e.g., user hits 60–90 FPS where `frame_ms = 11–16 ms` and `async_eco` gets too close to stalling): automatically upshift `"async_eco" → "async_mid" → "balanced"`.
  * If `htp_ms < 0.42 × frame_ms` for 60 consecutive frames (~1.5 s): step back down to `"async_eco"`.
* **In Sync mode:** Use `"balanced"` (or user-selected power mode) since every ms of `htp` stalls the GPU directly.
* **Idle / Menu Drop-Off:** If no frame arrives for `> 500 ms` (pause menu / loading screen), temporarily vote `QNN_HTP_VCORNER_DISABLE` on Bus/Core/HMX so Hexagon + DDR bus fully sleep, and restore on the very next frame!

### Expected Impact
* **~1.0–2.0 W saved** in FSR 4.1 Full Async with **0 FPS loss** (still 47–52 FPS!) + slower thermal buildup (keeping CPU/GPU well below 95–98°C for much longer!).

---

## Pillar 4: Zero-Spin / Zero-Poll NPU Worker & Core Pinning

### Problem Solved
1. **Sync mode (`fsr411_full_gpu.c:517-537`, `fsr412_lite.c:513-536`):** Spins `sched_yield()` for up to **`3.0 ms/frame`** (~120 ms/sec of 100% CPU core burn at 40 FPS).
2. **Async mode (`fsr411_full_gpu.c:538-548`, `fsr412_lite.c:537-548`):** Calls `nanosleep(50 µs)` in a loop — up to **20,000 CPU wakeups/sec** preventing deep CPU C-states.
3. **Unpinned NPU worker thread:** Android's scheduler can migrate the worker onto a `4.6 GHz` Prime core (`policy6`) just to poll and invoke FastRPC!

### Exact Implementation (`fsr411_full_gpu.c` & `fsr412_lite.c`)

1. **Pin NPU Worker to Non-Prime Perf Cores (`sched_setaffinity`):**
   * At the top of `f411_npu_exec_worker()` / `l4_npu_exec_worker()`, pin the thread to CPUs `0..5` (Perf/Efficiency cluster, dynamically excluding the highest-`cpuinfo_max_freq` Prime cores) so NPU FastRPC/wait loops **never** wake a 4.6 GHz Prime core or contend with the game's main thread.
2. **Async Mode — Adaptive Backoff Wait (Instant Safe Win) or `VK_KHR_timeline_semaphore` (Optimal):**
   * **Immediate safe improvement (5 lines of C):** In Async mode, GPU prepass takes ~`1.5–2.5 ms` after submission and we have **`~16 ms`** of slack! Instead of waking every `50 µs` (40+ wakeups per frame):
     * Sleep `1000 µs` (1 ms) on the first check, then `250 µs` until `cur_seq >= seq` (drops CPU wakeups from **~20,000/sec → ~150/sec** — a **99% reduction in timer interrupts**, zero FPS loss in Async!).
   * **Ultimate zero-poll upgrade (Phase 1b):** When the Vulkan device supports `VK_KHR_timeline_semaphore` (all Adreno 7xx/8xx drivers do!), signal a timeline semaphore at the end of `pass-01` submission and call `vkWaitSemaphores()` in the worker thread — **kernel interrupt-driven wakeup, 0% CPU polling, sub-100 µs wake latency!**
3. **Sync Mode — Replace 3 ms `sched_yield()` Spin With Hybrid Sleep + Short Spin:**
   * Instead of spinning `sched_yield()` for `3000 µs`, measure the previous frame's actual GPU-prepass-ready delay `ema_pre_us`:
     * Sleep `(ema_pre_us * 0.7)` via `clock_nanosleep(CLOCK_MONOTONIC, ...)` (CPU sleeps cleanly!), then spin at most `200 µs` (or use `vkWaitSemaphores` if timeline semaphore is wired).
   * Cuts Sync CPU busy-spin by **>90%** (~0.5–1.0 W saved in Sync mode with zero added latency!).

---

## Pillar 5 (Phase 2): Resolution-Matched On-Device HTP Graphs (720p / 900p / 1080p)

### Problem Solved
Right now, even when the game outputs `1600×900` or `1280×720`, FSR 4.1 Full NPU runs **hardcoded `1920×1080` (`[1, 542, 962, 16]`)** tensors (`8.34 MB` in + `8.34 MB` out = `33.4 MB/frame` LPDDR5X traffic) and then blits `1920×1080 → ow×oh`.

### Exact Approach
Because `fsr4_qnn.c` already compiles `.wpack` graphs **on-device** via `libQnnHtpPrepare.so` and caches them to `v81/*.bin`:
1. Support **3 discrete output buckets** selected automatically from the game's output resolution `(ow, oh)`:
   * **720p bucket (`ow <= 1280 && oh <= 720`):** Tensor `[1, 362, 642, 16]` = **`3.72 MB`** in/out (**−55% LPDDR5X bandwidth, −55% NPU MACs, −55% GPU pre/post pixels!**)
   * **900p bucket (`ow <= 1600 && oh <= 900`):** Tensor `[1, 452, 802, 16]` = **`5.80 MB`** in/out (**−31% LPDDR5X bandwidth, −31% NPU MACs, −31% GPU pre/post pixels!**)
   * **1080p bucket (`> 900p`):** Existing `[1, 542, 962, 16]` = **`8.34 MB`** in/out.
2. Cache each bucket separately (`v81/fsr411_full_720p_cache.bin`, `v81/fsr411_full_900p_cache.bin`, `v81/fsr411_full_1080p_cache.bin`) — one-time ~1–2 s compile per bucket!
3. Matching internal `F411_UW`/`F411_UH` to `1280×720` or `1600×900` also enables **Tier 1.1 `direct_out`** (pass-27 writes directly into the game's output image — **eliminating `vkCmdBlitImage` completely!**).

### Expected Impact
* At `1600×900`: **−31% DRAM traffic + −31% `gpuUp` + −31% `htp` + 0 blit** → **~0.8–1.2 W saved AND +3–5 FPS!**
* At `1280×720`: **−55% DRAM traffic + −55% `gpuUp` + −55% `htp` + 0 blit** → **~1.5–2.0 W saved AND +6–10 FPS!**

---

## Recommended Phased Implementation & Validation Plan

### Phase 1 (Highest ROI, Fastest to Ship & Test — ~2–3 hours)
1. **In `RootThermalBalancer.java`:**
   * Implement **Pillar 1** (Closed-Loop GPU Demand Floor on `min_clock_mhz` / `min_pwrlevel` with `flr=` logging and instant menu/thermal drop-back).
   * Implement **Pillar 2** (WALT `hispeed_load` responsiveness assist with full exit restore).
2. **In `fsr4_qnn.h` / `fsr4_qnn.c`:**
   * Implement **Pillar 3** (`QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US`, `"async_eco"` / `"async_mid"` profiles, `wl_fsr4_qnn_set_power_mode()`, adaptive Async gear shifting, and idle vote drop).
3. **In `fsr411_full_gpu.c` / `fsr412_lite.c`:**
   * Implement **Pillar 4** (non-Prime Perf-core worker pinning + Async 1 ms/250 µs adaptive wait + Sync hybrid sleep-then-short-spin).

### Phase 2 (After Phase 1 Telemetry Confirms Savings)
4. **Resolution-Matched HTP Graphs (`720p` / `900p` / `1080p`)** in `fsr4_qnn.c` + `fsr411_full_gpu.c`.
5. **Optional `VK_KHR_timeline_semaphore`** replacement for `npu_retire_buf` / `ev_e1` polling.

---

## Clean A/B Benchmarking Protocol (How We Prove Every Watt & FPS)

Run a single repeatable 3-minute test scene on the OnePlus 15 (same camera angle / benchmark loop, bypass charging ON, starting cool at ~35°C, 45 seconds per segment):

| Segment | Mode | What We Measure & Verify |
| :--- | :--- | :--- |
| **1. Native OFF (Before vs. After Pillar 1+2)** | `Upscaler=Off`, `RootThermal=Max` | Verify GPU wakes cleanly from `655 MHz → 826–1000 MHz` (`flr=` active), Native FPS jumps from `~40 → ~48–55 FPS`, and `flr` drops instantly to `160 MHz` when opening the game menu! |
| **2. FSR 4.1 Full Async (Before vs. After Pillar 3+4)** | `FSR4.1-Full-NPU Async`, `RootThermal=Max` | Verify `htp` relaxes from `4.3 ms → ~8–11 ms` under `"async_eco"`, **FPS stays 47–52 FPS (0 FPS loss!)**, total board power drops from **`~13.8–15.0 W → ~11.0–12.5 W`**, and CPU/GPU stay cooler longer! |
| **3. Lite GPU vs. Lite NPU (Sanity Check)** | `FSR4.1-Lite-GPU` vs `FSR4.1-Lite-NPU Async` | Confirm Lite GPU + Pillar 1 Demand Floor beats Lite NPU on **both** FPS/W and thermals. |
| **4. Thermal Endurance (5 min Sustained)** | `FSR4.1-Full-NPU Async`, `Balanced` vs `Max` | Verify zero hard thermal drops, smooth FPS floor, and lower steady-state wattage. |

### Expected Before vs. After Summary (OnePlus 15, `1600×900` Output)

| Scenario | Before (Run 3 Measured) | After Phase 1 (Projected) | After Phase 1 + 2 (Projected) |
| :--- | :--- | :--- | :--- |
| **Native OFF (Gameplay)** | `39.8 FPS` @ `8.1 W` (`655 MHz` lazy GPU) | **`~48–54 FPS`** @ `~10.5–11.5 W` (`826–1000 MHz` active, `160 MHz` in menus) | Same |
| **FSR 4.1 Full NPU Async** | `47.1 FPS` cold / `40.8` hot @ **`13.8–15.0 W`** | **`~47–52 FPS`** @ **`~11.5–12.5 W`** (−1.5 to −2.5 W, cooler sustained FPS!) | **`~50–55 FPS`** @ **`~10.5–11.5 W`** (native 900p graph, 0 blit!) |
| **FSR 4.1 Full NPU Sync** | `35.6 FPS` @ `12.1 W` | `~36–38 FPS` @ `~10.8–11.2 W` (CPU spin & HMX timeout fixed) | `~40–43 FPS` @ `~9.8–10.5 W` |
