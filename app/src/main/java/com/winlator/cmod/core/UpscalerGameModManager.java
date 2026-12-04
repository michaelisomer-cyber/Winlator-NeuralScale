package com.winlator.cmod.core;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Environment;
import android.util.Log;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.xenvironment.ImageFs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Complete OptiScaler Compatibility List game-mode & 3rd-party upscaler mod manager.
 *
 * Loads all 720+ profiles from assets/upscaler_compat_catalog.json:
 *  - "standard" (Recommended): automatic native DLSS / XeSS / FSR 2 / FSR 3 / FSR 4 hooking.
 *  - Upscaler Mods Support (21 games): Luma Framework, REFramework + PDPerfPlugin, ERSS-FG,
 *    P3R Enhanced, SekiroTSR, Warhammer3DLSS, and ReShade DLSS mods.
 *  - REFramework DRM-Bypass (4 Capcom titles): Monster Hunter Wilds, Onimusha, PRAGMATA, RE9.
 *  - Luma Unreal Engine (Generic + 25 DX11 UE4/UE5 games): Luma UE + auto -dx11 + Engine.ini TAA.
 *  - Native Games with Workarounds (370+ games) & Verified Native Games (295+ games):
 *    auto-applies launch args (-dx12, -force-d3d12, -dx11), Non-Linear Color Space (sRGB / PQ),
 *    Auto-Exposure SPD override, Display-Res MV anti-shimmer disable, No-Spoof (Dxgi=false) vs
 *    NVIDIA RTX spoof, nvngx_dlss.dll game-folder staging, FSR2/FSR3 crash-guard disable,
 *    and UE Engine.ini patches (including read-only enforcement).
 */
public final class UpscalerGameModManager {
    private static final String TAG = "UpscalerGameModManager";
    private static final String CATALOG_ASSET = "upscaler_compat_catalog.json";
    private static final String STAGED_MANIFEST_NAME = ".wl_upscaler_mod_manifest";

    public static final String PROFILE_STANDARD = "standard";
    public static final String EXTRA_KEY_GAME_PROFILE = "fsr4GameProfile";

    public static final String CAT_STANDARD        = "Standard";
    public static final String CAT_UPSCALER_MODS   = "Upscaler Mods Support";
    public static final String CAT_REFRAMEWORK     = "REFramework (DRM / Hook)";
    public static final String CAT_LUMA_UE         = "Luma Unreal Engine (DX11)";
    public static final String CAT_NATIVE_QUIRKS   = "Native Games (Workarounds)";
    public static final String CAT_NATIVE_VERIFIED = "Native Games (Verified)";

    public static final String COMPAT_WORKING     = "working";
    public static final String COMPAT_SINGLE_OS   = "single_os";
    public static final String COMPAT_NOT_WORKING = "not_working";

    public static final class GameModProfile {
        public final String id;
        public final String displayName;
        public final String category;
        public final String compatibility;
        public final String modBadge;
        public final String upscalerInputs;
        public final boolean optiPatcher;
        public final String modDownloadUrl;
        public final String fallbackDownloadUrl;
        public final String modInfoUrl;
        public final String cacheArchiveName;
        public final String bundledAsset;
        public final String bundledBaseAsset;
        public final String dllOverrides;
        public final String launchArgs;
        public final boolean requiresNvidiaSpoof;
        public final boolean preferNoSpoof;
        public final boolean stageNgxBridgeInGameDir;
        public final boolean stageXessBridgeInGameDir;
        public final boolean avoidFsr4Backend;
        public final String nonLinearColorSpace; // "", "srgb", "pq"
        public final boolean forceAutoExposure;
        public final boolean disableDisplayResMv;
        public final boolean disableFsr2Inputs;
        public final boolean disableFsr3Inputs;
        public final String engineIniRelPath;
        public final String engineIniPatch;
        public final boolean engineIniReadOnly;
        public final String instructions;
        public final String secondaryModNote;

