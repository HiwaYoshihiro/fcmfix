package com.kooritea.fcmfix.util;

import android.content.Intent;
import android.os.Bundle;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class FcmLogicTest {

    @Test
    public void isFCMAction_matchesSupportedActionsAndRejectsOthers() {
        assertTrue(FcmLogic.isFCMAction("com.google.android.c2dm.intent.RECEIVE"));
        assertTrue(FcmLogic.isFCMAction("org.microg.gms.android.c2dm.intent.RECEIVE"));
        assertTrue(FcmLogic.isFCMAction("com.google.firebase.MESSAGING_EVENT"));
        assertTrue(FcmLogic.isFCMAction("com.google.firebase.INSTANCE_ID_EVENT"));

        assertFalse(FcmLogic.isFCMAction(null));
        assertFalse(FcmLogic.isFCMAction(""));
        assertFalse(FcmLogic.isFCMAction("android.intent.action.BOOT_COMPLETED"));
        assertFalse(FcmLogic.isFCMAction("com.google.android.c2dm.intent.REGISTRATION"));
    }

    @Test
    public void extractTargetPackage_prefersComponentThenIntentPackage() {
        assertEquals("com.example.comp", FcmLogic.extractTargetPackage("com.example.comp", "com.example.pkg"));
        assertEquals("com.example.pkg", FcmLogic.extractTargetPackage(null, "com.example.pkg"));
        assertEquals("com.example.pkg", FcmLogic.extractTargetPackage("", "com.example.pkg"));
        assertNull(FcmLogic.extractTargetPackage(null, null));
        assertNull(FcmLogic.extractTargetPackage("", ""));
    }

    @Test
    public void resolveBroadcastParamIndices_handlesAndroid17BroadcastController() {
        Class<?>[] a17Params = new Class<?>[]{
                Object.class, String.class, String.class, Intent.class, String.class,
                Object.class, Object.class, int.class, String.class, Bundle.class,
                String[].class, String[].class, String[].class, int.class, Bundle.class,
                boolean.class, boolean.class, int.class, int.class, int.class,
                int.class, int.class, Object.class, int[].class, Object.class
        };

        int[] indices = FcmLogic.resolveBroadcastParamIndices(a17Params, 37);
        assertArrayEquals(new int[]{3, 13, 14, 21}, indices);
    }

    @Test
    public void resolveBroadcastParamIndices_handlesLegacy21ParamSignature() {
        Class<?>[] legacyParams = new Class<?>[]{
                Object.class, String.class, String.class, Intent.class, String.class,
                Object.class, int.class, String.class, Bundle.class,
                String[].class, String[].class, String[].class, int.class, Bundle.class,
                boolean.class, boolean.class, int.class, int.class, int.class,
                int.class, int.class
        };

        int[] indices = FcmLogic.resolveBroadcastParamIndices(legacyParams, 34);
        assertArrayEquals(new int[]{3, 12, 13, 20}, indices);
    }

    @Test
    public void resolveBroadcastParamIndices_handlesSdk29AndSdk30Signatures() {
        Class<?>[] sdk29Params = new Class<?>[]{
                Object.class, String.class, Intent.class, String.class, Object.class,
                int.class, String.class, Bundle.class, String[].class, int.class,
                Bundle.class, boolean.class, boolean.class, int.class, int.class, int.class
        };
        assertArrayEquals(new int[]{2, 9, 10, 15}, FcmLogic.resolveBroadcastParamIndices(sdk29Params, 29));

        Class<?>[] sdk30Params = new Class<?>[]{
                Object.class, String.class, String.class, Intent.class, String.class,
                Object.class, int.class, String.class, Bundle.class, String[].class,
                int.class, Bundle.class, boolean.class, boolean.class, int.class,
                int.class, int.class
        };
        assertArrayEquals(new int[]{3, 10, 11, 16}, FcmLogic.resolveBroadcastParamIndices(sdk30Params, 30));
    }

    @Test
    public void resolveBroadcastParamIndices_rejectsMismatchedOrShortSignatures() {
        assertNull(FcmLogic.resolveBroadcastParamIndices(null, 37));
        assertNull(FcmLogic.resolveBroadcastParamIndices(new Class<?>[]{Intent.class, int.class}, 37));

        Class<?>[] wrongAppOp = new Class<?>[]{
                Object.class, String.class, String.class, Intent.class, String.class,
                Object.class, Object.class, int.class, String.class, Bundle.class,
                String[].class, String[].class, String[].class, String.class, Bundle.class,
                boolean.class, boolean.class, int.class, int.class, int.class,
                int.class, int.class, Object.class, int[].class, Object.class
        };
        assertNull(FcmLogic.resolveBroadcastParamIndices(wrongAppOp, 37));
    }

    @Test
    public void isValidKeepNotificationSignature_validatesTypesAndBounds() {
        Class<?>[] valid = new Class<?>[]{
                int.class, int.class, String.class, String.class,
                int.class, int.class, int.class, int.class
        };
        assertTrue(FcmLogic.isValidKeepNotificationSignature(valid, 2, 7));
        assertFalse(FcmLogic.isValidKeepNotificationSignature(valid, 2, 8));
        assertFalse(FcmLogic.isValidKeepNotificationSignature(valid, 0, 7));
        assertFalse(FcmLogic.isValidKeepNotificationSignature(null, 2, 7));
    }

    @Test
    public void isValidLocalNotificationSignature_validatesTypesAndBounds() {
        Class<?>[] valid = new Class<?>[]{Object.class, Object.class, int.class, String.class};
        assertTrue(FcmLogic.isValidLocalNotificationSignature(valid, 3));
        assertFalse(FcmLogic.isValidLocalNotificationSignature(valid, 2));
        assertFalse(FcmLogic.isValidLocalNotificationSignature(valid, 4));
        assertFalse(FcmLogic.isValidLocalNotificationSignature(null, 3));
    }

    @Test
    public void mergeUniqueStrings_handlesNullDedupAndNoOp() {
        Set<String> add = new LinkedHashSet<>(Arrays.asList("com.a", "com.b"));
        assertArrayEquals(new String[]{"com.a", "com.b"}, FcmLogic.mergeUniqueStrings(null, add));

        String[] alreadyComplete = new String[]{"com.x", "com.a", "com.b"};
        assertSame(alreadyComplete, FcmLogic.mergeUniqueStrings(alreadyComplete, add));

        String[] partial = new String[]{"com.x", "com.a"};
        assertArrayEquals(new String[]{"com.x", "com.a", "com.b"}, FcmLogic.mergeUniqueStrings(partial, add));

        String[] emptyAdd = new String[]{"com.x"};
        assertSame(emptyAdd, FcmLogic.mergeUniqueStrings(emptyAdd, Collections.emptySet()));
    }

    @Test
    public void mergeUniqueInts_handlesNullDedupSortAndNoOp() {
        assertArrayEquals(new int[]{10100, 10200}, FcmLogic.mergeUniqueInts(null, new int[]{10200, 10100, 10100}));

        int[] alreadyComplete = new int[]{10001, 10100, 10200};
        assertSame(alreadyComplete, FcmLogic.mergeUniqueInts(alreadyComplete, new int[]{10100, 10200}));

        int[] partial = new int[]{10001, 10200};
        assertArrayEquals(new int[]{10001, 10100, 10200}, FcmLogic.mergeUniqueInts(partial, new int[]{10100, 10200}));

        int[] unchanged = new int[]{10001};
        assertSame(unchanged, FcmLogic.mergeUniqueInts(unchanged, new int[0]));
    }

    @Test
    public void shouldAllowRecentWake_checksWindowAndClockJump() {
        assertFalse(FcmLogic.shouldAllowRecentWake(10_000L, null, 20_000L));
        assertTrue(FcmLogic.shouldAllowRecentWake(10_000L, 10_000L, 20_000L));
        assertTrue(FcmLogic.shouldAllowRecentWake(30_000L, 10_000L, 20_000L));
        assertFalse(FcmLogic.shouldAllowRecentWake(30_001L, 10_000L, 20_000L));
        assertFalse(FcmLogic.shouldAllowRecentWake(9_999L, 10_000L, 20_000L));
    }

    @Test
    public void clampStandbyBucket_preservesExemptAndActiveClampsDemotions() {
        assertEquals(5, FcmLogic.clampStandbyBucket(5));
        assertEquals(10, FcmLogic.clampStandbyBucket(10));
        assertEquals(10, FcmLogic.clampStandbyBucket(20));
        assertEquals(10, FcmLogic.clampStandbyBucket(30));
        assertEquals(10, FcmLogic.clampStandbyBucket(40));
        assertEquals(10, FcmLogic.clampStandbyBucket(45));
        assertEquals(10, FcmLogic.clampStandbyBucket(50));
    }

    @Test
    public void normalizeUserId_mapsNegativeUsersToOwner() {
        assertEquals(0, FcmLogic.normalizeUserId(0));
        assertEquals(999, FcmLogic.normalizeUserId(999));
        assertEquals(0, FcmLogic.normalizeUserId(-1));
        assertEquals(0, FcmLogic.normalizeUserId(-2));
    }

    @Test
    public void shouldRetryConfigLoad_enforcesCooldownAfterFailure() {
        assertTrue(FcmLogic.shouldRetryConfigLoad(1_000L, -1L, 10_000L));
        assertFalse(FcmLogic.shouldRetryConfigLoad(10_000L, 5_000L, 10_000L));
        assertFalse(FcmLogic.shouldRetryConfigLoad(14_999L, 5_000L, 10_000L));
        assertTrue(FcmLogic.shouldRetryConfigLoad(15_000L, 5_000L, 10_000L));
        // Clock jumped backwards relative to recorded monotonic failure time: allow retry safely
        assertTrue(FcmLogic.shouldRetryConfigLoad(4_000L, 5_000L, 10_000L));
    }

    @Test
    public void resolvePackagesForUser_handlesOwnerDualAppAndAllUsers() {
        Map<Integer, Set<String>> byUser = new HashMap<>();
        byUser.put(0, new LinkedHashSet<>(Arrays.asList("tw.nekomimi.nekogram", "com.zing.zalo")));
        byUser.put(999, Collections.singleton("com.whatsapp"));

        assertEquals(Collections.emptySet(), FcmLogic.resolvePackagesForUser(null, 0));
        assertEquals(Collections.singleton("com.whatsapp"), FcmLogic.resolvePackagesForUser(byUser, 999));
        assertEquals(Collections.emptySet(), FcmLogic.resolvePackagesForUser(byUser, 10));
        assertEquals(
                new LinkedHashSet<>(Arrays.asList("tw.nekomimi.nekogram", "com.zing.zalo", "com.whatsapp")),
                FcmLogic.resolvePackagesForUser(byUser, -1)
        );
    }

    @Test
    public void shouldDispatchCooldown_coalescesBurstAndHandlesClockReset() {
        assertTrue(FcmLogic.shouldDispatchCooldown(10_000L, null, 5_000L));
        assertTrue(FcmLogic.shouldDispatchCooldown(10_000L, 10_000L, 0L));
        assertFalse(FcmLogic.shouldDispatchCooldown(10_000L, 10_000L, 5_000L));
        assertFalse(FcmLogic.shouldDispatchCooldown(14_999L, 10_000L, 5_000L));
        assertTrue(FcmLogic.shouldDispatchCooldown(15_000L, 10_000L, 5_000L));
        assertTrue(FcmLogic.shouldDispatchCooldown(9_000L, 10_000L, 5_000L));
    }

    @Test
    public void userPkgKey_normalizesNegativeUsers() {
        assertEquals("0:com.zing.zalo", FcmLogic.userPkgKey(0, "com.zing.zalo"));
        assertEquals("999:com.zing.zalo", FcmLogic.userPkgKey(999, "com.zing.zalo"));
        assertEquals("0:com.zing.zalo", FcmLogic.userPkgKey(-1, "com.zing.zalo"));
    }
}
