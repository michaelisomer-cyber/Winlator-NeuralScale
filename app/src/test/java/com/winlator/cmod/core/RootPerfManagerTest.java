package com.winlator.cmod.core;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RootPerfManagerTest {

    @Test
    public void normalizeSafeStoragePath_acceptsOnlySafeExternalStorageSubtrees() {
        assertEquals("/storage/emulated/0", RootPerfManager.normalizeSafeStoragePath("/storage/emulated/0"));
        assertEquals("/storage/emulated/0", RootPerfManager.normalizeSafeStoragePath("/storage/emulated/0/"));
        assertEquals("/storage/emulated/0", RootPerfManager.normalizeSafeStoragePath("/sdcard"));
        assertEquals("/storage/emulated/0/Download", RootPerfManager.normalizeSafeStoragePath("/sdcard/Download/"));
        assertEquals("/storage/emulated/0/Games/Skyrim",
                RootPerfManager.normalizeSafeStoragePath("/storage/emulated/0//Games///Skyrim/"));

        assertNull(RootPerfManager.normalizeSafeStoragePath(null));
        assertNull(RootPerfManager.normalizeSafeStoragePath(""));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/data"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/data/media/0"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/data/data/com.winlator.cmod"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/system/bin"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/vendor/lib64"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/storage/emulated/0/../system"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/sdcard/Games/../../etc"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/storage/emulated/0/Android"));
        assertNull(RootPerfManager.normalizeSafeStoragePath("/storage/emulated/0/Android/data/com.foo"));
    }

    @Test
    public void collectSafeFuseBindPaths_deduplicatesAndCollapsesChildrenUnderParent() {
        String[] drives = {
                "/storage/emulated/0/Download",
                "/sdcard/Games",
                "/storage/emulated/0",
                "/data/data/com.winlator.cmod/files",
                "/system"
        };
        List<String> result = RootPerfManager.collectSafeFuseBindPaths(drives);
        assertEquals(Collections.singletonList("/storage/emulated/0"), result);

        String[] subDrives = {
                "/sdcard/Games/Sub",
                "/storage/emulated/0/Download/",
                "/storage/emulated/0/Games"
        };
        List<String> subResult = RootPerfManager.collectSafeFuseBindPaths(subDrives);
        assertEquals(Arrays.asList("/storage/emulated/0/Games", "/storage/emulated/0/Download"), subResult);
    }

    @Test
    public void buildLaunchSpecBytes_encodesValidNullDelimitedSpec() throws Exception {
        byte[] bytes = RootPerfManager.buildLaunchSpecBytes(
                10312,
                10312,
                "/data/user/0/com.winlator.cmod/files/imagefs",
                "/data/user/0/com.winlator.cmod/files/imagefs/tmp/test.status",
                true,
                Collections.singletonList("/storage/emulated/0/Download"),
                new String[] { "/bin/wine", "explorer", "/desktop=shell,1280x720" },
                Arrays.asList("WINEESYNC=1", "LD_PRELOAD=/usr/lib/libfakeinput.so")
        );

        List<String> tokens = splitNulTokens(bytes);
        assertEquals("WLR1", tokens.get(0));
        assertEquals("UID=10312", tokens.get(1));
        assertEquals("GID=10312", tokens.get(2));
        assertEquals("WORKDIR=/data/user/0/com.winlator.cmod/files/imagefs", tokens.get(3));
        assertEquals("STATUS=/data/user/0/com.winlator.cmod/files/imagefs/tmp/test.status", tokens.get(4));
        assertEquals("FUSE_RO=1", tokens.get(5));
        assertEquals("BIND=/storage/emulated/0/Download", tokens.get(6));
        assertEquals("END_HDR", tokens.get(7));
        assertEquals("ARGC=3", tokens.get(8));
        assertEquals("/bin/wine", tokens.get(9));
        assertEquals("explorer", tokens.get(10));
        assertEquals("/desktop=shell,1280x720", tokens.get(11));
        assertEquals("ENVC=2", tokens.get(12));
        assertEquals("WINEESYNC=1", tokens.get(13));
        assertEquals("LD_PRELOAD=/usr/lib/libfakeinput.so", tokens.get(14));
        assertEquals(15, tokens.size());
    }

    @Test
    public void configNeedsRootLauncher_onlyWhenFuseBypassEnabled() {
        assertFalse(new RootPerfManager.Config(false, false).needsRootLauncher());
        assertFalse(new RootPerfManager.Config(false, true).needsRootLauncher());
        assertTrue(new RootPerfManager.Config(true, false).needsRootLauncher());
        assertTrue(new RootPerfManager.Config(true, true).needsRootLauncher());
    }

    private static List<String> splitNulTokens(byte[] data) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] == 0) {
                out.add(new String(data, start, i - start, StandardCharsets.UTF_8));
                start = i + 1;
            }
        }
        return out;
    }
}