        public GameModProfile(
                String id,
                String displayName,
                String category,
                String compatibility,
                String modBadge,
                String upscalerInputs,
                boolean optiPatcher,
                String modDownloadUrl,
                String fallbackDownloadUrl,
                String modInfoUrl,
                String cacheArchiveName,
                String bundledAsset,
                String bundledBaseAsset,
                String dllOverrides,
                String launchArgs,
                boolean requiresNvidiaSpoof,
                boolean preferNoSpoof,
                boolean stageNgxBridgeInGameDir,
                boolean stageXessBridgeInGameDir,
                boolean avoidFsr4Backend,
                String nonLinearColorSpace,
                boolean forceAutoExposure,
                boolean disableDisplayResMv,
                boolean disableFsr2Inputs,
                boolean disableFsr3Inputs,
                String engineIniRelPath,
                String engineIniPatch,
                boolean engineIniReadOnly,
                String instructions,
                String secondaryModNote
        ) {
            this.id = id;
            this.displayName = displayName;
            this.category = category;
            this.compatibility = compatibility;
            this.modBadge = modBadge;
            this.upscalerInputs = upscalerInputs;
            this.optiPatcher = optiPatcher;
            this.modDownloadUrl = modDownloadUrl;
            this.fallbackDownloadUrl = fallbackDownloadUrl;
            this.modInfoUrl = modInfoUrl;
            this.cacheArchiveName = cacheArchiveName;
            this.bundledAsset = bundledAsset;
            this.bundledBaseAsset = bundledBaseAsset;
            this.dllOverrides = dllOverrides;
            this.launchArgs = launchArgs;
            this.requiresNvidiaSpoof = requiresNvidiaSpoof;
            this.preferNoSpoof = preferNoSpoof;
            this.stageNgxBridgeInGameDir = stageNgxBridgeInGameDir;
            this.stageXessBridgeInGameDir = stageXessBridgeInGameDir;
            this.avoidFsr4Backend = avoidFsr4Backend;
            this.nonLinearColorSpace = nonLinearColorSpace;
            this.forceAutoExposure = forceAutoExposure;
            this.disableDisplayResMv = disableDisplayResMv;
            this.disableFsr2Inputs = disableFsr2Inputs;
            this.disableFsr3Inputs = disableFsr3Inputs;
            this.engineIniRelPath = engineIniRelPath;
            this.engineIniPatch = engineIniPatch;
            this.engineIniReadOnly = engineIniReadOnly;
            this.instructions = instructions;
            this.secondaryModNote = secondaryModNote;
        }

        public boolean isStandard() {
            return PROFILE_STANDARD.equals(id);
        }

        public boolean hasDirectDownload() {
            return modDownloadUrl != null && !modDownloadUrl.isEmpty();
        }

        public boolean hasBundledAsset() {
            return bundledAsset != null && !bundledAsset.isEmpty();
        }

        public boolean requiresExternalMod() {
            return CAT_UPSCALER_MODS.equals(category)
                    || CAT_REFRAMEWORK.equals(category)
                    || CAT_LUMA_UE.equals(category);
        }

        public boolean needsGameDirStaging() {
            return requiresExternalMod() || stageNgxBridgeInGameDir || stageXessBridgeInGameDir;
        }

        public boolean isNotWorking() {
            return COMPAT_NOT_WORKING.equals(compatibility);
        }

        public boolean isSingleOs() {
            return COMPAT_SINGLE_OS.equals(compatibility);
        }
    }

    private static final GameModProfile FALLBACK_STANDARD = new GameModProfile(
            PROFILE_STANDARD,
            "Standard (Recommended)",
            CAT_STANDARD,
            COMPAT_WORKING,
            "Auto-Hook",
            "DLSS / XeSS / FSR 2 / FSR 3 / FSR 4",
            false,
            "", "", "https://github.com/optiscaler/OptiScaler/wiki/Compatibility-List",
            "", "", "", "", "",
            false, false, false, false, false,
            "", false, false, false, false,
            "", "", false,
            "Automatically hooks native DLSS, XeSS, FSR 2, FSR 3, and FSR 4 upscalers without game-specific mods or overrides.",
            ""
    );

    private static final Object CATALOG_LOCK = new Object();
    private static volatile boolean catalogLoaded = false;
    private static volatile Map<String, GameModProfile> profilesMap = createFallbackMap();
    private static volatile List<GameModProfile> profilesList = Collections.singletonList(FALLBACK_STANDARD);

    private static Map<String, GameModProfile> createFallbackMap() {
        Map<String, GameModProfile> map = new LinkedHashMap<>();
        map.put(PROFILE_STANDARD, FALLBACK_STANDARD);
        return Collections.unmodifiableMap(map);
    }

