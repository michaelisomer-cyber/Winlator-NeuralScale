package com.winlator.cmod.core;

import android.util.Log;

import com.winlator.cmod.xenvironment.ImageFs;

import java.io.File;

/**
 * Applies lightweight, lossless runtime defaults on container/game launch:
 *  1. Cleans up any legacy staged UMA Vulkan layer files from older builds.
 *  2. Installs safe FEX per-app AppConfig overrides for crash-prone Windows launchers
 *     (never overwriting user-customized configs).
 *  3. Enables DXVK zero-copy dynamic buffers on unified memory (d3d11.cachedDynamicResources = a)
 *     unless the user already specified a custom value.
 */
public final class SafeRuntimeTuning {
    private static final String TAG = "SafeRuntimeTuning";

    private static final String LEGACY_UMA_LAYER_NAME = "VK_LAYER_WINLATOR_uma_perf";
    private static final String LEGACY_UMA_LAYER_SO   = "libVkLayer_winlator_uma_perf.so";
    private static final String LEGACY_UMA_LAYER_JSON = "VK_LAYER_WINLATOR_uma_perf.json";

    private static final String[] SAFE_FEX_LAUNCHER_EXES = {
            "steam.exe",
            "steamservice.exe",
            "steamwebhelper.exe",
            "RockstarService.exe",
            "RockstarSteamHelper.exe",
            "SocialClubHelper.exe",
            "UplayWebCore.exe",
    };

    private SafeRuntimeTuning() {}

    public static void applyLaunchDefaults(ImageFs imageFs, EnvVars envVars) {
        if (imageFs == null || envVars == null) return;

        // 1. Clean up any legacy Performance Mode Vulkan layer artifacts left on disk
        cleanupLegacyUmaLayer(imageFs, envVars);

        // 2. Write safe FEX AppConfig defaults for known crash-prone Windows launchers
        installSafeFexLauncherConfigs(imageFs);

        // 3. Zero-copy D3D11 dynamic resources on UMA (safe when not user-overridden)
        String curDxvk = envVars.get("DXVK_CONFIG");
        if (curDxvk == null || !curDxvk.contains("d3d11.cachedDynamicResources")) {
            appendDxvkConfig(envVars, "d3d11.cachedDynamicResources = a");
        }
    }

    private static void cleanupLegacyUmaLayer(ImageFs imageFs, EnvVars envVars) {
        try {
            new File(imageFs.getShareDir(), "vulkan/implicit_layer.d/" + LEGACY_UMA_LAYER_JSON).delete();
            new File(imageFs.getShareDir(), "vulkan/explicit_layer.d/" + LEGACY_UMA_LAYER_JSON).delete();
            new File(imageFs.getLibDir(), LEGACY_UMA_LAYER_SO).delete();
            new File(imageFs.getTmpDir(), "winlator_uma_perf_ctrl").delete();
            new File(imageFs.getTmpDir(), "winlator_uma_perf_status").delete();
            new File(imageFs.getTmpDir(), "winlator_uma_perf_debug.log").delete();
        } catch (Throwable ignored) {}
        removeLayerFromEnv(envVars, LEGACY_UMA_LAYER_NAME);
    }

    private static void installSafeFexLauncherConfigs(ImageFs imageFs) {
        try {
            File appCfgDir = new File(imageFs.home_path, ".fex-emu/AppConfig");
            if (!appCfgDir.isDirectory()) appCfgDir.mkdirs();
            String safeJson = "{\n"
                    + "  \"Config\": {\n"
                    + "    \"Multiblock\": \"0\",\n"
                    + "    \"X87ReducedPrecision\": \"0\",\n"
                    + "    \"TSOEnabled\": \"1\",\n"
                    + "    \"VectorTSOEnabled\": \"1\",\n"
                    + "    \"MemcpySetTSOEnabled\": \"1\",\n"
                    + "    \"HalfBarrierTSOEnabled\": \"1\",\n"
                    + "    \"MonoHacks\": \"0\"\n"
                    + "  }\n"
                    + "}\n";
            for (String exe : SAFE_FEX_LAUNCHER_EXES) {
                File f = new File(appCfgDir, exe + ".json");
                if (!f.isFile()) {
                    FileUtils.writeString(f, safeJson);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed writing FEX safe launcher AppConfigs: " + t.getMessage());
        }
    }

    private static void removeLayerFromEnv(EnvVars envVars, String layerName) {
        String cur = envVars.get("VK_INSTANCE_LAYERS");
        if (cur == null || cur.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (String p : cur.split(":")) {
            if (p.isEmpty() || p.equals(layerName)) continue;
            if (sb.length() > 0) sb.append(':');
            sb.append(p);
        }
        if (sb.length() > 0) envVars.put("VK_INSTANCE_LAYERS", sb.toString());
        else envVars.remove("VK_INSTANCE_LAYERS");
    }

    private static void appendDxvkConfig(EnvVars envVars, String extra) {
        String cur = envVars.get("DXVK_CONFIG");
        if (cur == null || cur.isEmpty()) envVars.put("DXVK_CONFIG", extra);
        else envVars.put("DXVK_CONFIG", cur + "; " + extra);
    }
}
