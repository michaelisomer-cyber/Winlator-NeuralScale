package com.winlator.cmod.contents;

import android.content.Context;
import android.net.Uri;
import android.os.Build;

import com.winlator.cmod.contentdialog.DriverRepo;
import com.winlator.cmod.contentdialog.RepositoryManagerDialog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public final class RemoteDriverCatalog {
    private RemoteDriverCatalog() {}

    public static final class Entry {
        public final String repository;
        public final String name;
        public final String url;
        public final String remark;

        Entry(String repository, String name, String url, String remark) {
            this.repository = repository;
            this.name = name;
            this.url = url;
            this.remark = remark != null ? remark : "";
        }
    }

    public static boolean isAndroid15OrHigher() {
        return Build.VERSION.SDK_INT >= 35;
    }

    /** Returns an actionable Android 15/16 graphical-bug fix remark for known Turnip/Adreno drivers. */
    public static String remarkForDriver(String driverName, String repoName) {
        if (driverName == null) return "";
        String n = driverName.toLowerCase(Locale.ENGLISH);
        String r = repoName != null ? repoName.toLowerCase(Locale.ENGLISH) : "";
        boolean isA1516 = isAndroid15OrHigher();
        String a15Tag = isA1516 ? "Android 15/16 Recommended" : "Android 15/16 Fix";

        if (n.contains("banners-aio")) {
            return a15Tag + " \u2022 All Adreno (6xx/7xx/8xx) \u2022 Fixes DX12 sync stall, A8xx/A7xx graphical glitches, One UI & SSBO";
        }
        if (n.contains("a8xx") && (r.contains("banner") || n.startsWith("turnip-v2"))) {
            return a15Tag + " \u2022 Adreno 840/830/825/810 (8 Elite) \u2022 Fixes A8xx shader, LRZ & VPC graphical bugs";
        }
        if (n.contains("8g2-oneui") || n.contains("oneui")) {
            return a15Tag + " \u2022 Adreno 740 / Samsung One UI \u2022 Fixes screen flicker & UBWC graphical glitches";
        }
        if (n.contains("710-720") || n.contains("a722")) {
            return "Android 15/16 \u2022 Adreno 710/720/722 \u2022 Experimental gralloc & rendering fixes (use TU_DEBUG=sysmem)";
        }
        if (n.contains("v38") && n.contains("patched")) {
            return a15Tag + " \u2022 Adreno 8xx \u2022 V38 + WinNative/A8xx patches: fixes graphical artifacts & AAA game bugs";
        }
        if (n.contains("v38")) {
            return a15Tag + " \u2022 Adreno 8xx (840/830/825/810) \u2022 Clean Mesa 27 Gen8 V38 baseline (use if Patched glitches)";
        }
        if (n.contains("v39") && n.contains("patched")) {
            return a15Tag + " \u2022 Adreno 8xx \u2022 V39 + unmerged AAA graphical & performance patches";
        }
        if (n.contains("v39")) {
            return a15Tag + " \u2022 Adreno 8xx \u2022 Clean Mesa 27.0.0-R2 Gen8 build (Vulkan 1.4.367)";
        }
        if (n.contains("v27.0.0-r3") || n.contains("v40")) {
            return a15Tag + " \u2022 Unified A6xx/A7xx/A8xx \u2022 V40 all-in-one Mesa 27 with merged graphical & stability fixes";
        }
        if (n.contains("v27.0.0-r2") || n.contains("v27.0.0-r1")) {
            return a15Tag + " \u2022 Adreno 6xx/7xx/8xx \u2022 Mesa 27 Turnip with updated Vulkan 1.4 & graphical bug fixes";
        }
        if (r.contains("banner") && n.contains("turnip")) {
            return a15Tag + " \u2022 Adreno 6xx/7xx (8 Gen 3 & older) \u2022 Latest Banners-Turnip: DX12 poll speedup & sync crash fix";
        }
        if (n.contains("qualcomm") || n.contains("v891") || n.contains("v886") || n.contains("v849") || n.contains("v805")) {
            return "Android 15/16 \u2022 Qualcomm Proprietary Vulkan \u2022 Best compatibility for FSR 4.1 NPU & Descriptor Buffers";
        }
        if (n.contains("turnip")) {
            if (repoName != null && !repoName.isEmpty()) {
                return "Mesa Turnip Vulkan \u2022 " + repoName;
            }
            return "Mesa Turnip open-source Adreno Vulkan driver";
        }
        return repoName != null ? repoName : "";
    }

    public static String remarkForDriver(String driverName) {
        return remarkForDriver(driverName, "");
    }

    private static boolean isSupportedAdrenoToolsAsset(String assetName) {
        String lower = assetName.toLowerCase(Locale.ENGLISH);
        if (!lower.endsWith(".zip")) return false;
        // Banners-Turnip also attaches Wayland & glibc Linux ICD zips that cannot load via AdrenoTools
        if (lower.endsWith("-wayland.zip") || lower.endsWith("-linux.zip")) return false;
        return true;
    }

    private static int priorityRank(Entry e) {
        String n = e.name.toLowerCase(Locale.ENGLISH);
        String r = e.repository.toLowerCase(Locale.ENGLISH);
        if (n.contains("banners-aio")) return 10;
        if (n.contains("a8xx") && r.contains("banner")) return 15;
        if (n.contains("v38") && n.contains("patched")) return 20;
        if (n.contains("v38")) return 22;
        if (n.contains("v39") && n.contains("patched")) return 25;
        if (n.contains("v39")) return 27;
        if (n.contains("v27.0.0-r3") || n.contains("v40")) return 30;
        if (r.contains("banner") && n.contains("8g2-oneui")) return 35;
        if (r.contains("banner") && !n.contains("710-720")) return 40;
        if (r.contains("banner")) return 45;
        if (n.contains("turnip")) return 60;
        return 80;
    }

    /** Guaranteed Android 15/16 Turnip graphical-fix drivers (deduplicated against live GitHub releases). */
    private static List<Entry> curatedAndroid1516TurnipEntries() {
        ArrayList<Entry> curated = new ArrayList<>();
        String bannersRepo = "Banners Turnip Drivers";
        String stevenRepo = "StevenMXZ Turnip Drivers";

        curated.add(new Entry(bannersRepo, "Turnip-v27.0.0-20261202-Banners-AIO",
                "https://github.com/The412Banner/Banners-Turnip/releases/download/v27.0.0-20261202/Turnip-v27.0.0-20261202-Banners-AIO.zip",
                remarkForDriver("Turnip-v27.0.0-20261202-Banners-AIO", bannersRepo)));
        curated.add(new Entry(bannersRepo, "Turnip-v27.0.0-20261202-A8xx",
                "https://github.com/The412Banner/Banners-Turnip/releases/download/v27.0.0-20261202/Turnip-v27.0.0-20261202-A8xx.zip",
                remarkForDriver("Turnip-v27.0.0-20261202-A8xx", bannersRepo)));
        curated.add(new Entry(bannersRepo, "Turnip-v27.0.0-20261202",
                "https://github.com/The412Banner/Banners-Turnip/releases/download/v27.0.0-20261202/Turnip-v27.0.0-20261202.zip",
                remarkForDriver("Turnip-v27.0.0-20261202", bannersRepo)));
        curated.add(new Entry(bannersRepo, "Turnip-v27.0.0-20261202-8G2-OneUI",
                "https://github.com/The412Banner/Banners-Turnip/releases/download/v27.0.0-20261202/Turnip-v27.0.0-20261202-8G2-OneUI.zip",
                remarkForDriver("Turnip-v27.0.0-20261202-8G2-OneUI", bannersRepo)));

        curated.add(new Entry(stevenRepo, "Turnip_Gen8_V38_Patched",
                "https://github.com/StevenMXZ/Adreno-Tools-Drivers/releases/download/v27.0.0-R1/Turnip_Gen8_V38_Patched.zip",
                remarkForDriver("Turnip_Gen8_V38_Patched", stevenRepo)));
        curated.add(new Entry(stevenRepo, "Turnip_Gen8_V38",
                "https://github.com/StevenMXZ/Adreno-Tools-Drivers/releases/download/v27.0.0-R1/Turnip_Gen8_V38.zip",
                remarkForDriver("Turnip_Gen8_V38", stevenRepo)));
        curated.add(new Entry(stevenRepo, "Turnip_Gen8_V39_Patched",
                "https://github.com/StevenMXZ/Adreno-Tools-Drivers/releases/download/v39/Turnip_Gen8_V39_Patched.zip",
                remarkForDriver("Turnip_Gen8_V39_Patched", stevenRepo)));
        curated.add(new Entry(stevenRepo, "Turnip_Gen8_V39",
                "https://github.com/StevenMXZ/Adreno-Tools-Drivers/releases/download/v39/Turnip_Gen8_V39.zip",
                remarkForDriver("Turnip_Gen8_V39", stevenRepo)));
        curated.add(new Entry(stevenRepo, "Turnip_v27.0.0-R3 (V40)",
                "https://github.com/StevenMXZ/Adreno-Tools-Drivers/releases/download/v40/Turnip_v27.0.0-R3.zip",
                remarkForDriver("Turnip_v27.0.0-R3 (V40)", stevenRepo)));
        return curated;
    }

    public static List<Entry> load(Context context) {
        LinkedHashMap<String, Entry> dedup = new LinkedHashMap<>();
        OkHttpClient http = new OkHttpClient();
        for (DriverRepo repo : RepositoryManagerDialog.loadDriverRepos(context, 0)) {
            if (repo.apiUrl == null || repo.apiUrl.isEmpty()) continue;
            boolean isBannersRepo = repo.apiUrl.toLowerCase(Locale.ENGLISH).contains("banners-turnip");
            String fetchUrl = repo.apiUrl;
            if (isBannersRepo && !fetchUrl.contains("?")) {
                fetchUrl += "?per_page=4";
            } else if (!fetchUrl.contains("?")) {
                fetchUrl += "?per_page=30";
            }
            Request req = new Request.Builder()
                    .url(fetchUrl)
                    .header("User-Agent", "Winlator-NeuralScale")
                    .build();
            try (Response response = http.newCall(req).execute()) {
                if (!response.isSuccessful() || response.body() == null) continue;
                JSONArray releases = new JSONArray(response.body().string());
                int maxReleases = isBannersRepo ? 3 : releases.length();
                int maxEntries = isBannersRepo ? 15 : 60;
                int accepted = 0;
                int usedReleases = 0;
                for (int i = 0; i < releases.length() && accepted < maxEntries && usedReleases < maxReleases; i++) {
                    JSONObject release = releases.optJSONObject(i);
                    if (release == null) continue;
                    JSONArray assets = release.optJSONArray("assets");
                    if (assets == null) continue;

                    String releaseName = release.optString("name", release.optString("tag_name", "")).trim();
                    ArrayList<JSONObject> zipAssets = new ArrayList<>();
                    for (int j = 0; j < assets.length(); j++) {
                        JSONObject asset = assets.optJSONObject(j);
                        if (asset == null) continue;
                        String url = asset.optString("browser_download_url", "");
                        String assetName = asset.optString("name", "");
                        if (!url.isEmpty() && isSupportedAdrenoToolsAsset(assetName)) {
                            zipAssets.add(asset);
                        }
                    }
                    if (zipAssets.isEmpty()) continue;
                    usedReleases++;

                    for (JSONObject asset : zipAssets) {
                        if (accepted >= maxEntries) break;
                        String url = asset.optString("browser_download_url", "");
                        String assetName = asset.optString("name", "");
                        String assetLabel = assetName.replaceFirst("(?i)\\.zip$", "").trim();

                        String name;
                        if (zipAssets.size() > 1) {
                            name = assetLabel.isEmpty() ? releaseName : assetLabel;
                        } else {
                            name = releaseName.isEmpty() ? assetLabel : releaseName;
                        }
                        if (name.isEmpty()) continue;

                        String key = name.toLowerCase(Locale.ENGLISH);
                        if (!dedup.containsKey(key)) {
                            dedup.put(key, new Entry(repo.name, name, url, remarkForDriver(name, repo.name)));
                            accepted++;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Ensure Android 15/16 curated Turnip graphical-fix drivers (Banners-Turnip + V38/V38 Patched/V39/V40)
        // are ALWAYS present even if GitHub rate-limits or a release page shifts.
        boolean hasLiveBanners = false;
        for (Entry e : dedup.values()) {
            if (e.repository.toLowerCase(Locale.ENGLISH).contains("banner")) {
                hasLiveBanners = true;
                break;
            }
        }
        for (Entry c : curatedAndroid1516TurnipEntries()) {
            if (hasLiveBanners && c.repository.toLowerCase(Locale.ENGLISH).contains("banner")) {
                // Live GitHub Banners-Turnip builds already loaded (always newest!)
                continue;
            }
            String key = c.name.toLowerCase(Locale.ENGLISH);
            boolean existsByUrl = false;
            for (Entry existing : dedup.values()) {
                if (existing.url.equalsIgnoreCase(c.url)) {
                    existsByUrl = true;
                    break;
                }
            }
            if (!dedup.containsKey(key) && !existsByUrl) {
                dedup.put(key, c);
            }
        }

        ArrayList<Entry> result = new ArrayList<>(dedup.values());
        if (isAndroid15OrHigher()) {
            // Prioritize Android 15/16 graphical-fix Turnip drivers at the top of the Settings dropdown
            result.sort((a, b) -> Integer.compare(priorityRank(a), priorityRank(b)));
        }
        return result;
    }

    public static String install(Context context, String url) {
        File archive = new File(context.getCacheDir(), "winz-driver-" + System.nanoTime() + ".zip");
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", "Winlator-NeuralScale")
                .build();
        try (Response response = new OkHttpClient().newCall(req).execute()) {
            if (!response.isSuccessful() || response.body() == null) return "";
            try (InputStream input = response.body().byteStream(); FileOutputStream output = new FileOutputStream(archive)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            }
            return new AdrenotoolsManager(context).installDriver(Uri.fromFile(archive));
        } catch (Exception ignored) {
            return "";
        } finally {
            archive.delete();
        }
    }
}
