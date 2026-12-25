package com.kooritea.fcmfix.xposed;

import android.content.Context;
import android.os.UserHandle;
import android.os.UserManager;

import com.kooritea.fcmfix.libxposed.XC_MethodHook;
import com.kooritea.fcmfix.libxposed.XposedBridge;
import com.kooritea.fcmfix.libxposed.XposedHelpers;
import com.kooritea.fcmfix.util.FcmLogic;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dynamic in-memory exemption from App Standby demotion and Doze power-save checks
 * for allowlisted packages. Does not mutate /data/system/deviceidle.xml.
 */
public class DozeStandbyFix extends XposedModule {

    private static final int PER_USER_RANGE = 100_000;

    private static volatile int[] cachedAllowAppIds = new int[0];
    private static volatile Set<Integer> cachedAllowAppIdSet = Collections.emptySet();
    private static volatile Map<Integer, Set<String>> cachedAllowPkgsByUser = Collections.emptyMap();
    private static final ExecutorService REBUILD_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fcmfix-doze-ids");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean userApiResolved = false;
    private static volatile Method getUserHandlesMethod = null;
    private static volatile Method getIdentifierMethod = null;
    private static volatile Method getAppIdMethod = null;

    public DozeStandbyFix(ClassLoader classLoader) {
        super(classLoader);
        try {
            hookAppStandbyController();
        } catch (Throwable e) {
            printLog("DozeStandbyFix AppStandbyController error: " + e.getMessage());
        }
        try {
            hookDeviceIdleController();
        } catch (Throwable e) {
            printLog("DozeStandbyFix DeviceIdleController error: " + e.getMessage());
        }
    }

    @Override
    protected void onConfigUpdated(Set<String> newAllowList) {
        if (!isUserUnlockedSafe()) {
            return;
        }
        REBUILD_EXECUTOR.execute(() -> rebuildAppIds(newAllowList));
    }

    private boolean isEnabled() {
        return isUserUnlockedSafe() && getBooleanConfig("exemptFromDozeAndStandby", true);
    }

