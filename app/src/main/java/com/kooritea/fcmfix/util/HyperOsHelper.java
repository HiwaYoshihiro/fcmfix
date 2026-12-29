package com.kooritea.fcmfix.util;

import android.content.Context;

import com.kooritea.fcmfix.libxposed.XposedBridge;
import com.kooritea.fcmfix.libxposed.XposedHelpers;
import com.kooritea.fcmfix.xposed.XposedModule;

import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

public final class HyperOsHelper {

    private static final String GREEZE_INTERNAL_CLASS = "com.miui.server.greeze.GreezeManagerInternal";
    private static final int CALLER_SYSTEM = 1000;
    private static final ConcurrentHashMap<String, Integer> cachedUids = new ConcurrentHashMap<>();

    private static volatile boolean resolved = false;
    private static volatile Method getInstanceMethod = null;
    private static volatile Method isUidFrozenMethod = null;
    private static volatile Method thawUidMethod = null;

    private HyperOsHelper() {
    }

    private static void ensureResolved(ClassLoader classLoader) {
        if (resolved) {
            return;
        }
        synchronized (HyperOsHelper.class) {
            if (resolved) {
                return;
            }
            try {
                Class<?> greezeClass = XposedHelpers.findClassIfExists(GREEZE_INTERNAL_CLASS, classLoader);
                if (greezeClass != null) {
                    Method getInstance = greezeClass.getMethod("getInstance");
                    Method isFrozen = greezeClass.getMethod("isUidFrozen", int.class);
                    Method thaw = greezeClass.getMethod("thawUid", int.class, int.class, String.class);
                    getInstance.setAccessible(true);
                    isFrozen.setAccessible(true);
                    thaw.setAccessible(true);
                    getInstanceMethod = getInstance;
                    isUidFrozenMethod = isFrozen;
                    thawUidMethod = thaw;
                    XposedBridge.log("[fcmfix] HyperOsHelper resolved GreezeManagerInternal");
                }
            } catch (Throwable e) {
                XposedBridge.log("[fcmfix] HyperOsHelper GreezeManagerInternal unavailable: " + e.getMessage());
            } finally {
                resolved = true;
            }
        }
    }

    public static boolean thawUidIfFrozen(ClassLoader classLoader, int uid, String reason) {
        if (uid < 10000) {
            return false;
        }
        ensureResolved(classLoader);
        Method getInstance = getInstanceMethod;
        Method isFrozen = isUidFrozenMethod;
        Method thaw = thawUidMethod;
        if (getInstance == null || isFrozen == null || thaw == null) {
            return false;
        }
        try {
            Object instance = getInstance.invoke(null);
            if (instance == null) {
                return false;
            }
            Object frozenObj = isFrozen.invoke(instance, uid);
            if (!(frozenObj instanceof Boolean) || !((Boolean) frozenObj)) {
                return false;
            }
            Object thawedObj = thaw.invoke(instance, uid, CALLER_SYSTEM, reason == null ? "fcmfix" : reason);
            boolean thawed = thawedObj instanceof Boolean && (Boolean) thawedObj;
            XposedBridge.log("[fcmfix] Greeze thaw uid=" + uid + " reason=" + reason + " ok=" + thawed);
            return thawed;
        } catch (Throwable e) {
            XposedBridge.log("[fcmfix] Greeze thaw error uid=" + uid + ": " + e.getMessage());
            return false;
        }
    }

    public static void clearUidCache() {
        cachedUids.clear();
    }

    public static boolean thawForPackage(ClassLoader classLoader, Context ctx, String pkg, int rawUserId, String reason) {
        if (ctx == null || pkg == null || pkg.isEmpty()) {
            return false;
        }
        int userId = FcmLogic.normalizeUserId(rawUserId);
        String key = FcmLogic.userPkgKey(userId, pkg);
        Integer cached = cachedUids.get(key);
        int uid;
        if (cached != null) {
            uid = cached;
        } else {
            uid = XposedModule.getPackageUidForUser(ctx, pkg, userId);
            if (uid >= 10000) {
                cachedUids.put(key, uid);
            }
        }
        return thawUidIfFrozen(classLoader, uid, reason);
    }
}
