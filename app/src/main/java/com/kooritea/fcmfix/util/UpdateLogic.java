package com.kooritea.fcmfix.util;

import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class UpdateLogic {

    private static final Pattern VERSION_PATTERN =
            Pattern.compile("^[vV]?(\\d+(?:\\.\\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+.*)?$");
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com"
    ));

    private UpdateLogic() {
    }

    public static final class AssetCandidate {
        public final String name;
        public final String downloadUrl;

        public AssetCandidate(String name, String downloadUrl) {
            this.name = name;
            this.downloadUrl = downloadUrl;
        }
    }

    public static boolean isNewerVersion(String currentVersion, String latestTagOrVersion) {
        ParsedVersion current = parseVersion(currentVersion);
        ParsedVersion latest = parseVersion(latestTagOrVersion);
        if (current == null || latest == null) {
            return false;
        }
        int maxLen = Math.max(current.numbers.length, latest.numbers.length);
        for (int i = 0; i < maxLen; i++) {
            int c = i < current.numbers.length ? current.numbers[i] : 0;
            int l = i < latest.numbers.length ? latest.numbers[i] : 0;
            if (l != c) {
                return l > c;
            }
        }
        if (current.prerelease == null && latest.prerelease == null) {
            return false;
        }
        if (current.prerelease != null && latest.prerelease == null) {
            return true;
        }
        if (current.prerelease == null) {
            return false;
        }
        return comparePrerelease(latest.prerelease, current.prerelease) > 0;
    }

    public static String normalizeSha256Digest(String digest) {
        if (digest == null) {
            return null;
        }
        String trimmed = digest.trim().toLowerCase(Locale.US);
        if (trimmed.startsWith("sha256:")) {
            trimmed = trimmed.substring("sha256:".length()).trim();
        } else if (trimmed.contains(":")) {
            return null;
        }
        return SHA256_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    public static boolean matchesSha256(String expectedNormalizedOrRaw, String actualHex) {
        String expected = normalizeSha256Digest(expectedNormalizedOrRaw);
        String actual = normalizeSha256Digest(actualHex);
        return expected != null && expected.equals(actual);
    }

    public static boolean isAllowedDownloadUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        try {
            URI uri = new URI(url.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            int port = uri.getPort();
            if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (host == null || uri.getUserInfo() != null) {
                return false;
            }
            if (port != -1 && port != 443) {
                return false;
            }
            return ALLOWED_HOSTS.contains(host.toLowerCase(Locale.US));
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isSafeApkFileName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            return false;
        }
        return name.toLowerCase(Locale.US).endsWith(".apk");
    }

    public static int selectBestApkAssetIndex(List<AssetCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return -1;
        }
        int fallbackIndex = -1;
        for (int i = 0; i < candidates.size(); i++) {
            AssetCandidate candidate = candidates.get(i);
            if (candidate == null
                    || !isSafeApkFileName(candidate.name)
                    || !isAllowedDownloadUrl(candidate.downloadUrl)) {
                continue;
            }
            String lower = candidate.name.toLowerCase(Locale.US);
            if (lower.contains("unsigned") || lower.contains("debug")) {
                continue;
            }
            if (lower.contains("fcmfix")) {
                return i;
            }
            if (fallbackIndex < 0) {
                fallbackIndex = i;
            }
        }
        return fallbackIndex;
    }

    public static String formatBytes(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        return String.format(Locale.US, "%.1f MB", mb);
    }

    private static ParsedVersion parseVersion(String raw) {
        if (raw == null) {
            return null;
        }
        Matcher matcher = VERSION_PATTERN.matcher(raw.trim());
        if (!matcher.matches()) {
            return null;
        }
        String[] parts = matcher.group(1).split("\\.");
        int[] numbers = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                numbers[i] = Integer.parseInt(parts[i]);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return new ParsedVersion(numbers, matcher.group(2));
    }

    private static int comparePrerelease(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int len = Math.min(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            String sa = pa[i];
            String sb = pb[i];
            if (sa.equals(sb)) {
                continue;
            }
            boolean na = isDigits(sa);
            boolean nb = isDigits(sb);
            if (na && nb) {
                try {
                    return Integer.compare(Integer.parseInt(sa), Integer.parseInt(sb));
                } catch (NumberFormatException ignored) {
                    return sa.compareToIgnoreCase(sb);
                }
            }
            return sa.compareToIgnoreCase(sb);
        }
        return Integer.compare(pa.length, pb.length);
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static final class ParsedVersion {
        final int[] numbers;
        final String prerelease;

        ParsedVersion(int[] numbers, String prerelease) {
            this.numbers = numbers;
            this.prerelease = prerelease;
        }
    }
}
