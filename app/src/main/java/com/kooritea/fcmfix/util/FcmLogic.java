package com.kooritea.fcmfix.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class FcmLogic {

    private static final String INTENT_CLASS_NAME = "android.content.Intent";
    private static final String BUNDLE_CLASS_NAME = "android.os.Bundle";
    private static final int STANDBY_BUCKET_ACTIVE = 10;

    private FcmLogic() {
    }

    public static boolean isFCMAction(String action) {
        return action != null && (
                action.endsWith(".android.c2dm.intent.RECEIVE")
                        || "com.google.firebase.MESSAGING_EVENT".equals(action)
                        || "com.google.firebase.INSTANCE_ID_EVENT".equals(action)
        );
    }

    public static String extractTargetPackage(String componentPkg, String intentPkg) {
        if (componentPkg != null && !componentPkg.isEmpty()) {
            return componentPkg;
        }
        if (intentPkg != null && !intentPkg.isEmpty()) {
            return intentPkg;
        }
        return null;
    }

    /**
     * Resolves {@code [intentIdx, appOpIdx, bOptionsIdx, userIdIdx]} for
     * {@code broadcastIntentLocked}, validating parameter types strictly.
     * Returns {@code null} if the method signature does not match a known layout.
     */
    public static int[] resolveBroadcastParamIndices(Class<?>[] paramTypes, int sdkInt) {
        if (paramTypes == null || paramTypes.length < 16) {
            return null;
        }

        int len = paramTypes.length;
        int intentIdx = -1;
        int appOpIdx = -1;
        int bOptionsIdx = -1;
        int userIdIdx = -1;

        if (len >= 25 && isIntent(paramTypes[3]) && paramTypes[13] == int.class && isBundle(paramTypes[14]) && paramTypes[21] == int.class) {
            // Android 15-17 BroadcastController.broadcastIntentLocked (25 params, resultToApp at index 5)
            intentIdx = 3;
            appOpIdx = 13;
            bOptionsIdx = 14;
            userIdIdx = 21;
        } else if (sdkInt == 29 && isIntent(paramTypes[2]) && paramTypes[9] == int.class) {
            intentIdx = 2;
            appOpIdx = 9;
            bOptionsIdx = len > 10 && isBundle(paramTypes[10]) ? 10 : -1;
            userIdIdx = len > 15 && paramTypes[15] == int.class ? 15 : -1;
        } else if (sdkInt == 30 && isIntent(paramTypes[3]) && paramTypes[10] == int.class) {
            intentIdx = 3;
            appOpIdx = 10;
            bOptionsIdx = len > 11 && isBundle(paramTypes[11]) ? 11 : -1;
            userIdIdx = len > 16 && paramTypes[16] == int.class ? 16 : -1;
        } else if (sdkInt >= 31 && isIntent(paramTypes[3])) {
            int[] appOpCandidates = sdkInt >= 34 ? new int[]{13, 12} : new int[]{12, 11};
            for (int candidate : appOpCandidates) {
                if (len > candidate + 1 && paramTypes[candidate] == int.class && isBundle(paramTypes[candidate + 1])) {
                    intentIdx = 3;
                    appOpIdx = candidate;
                    bOptionsIdx = candidate + 1;
                    // For 21-param AMS.broadcastIntentLocked, userId is the last int param (index 20).
                    // For >= 25-param BroadcastController, handled above.
                    if (len == 21 && paramTypes[20] == int.class) {
                        userIdIdx = 20;
                    } else if (len > candidate + 8 && paramTypes[candidate + 8] == int.class) {
                        userIdIdx = candidate + 8;
                    } else if (len > candidate + 7 && paramTypes[candidate + 7] == int.class) {
                        userIdIdx = candidate + 7;
                    }
                    break;
                }
            }
        }

        if (intentIdx < 0 || appOpIdx < 0) {
            return null;
        }
        if (!isIntent(paramTypes[intentIdx]) || paramTypes[appOpIdx] != int.class) {
            return null;
        }
        if (bOptionsIdx >= 0 && (bOptionsIdx >= len || !isBundle(paramTypes[bOptionsIdx]))) {
            return null;
        }
        if (userIdIdx >= 0 && (userIdIdx >= len || paramTypes[userIdIdx] != int.class)) {
            return null;
        }
        return new int[]{intentIdx, appOpIdx, bOptionsIdx, userIdIdx};
    }

    public static boolean isValidKeepNotificationSignature(Class<?>[] paramTypes, int pkgIdx, int reasonIdx) {
        if (paramTypes == null || pkgIdx < 0 || reasonIdx < 0 || pkgIdx >= paramTypes.length || reasonIdx >= paramTypes.length) {
            return false;
        }
        return paramTypes[pkgIdx] == String.class && paramTypes[reasonIdx] == int.class;
    }

    public static boolean isValidLocalNotificationSignature(Class<?>[] paramTypes, int pkgIdx) {
        if (paramTypes == null || pkgIdx < 0 || pkgIdx >= paramTypes.length) {
            return false;
        }
        return paramTypes[pkgIdx] == String.class;
    }

    public static String[] mergeUniqueStrings(String[] existing, Collection<String> additions) {
        if (additions == null || additions.isEmpty()) {
            return existing == null ? new String[0] : existing;
        }
        if (existing == null || existing.length == 0) {
            Set<String> dedup = new LinkedHashSet<>();
            for (String item : additions) {
                if (item != null && !item.isEmpty()) {
                    dedup.add(item);
                }
            }
            return dedup.toArray(new String[0]);
        }

        Set<String> present = new HashSet<>(existing.length * 2);
        for (String item : existing) {
            if (item != null) {
                present.add(item);
            }
        }
        List<String> extra = null;
        for (String item : additions) {
            if (item != null && !item.isEmpty() && present.add(item)) {
                if (extra == null) {
                    extra = new ArrayList<>();
                }
                extra.add(item);
            }
        }
        if (extra == null) {
            return existing;
        }
        String[] merged = Arrays.copyOf(existing, existing.length + extra.size());
        for (int i = 0; i < extra.size(); i++) {
            merged[existing.length + i] = extra.get(i);
        }
        return merged;
    }

    /**
     * Merges missing IDs into {@code existing}. Returns the same {@code existing} reference when
     * nothing new is added; otherwise returns a deduplicated sorted array (required for
     * {@link Arrays#binarySearch} callers in Android's DeviceIdleController).
     */
    public static int[] mergeUniqueInts(int[] existing, int[] additions) {
        if (additions == null || additions.length == 0) {
            return existing == null ? new int[0] : existing;
        }
        if (existing == null || existing.length == 0) {
            int[] copy = Arrays.copyOf(additions, additions.length);
            Arrays.sort(copy);
            int write = 0;
            for (int value : copy) {
                if (write == 0 || copy[write - 1] != value) {
                    copy[write++] = value;
                }
            }
            return write == copy.length ? copy : Arrays.copyOf(copy, write);
        }

        Set<Integer> present = new HashSet<>(existing.length * 2);
        for (int value : existing) {
            present.add(value);
        }
        List<Integer> extra = null;
        for (int value : additions) {
            if (present.add(value)) {
                if (extra == null) {
                    extra = new ArrayList<>();
                }
                extra.add(value);
            }
        }
        if (extra == null) {
            return existing;
        }
        int[] merged = Arrays.copyOf(existing, existing.length + extra.size());
        for (int i = 0; i < extra.size(); i++) {
            merged[existing.length + i] = extra.get(i);
        }
        Arrays.sort(merged);
        return merged;
    }

    public static boolean shouldAllowRecentWake(long nowMs, Long lastWakeMs, long windowMs) {
        if (lastWakeMs == null || windowMs < 0) {
            return false;
        }
        long elapsed = nowMs - lastWakeMs;
        return elapsed >= 0 && elapsed <= windowMs;
    }

    public static int clampStandbyBucket(int bucket) {
        return bucket > STANDBY_BUCKET_ACTIVE ? STANDBY_BUCKET_ACTIVE : bucket;
    }

    public static int normalizeUserId(int rawUserId) {
        return rawUserId >= 0 ? rawUserId : 0;
    }

    public static boolean shouldRetryConfigLoad(long nowMs, long lastFailureMs, long cooldownMs) {
        if (lastFailureMs < 0) {
            return true;
        }
        long elapsed = nowMs - lastFailureMs;
        return elapsed < 0 || elapsed >= cooldownMs;
    }

    public static boolean shouldDispatchCooldown(long nowMs, Long lastMs, long cooldownMs) {
        if (lastMs == null || cooldownMs <= 0) {
            return true;
        }
        long elapsed = nowMs - lastMs;
        return elapsed < 0 || elapsed >= cooldownMs;
    }

    public static String userPkgKey(int rawUserId, String pkg) {
        return normalizeUserId(rawUserId) + ":" + pkg;
    }

    public static Set<String> resolvePackagesForUser(Map<Integer, Set<String>> byUser, int userId) {
        if (byUser == null || byUser.isEmpty()) {
            return Collections.emptySet();
        }
        if (userId < 0) {
            Set<String> union = new LinkedHashSet<>();
            for (Set<String> pkgs : byUser.values()) {
                if (pkgs != null && !pkgs.isEmpty()) {
                    union.addAll(pkgs);
                }
            }
            return union.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(union);
        }
        Set<String> pkgs = byUser.get(userId);
        return (pkgs == null || pkgs.isEmpty()) ? Collections.emptySet() : pkgs;
    }

    private static boolean isIntent(Class<?> type) {
        return type != null && INTENT_CLASS_NAME.equals(type.getName());
    }

    private static boolean isBundle(Class<?> type) {
        return type != null && BUNDLE_CLASS_NAME.equals(type.getName());
    }
}
