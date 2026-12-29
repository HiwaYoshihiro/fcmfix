package com.kooritea.fcmfix.xposed;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserHandle;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.kooritea.fcmfix.libxposed.XC_MethodHook;
import com.kooritea.fcmfix.libxposed.XposedBridge;
import com.kooritea.fcmfix.libxposed.XposedHelpers;
import com.kooritea.fcmfix.util.FcmLogic;
import com.kooritea.fcmfix.util.HyperOsHelper;
import com.kooritea.fcmfix.util.IceboxUtils;
import com.kooritea.fcmfix.util.XposedUtils;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

public class BroadcastFix extends XposedModule {

    private static final String EXTRA_TEMP_ALLOWLIST_DURATION = "android:broadcast.temporaryAppAllowlistDuration";
    private static final int OP_POST_NOTIFICATION = 11;
    private static final int REASON_PUSH_MESSAGING = 102;
    private static final long TEMP_ALLOWLIST_DURATION_MS = 20_000L;
    private static final long TEMP_ALLOWLIST_COOLDOWN_MS = 5_000L;
    private static final ConcurrentHashMap<String, Long> recentTempAllowlistDispatches = new ConcurrentHashMap<>();

    private static volatile boolean tempAllowlistResolved = false;
    private static volatile Method createContextAsUserMethod = null;
    private static volatile Method userHandleOfMethod = null;
    private static volatile Method addToTempAllowListMethod = null;
    private static volatile Class<?> powerExemptionManagerClass = null;

    public BroadcastFix(ClassLoader classLoader) {
        super(classLoader);
        try {
            this.startHookBroadcastIntentLocked();
        } catch (Throwable e) {
            printLog("hook error broadcastIntentLocked:" + e.getMessage());
        }
    }

    protected void startHookBroadcastIntentLocked() {
        Method targetMethod = null;
        if (Build.VERSION.SDK_INT >= 35) {
            targetMethod = XposedUtils.tryFindMethodMostParam(classLoader, "com.android.server.am.BroadcastController", "broadcastIntentLocked");
        }
        if (targetMethod == null) {
            targetMethod = XposedUtils.tryFindMethodMostParam(classLoader, "com.android.server.am.ActivityManagerService", "broadcastIntentLocked");
        }
        if (targetMethod == null) {
            printLog("broadcastIntentLocked hook 位置查找失败，fcmfix将不会工作。");
            return;
        }
        Class<?>[] paramTypes = targetMethod.getParameterTypes();
        int[] indices = FcmLogic.resolveBroadcastParamIndices(paramTypes, Build.VERSION.SDK_INT);
        if (indices == null) {
            printLog("broadcastIntentLocked 签名不匹配，fcmfix将不会工作。params=" + Arrays.toString(paramTypes));
            return;
        }
        createBroadcastIntentLockedHooker(indices[0], indices[1], indices[2], indices[3], targetMethod);
    }