    private void rebuildAppIds(Set<String> allowList) {
        Context ctx = context;
        if (ctx == null || allowList == null || allowList.isEmpty()) {
            cachedAllowAppIds = new int[0];
            cachedAllowAppIdSet = Collections.emptySet();
            cachedAllowPkgsByUser = Collections.emptyMap();
            return;
        }
        List<Integer> userIds = queryUserIds(ctx);
        Set<Integer> appIdSet = new HashSet<>();
        Map<Integer, Set<String>> pkgsByUser = new HashMap<>();
        for (String pkg : allowList) {
            if (pkg == null || pkg.isEmpty()) {
                continue;
            }
            for (int userId : userIds) {
                int uid = getPackageUidForUser(ctx, pkg, userId);
                if (uid >= 0) {
                    appIdSet.add(extractAppId(uid));
                    pkgsByUser.computeIfAbsent(userId, k -> new LinkedHashSet<>()).add(pkg);
                }
            }
        }
        Map<Integer, Set<String>> immutableByUser = new HashMap<>(pkgsByUser.size());
        for (Map.Entry<Integer, Set<String>> entry : pkgsByUser.entrySet()) {
            immutableByUser.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
        int[] appIds = new int[appIdSet.size()];
        int i = 0;
        for (Integer appId : appIdSet) {
            appIds[i++] = appId;
        }
        Arrays.sort(appIds);
        cachedAllowAppIds = appIds;
        cachedAllowAppIdSet = Collections.unmodifiableSet(appIdSet);
        cachedAllowPkgsByUser = Collections.unmodifiableMap(immutableByUser);
        printLog("DozeStandbyFix updated appIds count=" + appIds.length + " users=" + immutableByUser.keySet());
    }

    private static void resolveUserApis() {
        if (userApiResolved) {
            return;
        }
        synchronized (DozeStandbyFix.class) {
            if (userApiResolved) {
                return;
            }
            try {
                Method m = UserManager.class.getMethod("getUserHandles", boolean.class);
                m.setAccessible(true);
                getUserHandlesMethod = m;
            } catch (Throwable ignored) {
                getUserHandlesMethod = null;
            }
            try {
                Method m = UserHandle.class.getMethod("getIdentifier");
                m.setAccessible(true);
                getIdentifierMethod = m;
            } catch (Throwable ignored) {
                getIdentifierMethod = null;
            }
            try {
                Method m = UserHandle.class.getMethod("getAppId", int.class);
                m.setAccessible(true);
                getAppIdMethod = m;
            } catch (Throwable ignored) {
                getAppIdMethod = null;
            }
            userApiResolved = true;
        }
    }

    private static List<Integer> queryUserIds(Context ctx) {
        resolveUserApis();
        List<Integer> result = new ArrayList<>();
        if (getUserHandlesMethod != null && getIdentifierMethod != null) {
            try {
                UserManager um = ctx.getSystemService(UserManager.class);
                if (um != null) {
                    Object handlesObj = getUserHandlesMethod.invoke(um, Boolean.TRUE);
                    if (handlesObj instanceof List) {
                        for (Object handle : (List<?>) handlesObj) {
                            if (handle != null) {
                                Object idObj = getIdentifierMethod.invoke(handle);
                                if (idObj instanceof Integer && (Integer) idObj >= 0) {
                                    result.add((Integer) idObj);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (result.isEmpty()) {
            result.add(0);
        }
        return result;
    }

    private static int extractAppId(int uid) {
        resolveUserApis();
        if (getAppIdMethod != null) {
            try {
                Object res = getAppIdMethod.invoke(null, uid);
                if (res instanceof Integer) {
                    return (Integer) res;
                }
            } catch (Throwable ignored) {
            }
        }
        return uid % PER_USER_RANGE;
    }

    private void hookAppStandbyController() {
        Class<?> clazz = XposedHelpers.findClassIfExists("com.android.server.usage.AppStandbyController", classLoader);
        if (clazz == null) {
            printLog("DozeStandbyFix: AppStandbyController absent; skipped");
            return;
        }

        // setAppStandbyBucket(String packageName, int userId, int newBucket, int reason, long elapsedRealtime, boolean resetTimeout)
        tryHookExact(clazz, "setAppStandbyBucket",
                new Class<?>[]{String.class, int.class, int.class, int.class, long.class, boolean.class},
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isEnabled() || param.args == null || param.args.length < 3) {
                            return;
                        }
                        if (!(param.args[0] instanceof String) || !(param.args[2] instanceof Integer)) {
                            return;
                        }
                        String pkg = (String) param.args[0];
                        int newBucket = (Integer) param.args[2];
                        if (newBucket > 10 && targetIsAllow(pkg)) {
                            param.args[2] = FcmLogic.clampStandbyBucket(newBucket);
                        }
                    }
                });

        tryHookExact(clazz, "getAppStandbyBucket",
                new Class<?>[]{String.class, int.class, long.class, boolean.class},
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.hasThrowable() || !isEnabled() || param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                            return;
                        }
                        Object res = param.getResult();
                        if (res instanceof Integer && (Integer) res > 10 && targetIsAllow((String) param.args[0])) {
                            param.setResult(FcmLogic.clampStandbyBucket((Integer) res));
                        }
                    }
                });

        XC_MethodHook skipRestrictHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!isEnabled() || param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                    return;
                }
                if (targetIsAllow((String) param.args[0])) {
                    param.setResult(null);
                }
            }
        };
        tryHookExact(clazz, "restrictApp", new Class<?>[]{String.class, int.class, int.class}, skipRestrictHook);
        tryHookExact(clazz, "restrictApp", new Class<?>[]{String.class, int.class, int.class, int.class}, skipRestrictHook);