    private UpscalerGameModManager() {}

    /**
     * Lazily loads the complete 720+ game OptiScaler Compatibility List from APK assets.
     * Safe to call repeatedly from any thread.
     */
    public static void ensureInitialized(Context context) {
        if (catalogLoaded || context == null) return;
        synchronized (CATALOG_LOCK) {
            if (catalogLoaded) return;
            try (InputStream in = context.getAssets().open(CATALOG_ASSET)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                String json = bos.toString(StandardCharsets.UTF_8.name());
                JSONArray arr = new JSONArray(json);
                Map<String, GameModProfile> map = new LinkedHashMap<>(arr.length() + 4);
                List<GameModProfile> list = new ArrayList<>(arr.length() + 4);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String id = o.optString("id", "").trim().toLowerCase(Locale.ENGLISH);
                    if (id.isEmpty()) continue;
                    GameModProfile p = new GameModProfile(
                            id,
                            o.optString("displayName", id),
                            o.optString("category", CAT_NATIVE_VERIFIED),
                            o.optString("compatibility", COMPAT_WORKING),
                            o.optString("modBadge", ""),
                            o.optString("upscalerInputs", ""),
                            o.optBoolean("optiPatcher", false),
                            o.optString("modDownloadUrl", ""),
                            o.optString("fallbackDownloadUrl", ""),
                            o.optString("modInfoUrl", ""),
                            o.optString("cacheArchiveName", ""),
                            o.optString("bundledAsset", ""),
                            o.optString("bundledBaseAsset", ""),
                            o.optString("dllOverrides", ""),
                            o.optString("launchArgs", ""),
                            o.optBoolean("requiresNvidiaSpoof", false),
                            o.optBoolean("preferNoSpoof", false),
                            o.optBoolean("stageNgxBridgeInGameDir", false),
                            o.optBoolean("stageXessBridgeInGameDir", false),
                            o.optBoolean("avoidFsr4Backend", false),
                            o.optString("nonLinearColorSpace", ""),
                            o.optBoolean("forceAutoExposure", false),
                            o.optBoolean("disableDisplayResMv", false),
                            o.optBoolean("disableFsr2Inputs", false),
                            o.optBoolean("disableFsr3Inputs", false),
                            o.optString("engineIniRelPath", ""),
                            o.optString("engineIniPatch", ""),
                            o.optBoolean("engineIniReadOnly", false),
                            o.optString("instructions", ""),
                            o.optString("secondaryModNote", "")
                    );
                    if (!map.containsKey(id)) {
                        map.put(id, p);
                        list.add(p);
                    }
                }
                if (!map.containsKey(PROFILE_STANDARD)) {
                    map.put(PROFILE_STANDARD, FALLBACK_STANDARD);
                    list.add(0, FALLBACK_STANDARD);
                }
                profilesMap = Collections.unmodifiableMap(map);
                profilesList = Collections.unmodifiableList(list);
                catalogLoaded = true;
                Log.i(TAG, "Loaded OptiScaler compatibility catalog: " + list.size() + " profiles");
            } catch (Exception e) {
                Log.e(TAG, "Failed to load " + CATALOG_ASSET + ": " + e.getMessage());
            }
        }
    }

    public static List<GameModProfile> getAllProfiles(Context context) {
        ensureInitialized(context);
        return profilesList;
    }

    public static List<GameModProfile> getAllProfiles() {
        return profilesList;
    }

    public static String normalizeProfileId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return PROFILE_STANDARD;
        String key = raw.trim().toLowerCase(Locale.ENGLISH);
        if (!catalogLoaded) return key;
        return profilesMap.containsKey(key) ? key : PROFILE_STANDARD;
    }

    public static GameModProfile getProfile(Context context, String id) {
        ensureInitialized(context);
        return getProfile(id);
    }

    public static GameModProfile getProfile(String id) {
        if (id == null || id.trim().isEmpty()) return FALLBACK_STANDARD;
        GameModProfile p = profilesMap.get(id.trim().toLowerCase(Locale.ENGLISH));
        return p != null ? p : FALLBACK_STANDARD;
    }

    public static String resolveGameProfileId(Shortcut shortcut) {
        if (shortcut == null) return PROFILE_STANDARD;
        return normalizeProfileId(shortcut.getExtra(EXTRA_KEY_GAME_PROFILE, PROFILE_STANDARD));
    }

    public static GameModProfile resolveGameProfile(Context context, Shortcut shortcut) {
        ensureInitialized(context);
        return getProfile(resolveGameProfileId(shortcut));
    }

    public static GameModProfile resolveGameProfile(Shortcut shortcut) {
        return getProfile(resolveGameProfileId(shortcut));
    }

    /** Returns extra launch arguments required by the selected per-game profile (e.g. "-dx12", "-force-d3d12", "-dx11"). */
    public static String resolveExtraLaunchArgs(Context context, Shortcut shortcut) {
        ensureInitialized(context);
        return resolveExtraLaunchArgs(shortcut);
    }

    public static String resolveExtraLaunchArgs(Shortcut shortcut) {
        GameModProfile profile = resolveGameProfile(shortcut);
        if (profile.isStandard() || profile.launchArgs == null || profile.launchArgs.trim().isEmpty()) {
            return "";
        }
        return profile.launchArgs.trim();
    }

    public static File getModCacheDir(Context context) {
        File dir = new File(context.getFilesDir(), "upscaler_mods");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getCachedArchive(Context context, GameModProfile profile) {
        if (context == null || profile == null || profile.cacheArchiveName == null || profile.cacheArchiveName.isEmpty()) {
            return null;
        }
        return new File(getModCacheDir(context), profile.cacheArchiveName);
    }

    public static File getUserDropDir(GameModProfile profile) {
        if (profile == null || profile.isStandard() || !profile.requiresExternalMod()) return null;
        File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return new File(dl, "winlator_mods/" + profile.id);
    }

    public static boolean isModCachedOrDropPresent(Context context, GameModProfile profile) {
        if (profile == null || profile.isStandard() || !profile.requiresExternalMod()) return true;
        if (profile.hasBundledAsset()) return true;
        File cached = getCachedArchive(context, profile);
        if (cached != null && cached.isFile() && cached.length() > 128) return true;
        File drop = getUserDropDir(profile);
        if (drop != null && drop.isDirectory()) {
            File[] kids = drop.listFiles();
            if (kids != null && kids.length > 0) return true;
        }
        return false;
    }

    /**
     * Resolves the host Android directory containing the shortcut's Windows executable.
     * Supports DOS paths (C:\..., D:\...), Unix paths, and container drive mappings.
     */
    public static File resolveShortcutExeDir(ImageFs imageFs, Container container, Shortcut shortcut) {
        if (shortcut == null || shortcut.path == null || shortcut.path.trim().isEmpty()) return null;
        String clean = shortcut.path.trim().replace("\"", "");
        int exeIdx = clean.toLowerCase(Locale.ENGLISH).indexOf(".exe");
        if (exeIdx > 0) {
            clean = clean.substring(0, exeIdx + 4);
        }

        if (clean.startsWith("/")) {
            File f = new File(clean);
            File parent = f.getParentFile();
            if (parent != null && parent.isDirectory()) return parent;
        }

        if (clean.length() >= 3 && clean.charAt(1) == ':') {
            char letter = Character.toUpperCase(clean.charAt(0));
            String rel = clean.substring(2).replace('\\', '/');
            while (rel.startsWith("/")) rel = rel.substring(1);
            int lastSlash = rel.lastIndexOf('/');
            String relDir = lastSlash >= 0 ? rel.substring(0, lastSlash) : "";

            File driveRoot = null;
            if (letter == 'C') {
                File prefix = resolveWinePrefixDir(imageFs, container);
                if (prefix != null) driveRoot = new File(prefix, "drive_c");
            } else if (letter == 'Z') {
                driveRoot = new File("/");
            } else if (container != null) {
                for (String[] drive : container.drivesIterator()) {
                    if (drive != null && drive.length >= 2 && drive[0] != null && !drive[0].isEmpty()
                            && Character.toUpperCase(drive[0].charAt(0)) == letter) {
                        driveRoot = new File(drive[1]);
                        break;
                    }
                }
            }
            if (driveRoot == null && imageFs != null) {
                File prefix = resolveWinePrefixDir(imageFs, container);
                if (prefix != null) {
                    File dosDev = new File(prefix, "dosdevices/" + Character.toLowerCase(letter) + ":");
                    if (dosDev.exists()) {
                        try { driveRoot = dosDev.getCanonicalFile(); } catch (IOException ignored) { driveRoot = dosDev; }
                    }
                }
            }
            if (driveRoot != null) {
                File resolved = relDir.isEmpty() ? driveRoot : new File(driveRoot, relDir);
                if (resolved.isDirectory()) return resolved;
            }
        }
        return null;
    }

    private static File resolveWinePrefixDir(ImageFs imageFs, Container container) {
        if (container != null && container.getRootDir() != null) {
            File containerWine = new File(container.getRootDir(), ".wine");
            if (containerWine.isDirectory()) return containerWine;
        }
        return imageFs != null ? new File(imageFs.getRootDir(), ImageFs.WINEPREFIX) : null;
    }

    public static boolean isModStagedInGameDir(ImageFs imageFs, Container container, Shortcut shortcut) {
        File exeDir = resolveShortcutExeDir(imageFs, container, shortcut);
        if (exeDir == null) return false;
        File manifest = new File(exeDir, STAGED_MANIFEST_NAME);
        return manifest.isFile();
    }

    public static String downloadModArchive(Context context, GameModProfile profile) {
        if (context == null || profile == null || !profile.hasDirectDownload()) {
            return "This mod must be downloaded manually from its mod page.";
        }
        File dst = getCachedArchive(context, profile);
        if (dst == null) return "Unable to resolve cache directory.";

        String err = downloadUrlToFile(profile.modDownloadUrl, dst);
        if (err != null && profile.fallbackDownloadUrl != null && !profile.fallbackDownloadUrl.isEmpty()) {
            err = downloadUrlToFile(profile.fallbackDownloadUrl, dst);
        }
        return err;
    }

    private static String downloadUrlToFile(String urlStr, File dst) {
        HttpURLConnection conn = null;
        File tmp = new File(dst.getParentFile(), dst.getName() + ".part");
        try {
            String currentUrl = urlStr;
            for (int redirects = 0; redirects < 6; redirects++) {
                URL url = new URL(currentUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "Winlator-NeuralScale/5.0");
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) return "Redirect with empty Location header.";
                    currentUrl = loc;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    return "HTTP " + code + " downloading " + urlStr;
                }
                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[32768];
                    int n;
                    long total = 0;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                    if (total < 128) {
                        tmp.delete();
                        return "Downloaded archive was empty.";
                    }
                }
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) {
                    tmp.delete();
                    return "Failed to save downloaded archive.";
                }
                Log.i(TAG, "Downloaded mod archive " + dst.getName() + " (" + dst.length() + " bytes)");
                return null;
            }
            return "Too many redirects.";
        } catch (Exception e) {
            if (tmp.exists()) tmp.delete();
            return e.getMessage() != null ? e.getMessage() : e.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Stages the selected game's mod files, Winlator bridge DLLs, Wine DLL overrides,
     * UE Engine.ini patches, and native Vulkan layer quirk overrides before Wine launches.
     */
    public static void applyForLaunch(Context context, ImageFs imageFs, Container container,
                                      Shortcut shortcut, EnvVars envVars) {
        ensureInitialized(context);
        envVars.remove("WINLATOR_FSR4_NONLINEAR_COLOR");
        envVars.remove("WINLATOR_FSR4_FORCE_AUTO_EXPOSURE");
        envVars.remove("WINLATOR_FSR4_DISABLE_DISPLAY_RES_MV");
        envVars.remove("WINLATOR_FSR4_AVOID_FSR4");
        envVars.remove("WINLATOR_UPSCALER_GAME_PROFILE");

        if (shortcut == null) return;
        GameModProfile profile = resolveGameProfile(context, shortcut);
        File exeDir = resolveShortcutExeDir(imageFs, container, shortcut);

        if (profile.isStandard()) {
            if (exeDir != null) restoreStagedModFiles(exeDir);
            return;
        }

        Log.i(TAG, "Applying upscaler game profile: " + profile.id + " (" + profile.displayName + ")");

        // 1. Profile-specific WINEDLLOVERRIDES (e.g. dinput8=n,b for REFramework, dxgi=n,b for Luma)
        if (profile.dllOverrides != null && !profile.dllOverrides.isEmpty()) {
            prependDllOverrides(envVars, profile.dllOverrides);
        }

        // 2. Stage mod files / bridge DLLs into game directory when needed, or restore if not needed
        if (exeDir != null && exeDir.isDirectory()) {
            if (profile.needsGameDirStaging()) {
                stageModIntoGameDir(context, profile, exeDir);
            } else {
                restoreStagedModFiles(exeDir);
            }
        } else if (profile.needsGameDirStaging()) {
            Log.w(TAG, "Could not resolve host exe dir for shortcut: " + shortcut.path);
        }

        // 3. Apply Unreal Engine Engine.ini commands (TAA / FSR3.1 crash fix / DLSSG), honoring Read-Only when needed
        if (profile.engineIniRelPath != null && !profile.engineIniRelPath.isEmpty()
                && profile.engineIniPatch != null && !profile.engineIniPatch.isEmpty()) {
            File prefix = resolveWinePrefixDir(imageFs, container);
            if (prefix != null) {
                patchUnrealEngineIni(prefix, profile.engineIniRelPath, profile.engineIniPatch, profile.engineIniReadOnly);
            }
        }

        // 4. Native Vulkan layer per-game compatibility quirk overrides
        if (profile.nonLinearColorSpace != null && !profile.nonLinearColorSpace.isEmpty()) {
            envVars.put("WINLATOR_FSR4_NONLINEAR_COLOR", profile.nonLinearColorSpace);
        }
        if (profile.forceAutoExposure) {
            envVars.put("WINLATOR_FSR4_FORCE_AUTO_EXPOSURE", "1");
        }
        if (profile.disableDisplayResMv) {
            envVars.put("WINLATOR_FSR4_DISABLE_DISPLAY_RES_MV", "1");
        }

        // 5. FSR 4 black-screen protection (e.g. RE8 Village per OptiScaler wiki)
        if (profile.avoidFsr4Backend) {
            envVars.put("WINLATOR_FSR4_AVOID_FSR4", "1");
            String curBackend = envVars.get("WINLATOR_FSR4_BACKEND");
            if (curBackend == null || Fsr4NpuManager.isFsr4Backend(curBackend) || Fsr4NpuManager.isAutoBackend(curBackend)) {
                envVars.put("WINLATOR_FSR4_BACKEND", Fsr4NpuManager.BACKEND_FSR3_GPU);
                envVars.put("WINLATOR_FSR4_ENGINE", Fsr4NpuManager.BACKEND_FSR3_GPU);
                Fsr4NpuManager.setLiveEngine(imageFs, Fsr4NpuManager.BACKEND_FSR3_GPU);
                Log.i(TAG, "Compatibility guard (" + profile.id + "): switching backend to FSR 3.1 GPU");
            }
        }

        envVars.put("WINLATOR_UPSCALER_GAME_PROFILE", profile.id);
    }

    public static boolean stageModIntoGameDir(Context context, GameModProfile profile, File exeDir) {
        if (context == null || profile == null || profile.isStandard() || exeDir == null || !exeDir.isDirectory()) {
            return false;
        }
        File manifestFile = new File(exeDir, STAGED_MANIFEST_NAME);
        String existingHeader = manifestFile.isFile() ? FileUtils.readString(manifestFile) : null;
        if (existingHeader != null && !existingHeader.startsWith("profile=" + profile.id + "\n")) {
            restoreStagedModFiles(exeDir);
        }

        List<String> stagedRelPaths = new ArrayList<>();
        if (manifestFile.isFile()) {
            String txt = FileUtils.readString(manifestFile);
            if (txt != null) {
                for (String line : txt.split("\n")) {
                    String s = line.trim();
                    if (!s.isEmpty() && !s.startsWith("profile=")) stagedRelPaths.add(s);
                }
            }
        }

        boolean anyStaged = false;
        AssetManager am = context.getAssets();

        // 1a. Extract shared base asset first if configured (e.g. Luma common shaders/ReShade or ReShade6 dxgi.dll)
        if (profile.bundledBaseAsset != null && !profile.bundledBaseAsset.isEmpty()) {
            anyStaged |= extractAssetZipWithBackup(am, profile.bundledBaseAsset, exeDir, stagedRelPaths);
        }

        // 1b. Extract user-updated cached archive if present, otherwise built-in APK bundled mod archive
        File cachedZip = getCachedArchive(context, profile);
        if (cachedZip != null && cachedZip.isFile() && cachedZip.length() > 128) {
            anyStaged |= extractZipWithBackup(cachedZip, exeDir, stagedRelPaths);
        } else if (profile.hasBundledAsset()) {
            anyStaged |= extractAssetZipWithBackup(am, profile.bundledAsset, exeDir, stagedRelPaths);
        }

        File userDrop = getUserDropDir(profile);
        if (userDrop != null && userDrop.isDirectory()) {
            File[] kids = userDrop.listFiles();
            if (kids != null) {
                for (File f : kids) {
                    if (f.isFile() && f.getName().toLowerCase(Locale.ENGLISH).endsWith(".zip")) {
                        anyStaged |= extractZipWithBackup(f, exeDir, stagedRelPaths);
                    } else if (f.isFile()) {
                        anyStaged |= copyFileWithBackup(f, exeDir, f.getName(), stagedRelPaths);
                    }
                }
            }
        }

        if (profile.stageNgxBridgeInGameDir) {
            anyStaged |= copyAssetWithBackup(am, "fsr4_bridge/nvngx_dlss.dll", exeDir, "nvngx_dlss.dll", stagedRelPaths);
        }
        if (profile.stageXessBridgeInGameDir) {
            anyStaged |= copyAssetWithBackup(am, "fsr4_bridge/libxess.dll", exeDir, "libxess.dll", stagedRelPaths);
        }

        if (!stagedRelPaths.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append("profile=").append(profile.id).append('\n');
            LinkedHashSet<String> unique = new LinkedHashSet<>(stagedRelPaths);
            for (String rel : unique) {
                sb.append(rel).append('\n');
            }
            FileUtils.writeString(manifestFile, sb.toString());
        }
        return anyStaged;
    }

    public static void restoreStagedModFiles(File exeDir) {
        if (exeDir == null || !exeDir.isDirectory()) return;
        File manifestFile = new File(exeDir, STAGED_MANIFEST_NAME);
        if (!manifestFile.isFile()) return;
        String txt = FileUtils.readString(manifestFile);
        if (txt != null) {
            for (String line : txt.split("\n")) {
                String rel = line.trim();
                if (rel.isEmpty() || rel.startsWith("profile=")) continue;
                File target = new File(exeDir, rel);
                File backup = new File(exeDir, rel + ".wl_mod_orig");
                if (backup.isFile()) {
                    if (target.exists()) target.delete();
                    backup.renameTo(target);
                } else if (target.isFile()) {
                    target.delete();
                }
            }
        }
        manifestFile.delete();
        Log.i(TAG, "Restored game directory after removing staged upscaler mod: " + exeDir.getAbsolutePath());
    }

    private static boolean extractAssetZipWithBackup(AssetManager am, String assetPath, File dstRoot,
                                                     List<String> stagedRelPaths) {
        boolean extractedAny = false;
        byte[] buf = new byte[32768];
        try (InputStream raw = am.open(assetPath);
             ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String rel = entry.getName().replace('\\', '/');
                while (rel.startsWith("/")) rel = rel.substring(1);
                if (rel.isEmpty() || rel.contains("..")) {
                    zis.closeEntry();
                    continue;
                }
                File dst = new File(dstRoot, rel);
                File parent = dst.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();

                backupIfFirstTime(dstRoot, rel, stagedRelPaths);
                try (FileOutputStream fos = new FileOutputStream(dst)) {
                    int n;
                    while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
                }
                stagedRelPaths.add(rel);
                extractedAny = true;
                zis.closeEntry();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to extract bundled mod asset " + assetPath + ": " + e.getMessage());
        }
        return extractedAny;
    }

    private static boolean extractZipWithBackup(File zipFile, File dstRoot, List<String> stagedRelPaths) {
        boolean extractedAny = false;
        byte[] buf = new byte[32768];
        String commonPrefix = null;
        boolean hasRootFile = false;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    String rel = entry.getName().replace('\\', '/');
                    while (rel.startsWith("/")) rel = rel.substring(1);
                    int slash = rel.indexOf('/');
                    if (slash < 0) {
                        hasRootFile = true;
                        break;
                    }
                    String top = rel.substring(0, slash + 1);
                    if (commonPrefix == null) {
                        commonPrefix = top;
                    } else if (!commonPrefix.equals(top)) {
                        commonPrefix = null;
                        hasRootFile = true;
                        break;
                    }
                }
                zis.closeEntry();
            }
        } catch (Exception ignored) {}
        if (hasRootFile || (commonPrefix != null && commonPrefix.equalsIgnoreCase("reframework/"))) {
            commonPrefix = null;
        }

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String rel = entry.getName().replace('\\', '/');
                while (rel.startsWith("/")) rel = rel.substring(1);
                if (commonPrefix != null && rel.startsWith(commonPrefix)) {
                    rel = rel.substring(commonPrefix.length());
                }
                if (rel.isEmpty() || rel.contains("..")) {
                    zis.closeEntry();
                    continue;
                }
                File dst = new File(dstRoot, rel);
                File parent = dst.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();

                backupIfFirstTime(dstRoot, rel, stagedRelPaths);
                try (FileOutputStream fos = new FileOutputStream(dst)) {
                    int n;
                    while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
                }
                stagedRelPaths.add(rel);
                extractedAny = true;
                zis.closeEntry();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to extract mod zip " + zipFile.getName() + ": " + e.getMessage());
        }
        return extractedAny;
    }

    private static boolean copyFileWithBackup(File src, File dstRoot, String rel, List<String> stagedRelPaths) {
        try {
            File dst = new File(dstRoot, rel);
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            backupIfFirstTime(dstRoot, rel, stagedRelPaths);
            FileUtils.copy(src, dst);
            stagedRelPaths.add(rel);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to copy drop file " + src.getName() + ": " + e.getMessage());
            return false;
        }
    }

    private static boolean copyAssetWithBackup(AssetManager am, String assetPath, File dstRoot,
                                               String rel, List<String> stagedRelPaths) {
        try (InputStream in = am.open(assetPath)) {
            File dst = new File(dstRoot, rel);
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            backupIfFirstTime(dstRoot, rel, stagedRelPaths);
            try (FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            stagedRelPaths.add(rel);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "Asset unavailable: " + assetPath);
            return false;
        }
    }

    private static void backupIfFirstTime(File dstRoot, String rel, List<String> stagedRelPaths) {
        if (stagedRelPaths.contains(rel)) return;
        File dst = new File(dstRoot, rel);
        File backup = new File(dstRoot, rel + ".wl_mod_orig");
        if (dst.isFile() && !backup.exists()) {
            try { FileUtils.copy(dst, backup); } catch (Exception ignored) {}
        }
    }

    private static void patchUnrealEngineIni(File winePrefixDir, String relUnderUserProfile,
                                             String patchContent, boolean makeReadOnly) {
        File usersDir = new File(winePrefixDir, "drive_c/users");
        if (!usersDir.isDirectory()) return;
        File[] userDirs = usersDir.listFiles();
        if (userDirs == null) return;

        List<String> requiredLines = new ArrayList<>();
        for (String line : patchContent.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("[")) {
                requiredLines.add(t);
            }
        }
        if (requiredLines.isEmpty()) return;

        for (File userDir : userDirs) {
            if (!userDir.isDirectory()) continue;
            String uname = userDir.getName().toLowerCase(Locale.ENGLISH);
            if ("public".equals(uname)) continue;
            File iniFile = new File(userDir, relUnderUserProfile);
            File parent = iniFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            String existing = iniFile.isFile() ? FileUtils.readString(iniFile) : "";
            if (existing == null) existing = "";

            StringBuilder missing = new StringBuilder();
            for (String req : requiredLines) {
                if (!existing.contains(req)) {
                    missing.append(req).append('\n');
                }
            }
            if (missing.length() > 0) {
                if (iniFile.exists()) iniFile.setWritable(true);
                String block = "[SystemSettings]\n" + missing;
                String updated = existing.isEmpty() ? block : (existing.trim() + "\n\n" + block);
                FileUtils.writeString(iniFile, updated);
                Log.i(TAG, "Applied UE Engine.ini patch (" + (makeReadOnly ? "RO" : "RW") + "): " + iniFile.getAbsolutePath());
            }
            if (makeReadOnly && iniFile.isFile()) {
                iniFile.setReadOnly();
            }
        }
    }

    private static void prependDllOverrides(EnvVars envVars, String overrides) {
        String cur = envVars.get("WINEDLLOVERRIDES");
        if (cur == null || cur.isEmpty()) {
            envVars.put("WINEDLLOVERRIDES", overrides);
        } else {
            envVars.put("WINEDLLOVERRIDES", overrides + ";" + cur);
        }
    }
}