    protected void createBroadcastIntentLockedHooker(int intentIdx, int appOpIdx, int bOptionsIdx, int userIdIdx, Method method) {
        printLog("Android API: " + Build.VERSION.SDK_INT);
        printLog("hook target: " + method.getDeclaringClass().getName()
                + " paramCount=" + method.getParameterCount()
                + " intentIdx=" + intentIdx
                + " appOpIdx=" + appOpIdx
                + " bOptionsIdx=" + bOptionsIdx
                + " userIdIdx=" + userIdIdx);

        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                if (!isUserUnlockedSafe()) {
                    return;
                }
                if (methodHookParam.args == null || intentIdx >= methodHookParam.args.length || appOpIdx >= methodHookParam.args.length) {
                    return;
                }
                Object intentObj = methodHookParam.args[intentIdx];
                if (!(intentObj instanceof Intent)) {
                    return;
                }
                Intent intent = (Intent) intentObj;
                if (!isFCMIntent(intent)) {
                    return;
                }
                String target = extractTarget(intent);
                if (!targetIsAllow(target)) {
                    return;
                }

                // Do NOT skip when hyperos.fcmlive already set FLAG_INCLUDE_STOPPED_PACKAGES (0x20).
                boolean hadIncludeStopped = (intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) != 0;
                if (!hadIncludeStopped) {
                    intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                }

                Object appOpObj = methodHookParam.args[appOpIdx];
                if (appOpObj instanceof Integer && (Integer) appOpObj == -1) {
                    methodHookParam.args[appOpIdx] = OP_POST_NOTIFICATION;
                }

                int broadcastUserId = 0;
                if (userIdIdx >= 0 && userIdIdx < methodHookParam.args.length && methodHookParam.args[userIdIdx] instanceof Integer) {
                    broadcastUserId = FcmLogic.normalizeUserId((Integer) methodHookParam.args[userIdIdx]);
                }

                boolean hasTempAllowlist = false;
                if (bOptionsIdx >= 0 && bOptionsIdx < methodHookParam.args.length && methodHookParam.args[bOptionsIdx] instanceof Bundle) {
                    hasTempAllowlist = ((Bundle) methodHookParam.args[bOptionsIdx]).containsKey(EXTRA_TEMP_ALLOWLIST_DURATION);
                }
                final boolean needAllowlist = !hasTempAllowlist;
                final int targetUserId = broadcastUserId;
                final String targetPkg = target;
                markRecentFcmWake(targetPkg);
                // Never call DeviceIdleController / PackageManager / Greeze synchronously while holding AMS lock.
                runWakeAsync(() -> {
                    HyperOsHelper.thawForPackage(classLoader, context, targetPkg, targetUserId, "fcmfix");
                    if (needAllowlist) {
                        addTempAllowlistForUser(targetPkg, targetUserId);
                    }
                    OplusProxyFix.unfreeze(targetPkg);
                });

                String suffix = " [user=" + broadcastUserId + "]" + (hadIncludeStopped ? " [already 0x20]" : "");
                if (getBooleanConfig("includeIceBoxDisableApp", false) && !IceboxUtils.isAppEnabled(context, target)) {
                    printLog("Waiting for IceBox to activate the app: " + target + suffix, true);
                    methodHookParam.setResult(false);
                    new Thread(() -> {
                        IceboxUtils.activeApp(context, target);
                        for (int i1 = 0; i1 < 300; i1++) {
                            if (!IceboxUtils.isAppEnabled(context, target)) {
                                try {
                                    Thread.sleep(100);
                                } catch (Throwable e) {
                                    printLog("Send Forced Start Broadcast Error: " + target + " " + e.getMessage(), true);
                                }
                            } else {
                                break;
                            }
                        }
                        try {
                            if (IceboxUtils.isAppEnabled(context, target)) {
                                printLog("Send Forced Start Broadcast: " + target + suffix, true);
                            } else {
                                printLog("Waiting for IceBox to activate the app timed out: " + target, true);
                            }
                            XposedBridge.invokeOriginalMethod(methodHookParam.method, methodHookParam.thisObject, methodHookParam.args);
                        } catch (Throwable e) {
                            printLog("Send Forced Start Broadcast Error: " + target + " " + e.getMessage(), true);
                        }
                    }).start();
                } else {
                    printLog("Send Forced Start Broadcast: " + target + suffix, true);
                }
            }
        });
    }

    private static void addTempAllowlistForUser(String target, int userId) {
        Context baseCtx = context;
        if (baseCtx == null || Build.VERSION.SDK_INT < 31) {
            return;
        }
        if (!tempAllowlistResolved) {
            synchronized (BroadcastFix.class) {
                if (!tempAllowlistResolved) {
                    try {
                        Class<?> pemClass = Class.forName("android.os.PowerExemptionManager");
                        Method addMethod = pemClass.getMethod("addToTemporaryAllowList", String.class, int.class, String.class, long.class);
                        addMethod.setAccessible(true);
                        powerExemptionManagerClass = pemClass;
                        addToTempAllowListMethod = addMethod;
                    } catch (Throwable ignored) {
                        powerExemptionManagerClass = null;
                        addToTempAllowListMethod = null;
                    }
                    try {
                        Method createCtx = Context.class.getMethod("createContextAsUser", UserHandle.class, int.class);
                        createCtx.setAccessible(true);
                        Method ofMethod = UserHandle.class.getMethod("of", int.class);
                        ofMethod.setAccessible(true);
                        createContextAsUserMethod = createCtx;
                        userHandleOfMethod = ofMethod;
                    } catch (Throwable ignored) {
                        createContextAsUserMethod = null;
                        userHandleOfMethod = null;
                    }
                    tempAllowlistResolved = true;
                }
            }
        }
        String key = FcmLogic.userPkgKey(userId, target);
        long nowMs = SystemClock.elapsedRealtime();
        if (!FcmLogic.shouldDispatchCooldown(nowMs, recentTempAllowlistDispatches.get(key), TEMP_ALLOWLIST_COOLDOWN_MS)) {
            return;
        }
        Class<?> pemClass = powerExemptionManagerClass;
        Method addMethod = addToTempAllowListMethod;
        if (pemClass == null || addMethod == null) {
            return;
        }
        try {
            Context userCtx = baseCtx;
            if (userId > 0 && createContextAsUserMethod != null && userHandleOfMethod != null) {
                Object userHandle = userHandleOfMethod.invoke(null, userId);
                Object created = createContextAsUserMethod.invoke(baseCtx, userHandle, 0);
                if (created instanceof Context) {
                    userCtx = (Context) created;
                }
            }
            Object pem = userCtx.getSystemService(pemClass);
            if (pem != null) {
                addMethod.invoke(pem, target, REASON_PUSH_MESSAGING, "fcmfix", TEMP_ALLOWLIST_DURATION_MS);
                recentTempAllowlistDispatches.put(key, nowMs);
            }
        } catch (Throwable e) {
            printLog("addTempAllowlistForUser error pkg=" + target + " user=" + userId + ": " + e.getMessage());
        }
    }

    protected void startHookScheduleResultTo() {
        Method method = XposedUtils.findMethod(XposedHelpers.findClass("com.android.server.am.BroadcastQueueModernImpl", classLoader), "scheduleResultTo", 1);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                if (!isBootComplete) {
                    return;
                }
                if (methodHookParam.args[0] == null || XposedHelpers.getObjectField(methodHookParam.args[0], "resultTo") == null || XposedHelpers.getObjectField(methodHookParam.args[0], "intent") == null || XposedHelpers.getObjectField(methodHookParam.args[0], "resultCode") == null) {
                    return;
                }
                Intent intent = (Intent) XposedHelpers.getObjectField(methodHookParam.args[0], "intent");
                int resultCode = (int) XposedHelpers.getObjectField(methodHookParam.args[0], "resultCode");
                String packageName = extractTarget(intent);
                if (resultCode != -1 && getBooleanConfig("noResponseNotification", false) && targetIsAllow(packageName)) {
                    try {
                        Intent notifyIntent = context.getPackageManager().getLaunchIntentForPackage(packageName);
                        if (notifyIntent != null) {
                            notifyIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            PendingIntent pendingIntent = PendingIntent.getActivity(
                                    context, 0, notifyIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                            NotificationManagerCompat notificationManager = NotificationManagerCompat.from(context);
                            createFcmfixChannel(notificationManager);
                            NotificationCompat.Builder notification = new NotificationCompat.Builder(context, "fcmfix")
                                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                                    .setContentTitle("FCM Message")
                                    .setPriority(NotificationCompat.PRIORITY_DEFAULT);
                            Bitmap icon = getAppIcon(packageName);
                            if (icon != null) {
                                notification.setLargeIcon(icon);
                            }
                            notification.setContentIntent(pendingIntent).setAutoCancel(true);
                            notificationManager.notify((int) System.currentTimeMillis(), notification.build());
                        } else {
                            printLog("无法获取目标应用active: " + packageName, false);
                        }
                    } catch (Throwable e) {
                        printLog(e.getMessage(), false);
                    }
                }
            }
        });
    }

    private static Bitmap getAppIcon(String packageName) {
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo appInfo = pm.getApplicationInfo(packageName, 0);
            Drawable drawable = pm.getApplicationIcon(appInfo);
            if (drawable instanceof BitmapDrawable) {
                return ((BitmapDrawable) drawable).getBitmap();
            } else {
                Bitmap bitmap = Bitmap.createBitmap(
                        drawable.getIntrinsicWidth(),
                        drawable.getIntrinsicHeight(),
                        Bitmap.Config.ARGB_8888);
                drawable.setBounds(0, 0, bitmap.getWidth(), bitmap.getHeight());
                drawable.draw(new android.graphics.Canvas(bitmap));
                return bitmap;
            }
        } catch (Throwable e) {
            return null;
        }
    }
}