        XC_MethodHook notIdleHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!isEnabled() || param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                    return;
                }
                if (targetIsAllow((String) param.args[0])) {
                    param.setResult(false);
                }
            }
        };
        tryHookExact(clazz, "isAppIdleFiltered", new Class<?>[]{String.class, int.class, long.class, boolean.class}, notIdleHook);
        tryHookExact(clazz, "isAppIdleFiltered", new Class<?>[]{String.class, int.class, int.class, long.class}, notIdleHook);
    }

    private void hookDeviceIdleController() {
        Class<?> clazz = XposedHelpers.findClassIfExists("com.android.server.DeviceIdleController", classLoader);
        if (clazz == null) {
            printLog("DozeStandbyFix: DeviceIdleController absent; skipped");
            return;
        }

        XC_MethodHook pkgWhitelistHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!isEnabled() || param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                    return;
                }
                if (targetIsAllow((String) param.args[0])) {
                    param.setResult(true);
                }
            }
        };
        tryHookExact(clazz, "isPowerSaveWhitelistAppInternal", new Class<?>[]{String.class}, pkgWhitelistHook);
        tryHookExact(clazz, "isPowerSaveWhitelistExceptIdleAppInternal", new Class<?>[]{String.class}, pkgWhitelistHook);
        tryHookExact(clazz, "getPowerSaveWhitelistAppInternal", new Class<?>[]{String.class}, pkgWhitelistHook);
        tryHookExact(clazz, "getPowerSaveWhitelistExceptIdleInternal", new Class<?>[]{String.class}, pkgWhitelistHook);

        tryHookExact(clazz, "isAppOnWhitelistInternal", new Class<?>[]{int.class}, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!isEnabled() || param.args == null || param.args.length < 1 || !(param.args[0] instanceof Integer)) {
                    return;
                }
                Set<Integer> appIds = cachedAllowAppIdSet;
                if (!appIds.isEmpty() && appIds.contains((Integer) param.args[0])) {
                    param.setResult(true);
                }
            }
        });

        XC_MethodHook mergeStringsUncheckedHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !isEnabled()) {
                    return;
                }
                Set<String> snapshot = getAllowListSnapshot();
                if (snapshot.isEmpty()) {
                    return;
                }
                Object res = param.getResult();
                String[] existing = res instanceof String[] ? (String[]) res : null;
                String[] merged = FcmLogic.mergeUniqueStrings(existing, snapshot);
                if (merged != existing) {
                    param.setResult(merged);
                }
            }
        };
        // getFullPowerWhitelistInternal(callingUid, callingUserId) delegates to Unchecked and applies filterAppAccess.
        tryHookExact(clazz, "getFullPowerWhitelistInternalUnchecked", new Class<?>[]{}, mergeStringsUncheckedHook);
        // getFullPowerWhitelistExceptIdleInternal(callingUid, callingUserId) reads maps directly; use precomputed per-user map.
        tryHookExact(clazz, "getFullPowerWhitelistExceptIdleInternal", new Class<?>[]{int.class, int.class}, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !isEnabled()) {
                    return;
                }
                int callingUserId = (param.args != null && param.args.length >= 2 && param.args[1] instanceof Integer)
                        ? (Integer) param.args[1] : 0;
                Set<String> installed = FcmLogic.resolvePackagesForUser(cachedAllowPkgsByUser, callingUserId);
                if (installed.isEmpty()) {
                    return;
                }
                Object res = param.getResult();
                String[] existing = res instanceof String[] ? (String[]) res : null;
                String[] merged = FcmLogic.mergeUniqueStrings(existing, installed);
                if (merged != existing) {
                    param.setResult(merged);
                }
            }
        });

        XC_MethodHook mergeAppIdsHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !isEnabled()) {
                    return;
                }
                int[] additions = cachedAllowAppIds;
                if (additions.length == 0) {
                    return;
                }
                Object res = param.getResult();
                int[] existing = res instanceof int[] ? (int[]) res : null;
                int[] merged = FcmLogic.mergeUniqueInts(existing, additions);
                if (merged != existing) {
                    param.setResult(merged);
                }
            }
        };
        tryHookExact(clazz, "getAppIdWhitelistInternal", new Class<?>[]{}, mergeAppIdsHook);
        tryHookExact(clazz, "getAppIdWhitelistExceptIdleInternal", new Class<?>[]{}, mergeAppIdsHook);
        tryHookExact(clazz, "getAppIdUserWhitelistInternal", new Class<?>[]{}, mergeAppIdsHook);
        tryHookExact(clazz, "getPowerSaveWhitelistUserAppIds", new Class<?>[]{}, mergeAppIdsHook);
    }

    private void tryHookExact(Class<?> clazz, String methodName, Class<?>[] paramTypes, XC_MethodHook callback) {
        try {
            Method method = clazz.getDeclaredMethod(methodName, paramTypes);
            method.setAccessible(true);
            XposedBridge.hookMethod(method, callback);
            printLog("DozeStandbyFix hooked " + clazz.getSimpleName() + "." + methodName + "(" + paramTypes.length + ")");
        } catch (Throwable e) {
            printLog("DozeStandbyFix skip " + clazz.getSimpleName() + "." + methodName + "(" + paramTypes.length + "): " + e.getMessage());
        }
    }
}
