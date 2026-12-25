package com.kooritea.fcmfix.util;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class UpdateLogicTest {

    @Test
    public void isNewerVersion_comparesNumericSegmentsAndTags() {
        assertTrue(UpdateLogic.isNewerVersion("0.8.0", "v0.8.1"));
        assertTrue(UpdateLogic.isNewerVersion("0.8.0", "0.8.1"));
        assertTrue(UpdateLogic.isNewerVersion("0.8.9", "v0.10.0"));
        assertTrue(UpdateLogic.isNewerVersion("0.8", "v0.8.1"));
        assertTrue(UpdateLogic.isNewerVersion("0.8.0-rc1", "v0.8.0"));
        assertTrue(UpdateLogic.isNewerVersion("0.8.0-alpha", "v0.8.0-beta"));

        assertFalse(UpdateLogic.isNewerVersion("0.8.0", "v0.8.0"));
        assertFalse(UpdateLogic.isNewerVersion("0.8", "v0.8.0"));
        assertFalse(UpdateLogic.isNewerVersion("0.8.1", "v0.8.0"));
        assertFalse(UpdateLogic.isNewerVersion("0.8.0", "v0.8.0-rc1"));
        assertFalse(UpdateLogic.isNewerVersion("0.8.0", "nightly"));
        assertFalse(UpdateLogic.isNewerVersion("", "v0.8.1"));
        assertFalse(UpdateLogic.isNewerVersion("0.8.0", null));
    }

    @Test
    public void normalizeSha256Digest_acceptsPrefixedOrRaw64HexOnly() {
        String rawUpper = "860515FD70163855650133543F804D00727E01D405121EAA5FA1163E1BB0FC3B";
        String expected = "860515fd70163855650133543f804d00727e01d405121eaa5fa1163e1bb0fc3b";

        assertEquals(expected, UpdateLogic.normalizeSha256Digest("sha256:" + rawUpper));
        assertEquals(expected, UpdateLogic.normalizeSha256Digest(" SHA256:" + expected + " "));
        assertEquals(expected, UpdateLogic.normalizeSha256Digest(rawUpper));

        assertNull(UpdateLogic.normalizeSha256Digest(null));
        assertNull(UpdateLogic.normalizeSha256Digest(""));
        assertNull(UpdateLogic.normalizeSha256Digest("sha1:" + expected));
        assertNull(UpdateLogic.normalizeSha256Digest("sha256:1234"));
        assertNull(UpdateLogic.normalizeSha256Digest("sha256:" + expected.substring(0, 63) + "g"));
    }

    @Test
    public void matchesSha256_comparesCaseInsensitivelyAndRejectsMissing() {
        String digest = "860515fd70163855650133543f804d00727e01d405121eaa5fa1163e1bb0fc3b";
        assertTrue(UpdateLogic.matchesSha256(digest, digest.toUpperCase()));
        assertFalse(UpdateLogic.matchesSha256(digest, "0".repeat(64)));
        assertFalse(UpdateLogic.matchesSha256(null, digest));
        assertFalse(UpdateLogic.matchesSha256(digest, null));
    }

    @Test
    public void isAllowedDownloadUrl_enforcesHttpsAndGitHubHosts() {
        assertTrue(UpdateLogic.isAllowedDownloadUrl(
                "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix-0.8.1-a17-hyperos4.apk"));
        assertTrue(UpdateLogic.isAllowedDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-123/abc?token=1"));
        assertTrue(UpdateLogic.isAllowedDownloadUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset-123/abc"));
        assertTrue(UpdateLogic.isAllowedDownloadUrl(
                "https://api.github.com/repos/HiwaYoshihiro/fcmfix/releases/assets/123"));

        assertFalse(UpdateLogic.isAllowedDownloadUrl(
                "http://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix.apk"));
        assertFalse(UpdateLogic.isAllowedDownloadUrl("https://github.com.evil.com/fcmfix.apk"));
        assertFalse(UpdateLogic.isAllowedDownloadUrl("https://evil.example/github.com/fcmfix.apk"));
        assertFalse(UpdateLogic.isAllowedDownloadUrl("javascript:alert(1)"));
        assertFalse(UpdateLogic.isAllowedDownloadUrl(""));
        assertFalse(UpdateLogic.isAllowedDownloadUrl(null));
    }

    @Test
    public void isSafeApkFileName_rejectsTraversalAndNonApkNames() {
        assertTrue(UpdateLogic.isSafeApkFileName("fcmfix-0.8.1-a17-hyperos4.apk"));
        assertTrue(UpdateLogic.isSafeApkFileName("app-release.APK"));

        assertFalse(UpdateLogic.isSafeApkFileName("../fcmfix.apk"));
        assertFalse(UpdateLogic.isSafeApkFileName("dir/fcmfix.apk"));
        assertFalse(UpdateLogic.isSafeApkFileName("dir\\fcmfix.apk"));
        assertFalse(UpdateLogic.isSafeApkFileName("notes.txt"));
        assertFalse(UpdateLogic.isSafeApkFileName(""));
        assertFalse(UpdateLogic.isSafeApkFileName(null));
    }

    @Test
    public void selectBestApkAssetIndex_prefersSignedFcmfixApk() {
        List<UpdateLogic.AssetCandidate> candidates = Arrays.asList(
                new UpdateLogic.AssetCandidate("fcmfix-debug.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix-debug.apk"),
                new UpdateLogic.AssetCandidate("fcmfix-unsigned.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix-unsigned.apk"),
                new UpdateLogic.AssetCandidate("other-app.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/other-app.apk"),
                new UpdateLogic.AssetCandidate("fcmfix-0.8.1-a17-hyperos4.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix-0.8.1-a17-hyperos4.apk")
        );
        assertEquals(3, UpdateLogic.selectBestApkAssetIndex(candidates));

        List<UpdateLogic.AssetCandidate> fallbackOnly = Arrays.asList(
                new UpdateLogic.AssetCandidate("fcmfix-unsigned.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix-unsigned.apk"),
                new UpdateLogic.AssetCandidate("release.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/release.apk")
        );
        assertEquals(1, UpdateLogic.selectBestApkAssetIndex(fallbackOnly));

        List<UpdateLogic.AssetCandidate> unsafeOrExcluded = Arrays.asList(
                new UpdateLogic.AssetCandidate("fcmfix-unsigned.apk", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/fcmfix-unsigned.apk"),
                new UpdateLogic.AssetCandidate("fcmfix.apk", "https://evil.example/fcmfix.apk"),
                new UpdateLogic.AssetCandidate("checksums.txt", "https://github.com/HiwaYoshihiro/fcmfix/releases/download/v0.8.1/checksums.txt")
        );
        assertEquals(-1, UpdateLogic.selectBestApkAssetIndex(unsafeOrExcluded));
        assertEquals(-1, UpdateLogic.selectBestApkAssetIndex(Collections.emptyList()));
    }

    @Test
    public void formatBytes_formatsReadableUnits() {
        assertEquals("512 B", UpdateLogic.formatBytes(512));
        assertEquals("1.0 KB", UpdateLogic.formatBytes(1024));
        assertEquals("6.1 MB", UpdateLogic.formatBytes(6_439_622));
        assertEquals("0 B", UpdateLogic.formatBytes(-5));
    }
}
