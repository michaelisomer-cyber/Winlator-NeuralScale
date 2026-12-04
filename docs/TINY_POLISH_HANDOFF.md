# Tiny Remaining Polish Handoff (DO NOT OVER-ENGINEER!)

> **CRITICAL WARNING TO THE NEXT AGENT / DEVELOPER:**  
> This codebase has been battle-tested across **5 full hardware telemetry runs** on a locked-bootloader OnePlus 15 (Snapdragon 8 Elite Gen 5 / Adreno 840 / Hexagon HTP v81).  
> The heavy lifting is **DONE and WORKING** (Native OFF jumped `40 → 52.4 FPS @ 8.7 W`, FSR 4.1 Full Async dropped `−1.6 to −2.4 W` while raising sustained hot FPS `40.8 → 42.1–50.0 FPS`, GPU cap sawtooth is gone, and `cool[c=0, g=0]` stayed zero across the entire 5.6-minute test).
>
> **ONLY ONE TINY (1-line) OPTIONAL TWEAK REMAINS.** *(Micro-Fix #1 — the shared `g_rt` `last_exec_ms` idle-stomp guard — has ALREADY been applied in `fsr4_qnn.c`!)* Do **NOT** rewrite `RootThermalBalancer`, `fsr4_qnn.c`, or `fsr411_full_gpu.c`, and do **NOT** touch any working thresholds beyond what is explicitly listed below.

---

## Micro-Fix #1 (DONE ✅): Shared `g_rt` Idle-Vote Stomp Guard (`fsr4_qnn.c`)

* **Already implemented in `fsr4_qnn.c`:** `g_rt.last_exec_ms` is updated on every QNN `graphExecute`, and `wl_fsr4_qnn_set_power_mode("idle")` is ignored if any graph ran within the last `450 ms`. Switching live between Full NPU ↔ Lite NPU will no longer let the dormant worker disable Hexagon voltage corners (`10.7 ms` stomp fixed!).

---

## Micro-Fix #2 (1 line — Optional Very Small Tuning): Slightly Less Conservative Late-Session GPU Recovery

### What Was Observed in Run 5 (`t = 318–339s`)
* Equilibrium damping (`15 s` bounce-dwell + `gpuTargetC - 4` + `6` calm ticks + `slope <= 0.05`) completely eliminated Run 4's 24× GPU cap ping-pong.
* The only tiny side effect: after GPU stepped down to `726 MHz` at `t=308s`, when GPU later cooled to `85–88°C` (`target = 92°C`), it stayed safely parked at `726 MHz` (`35–38 FPS`) instead of stepping back up one notch to `826 MHz` (`40–42 FPS`).

### Exact 1-Line Optional Tweak (`RootThermalBalancer.java`)
* Keep the **15-second bounce-dwell (`lastGpuTrimMs`) untouched** (this is what kills the sawtooth!).
* Optionally relax ONLY the margin slightly from `gpuTargetC - 4` → **`gpuTargetC - 3`** (with `gpuCooldownTicks >= 5` and `gpuSlopeCPerSec <= 0.10f`).
* **DO NOT** lower the dwell below 12–15 s or re-introduce the `|| gpuSlope <= -0.25f` shortcut — that will bring back the 24× oscillation!

---

## One Future Hardware Test (No Code Changes Needed)

* **15–25 Minute Unplugged / No-Cooler Battery-Heat Endurance Test:** All 5 runs so far had bypass charging ON (battery stayed `27–32.6°C`), so only the CPU/GPU silicon limit (`98°C` / `93°C`) was reached. The battery/skin thermal layer (`battTargetC`, `BALANCING (CPU↔GPU)`, battery cliff learning) is already fully implemented in `RootThermalBalancer.java` — just verify it once on a 20-minute no-cooler session when battery hits `41–44°C`.

---

## DO NOT TOUCH List (Already Verified Across 5 Hardware Runs)
* Do **NOT** alter the RAM-only sysfs allowlist or touch `/system`, `/vendor`, `/boot`, `/persist`, or hardware thermal trips (locked-bootloader zero-brick guarantee).
* Do **NOT** revert `QNN_HTP_POWER_OPT_HMX_TIMEOUT_INTERVAL_US = 4`, `"async_eco"` (`POWER_SAVER`, `HMX=SVS`, `rpcPoll=0`), or non-Prime worker pinning.
* Do **NOT** remove `oemDynamicCpuScaling` quirk detection (`t=1.6s`), `extGpuClamp` (`gpuReadMaxHz < ourCapHz * 0.92`), or the `min_clock_mhz` OEM-reset re-assert (`gpuFloorDriftTicks`).
* Do **NOT** enable `rcas_enabled != 0` in `fsr412_lite.c` (breaks Mu-Law de-log → grey filter!).
* Do **NOT** revert `L4_MIN_RENDER_W = 426u, L4_MIN_RENDER_H = 240u` in `fsr412_lite.c` (needed for Ultra Performance `533×300 → 1600×900`).
