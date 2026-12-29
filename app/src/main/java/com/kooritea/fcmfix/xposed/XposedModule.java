package com.kooritea.fcmfix.xposed;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.kooritea.fcmfix.libxposed.XC_MethodHook;
import com.kooritea.fcmfix.libxposed.XposedBridge;
import com.kooritea.fcmfix.libxposed.XposedHelpers;
import com.kooritea.fcmfix.util.FcmLogic;
import com.kooritea.fcmfix.util.HyperOsHelper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static android.content.Context.NOTIFICATION_SERVICE;

public abstract class XposedModule {
    private static volatile String selfPackageName = "UNKNOWN";

    protected final ClassLoader classLoader;
    public static volatile Set<String> allowList = Collections.emptySet();
    static final String TAG = "FcmFix";
    private static final ConcurrentHashMap<String, Object> config = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> recentFcmWakes = new ConcurrentHashMap<>();
    private static final long RECENT_WAKE_WINDOW_MS = 20_000L;
    private static final long CONFIG_RETRY_COOLDOWN_MS = 10_000L;
    private static final Object CONFIG_LOCK = new Object();
    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fcmfix-config");
        t.setDaemon(true);
        return t;
    });
    // Bounded single-thread executors keep DIC/PMS/Greeze/sendBroadcast off system_server locks (AMS).
    private static final ExecutorService WAKE_EXECUTOR = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(64),
            r -> {
                Thread t = new Thread(r, "fcmfix-wake");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.DiscardOldestPolicy()
    );
    private static final ExecutorService LOG_EXECUTOR = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(32),
            r -> {
                Thread t = new Thread(r, "fcmfix-log");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.DiscardOldestPolicy()
    );

    @SuppressLint("StaticFieldLeak")
    protected static volatile Context context = null;
    private static final CopyOnWriteArrayList<XposedModule> instances = new CopyOnWriteArrayList<>();
    private static volatile boolean isInitReceiver = false;
    public static volatile Boolean isBootComplete = false;
    private static volatile SharedPreferences cachedRemotePrefs = null;
    private static volatile long lastConfigLoadFailureMs = -1L;
    private static volatile boolean configLoadQueued = false;
    private static volatile boolean packageUidAsUserResolved = false;
    private static volatile Method getPackageUidAsUserMethod = null;
    private static volatile boolean userUnlockedCached = false;

    // Keep strong reference so SharedPreferences does not GC the listener.
    private static final SharedPreferences.OnSharedPreferenceChangeListener remotePrefsListener =
            (sharedPreferences, key) -> loadConfigAsync();

    protected XposedModule(final ClassLoader classLoader) {
        this.classLoader = classLoader;
        instances.add(this);
        if (instances.size() == 1) {
            initContext(classLoader);
        } else if (isUserUnlockedSafe()) {
            try {
                onCanReadConfig();
                onConfigUpdated(allowList);
            } catch (Throwable e) {
                printLog(e.getMessage());
            }
        }
    }

    public static void setSelfPackageName(String packageName) {
        selfPackageName = packageName;
    }

    protected static boolean isUserUnlockedSafe() {
        if (userUnlockedCached) {
            return true;
        }
        Context ctx = context;
        if (ctx == null) {
            return false;
        }
        try {
            UserManager um = ctx.getSystemService(UserManager.class);
            if (um != null && um.isUserUnlocked()) {
                userUnlockedCached = true;
                return true;
            }
            return false;
        } catch (Throwable e) {
            return false;
        }
    }

    protected static void runWakeAsync(Runnable task) {
        if (task == null) {
            return;
        }
        try {
            WAKE_EXECUTOR.execute(() -> {
                try {
                    task.run();
                } catch (Throwable e) {
                    XposedBridge.log("[fcmfix] [" + getSelfPackageName() + "]wake async error: " + e.getMessage());
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void runLogAsync(Runnable task) {
        if (task == null) {
            return;
        }
        try {
            LOG_EXECUTOR.execute(() -> {
                try {
                    task.run();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void initContext(final ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod("android.content.ContextWrapper", classLoader, "attachBaseContext", Context.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam methodHookParam) {
                if (context == null) {
                    context = (Context) methodHookParam.thisObject;
                    if (isUserUnlockedSafe()) {
                        callAllOnCanReadConfig();
                    } else {
                        IntentFilter userUnlockIntentFilter = new IntentFilter();
                        userUnlockIntentFilter.addAction(Intent.ACTION_USER_UNLOCKED);
                        context.registerReceiver(unlockBroadcastReceive, userUnlockIntentFilter);
                    }
                }
            }
        });
    }

    private static void callAllOnCanReadConfig() {
        initReceiver();
        loadConfigSync();
        if ("android".equals(getSelfPackageName())) {
            new Thread(() -> {
                try {
                    Thread.sleep(60000);
                    isBootComplete = true;
                    printLog("Boot Complete");
                } catch (Throwable e) {
                    printLog(e.getMessage());
                }
            }).start();
        } else {
            isBootComplete = true;
        }
        for (XposedModule instance : instances) {
            try {
                instance.onCanReadConfig();
            } catch (Throwable e) {
                printLog(e.getMessage());
            }
        }
    }

    protected void onCanReadConfig() throws Throwable {
    }

    protected void onConfigUpdated(Set<String> newAllowList) {
    }

    protected static void printLog(String text) {
        printLog(text, false);
    }

    protected static void printLog(String text, Boolean isDiagnosticsLog) {
        String safeText = text == null ? "null" : text;
        Log.d(TAG, safeText);
        if (isDiagnosticsLog && context != null) {
            final Context ctx = context;
            final String selfPkg = getSelfPackageName();
            runLogAsync(() -> {
                Intent log = new Intent("com.kooritea.fcmfix.log");
                log.putExtra("text", "[" + selfPkg + "]" + safeText);
                try {
                    ctx.sendBroadcast(log);
                } catch (Throwable e) {
                    XposedBridge.log("[fcmfix] [" + selfPkg + "]" + safeText);
                }
            });
        } else {
            XposedBridge.log("[fcmfix] [" + getSelfPackageName() + "]" + safeText);
        }
    }

    protected void checkUserDeviceUnlockAndUpdateConfig() {
        if (isUserUnlockedSafe()) {
            try {
                loadConfigSync();
            } catch (Throwable e) {
                printLog("更新配置文件失败: " + e.getMessage());
            }
        }
    }

    private static final BroadcastReceiver unlockBroadcastReceive = new BroadcastReceiver() {
        public void onReceive(Context _context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_USER_UNLOCKED.equals(action)) {
                try {
                    context.unregisterReceiver(unlockBroadcastReceive);
                } catch (Throwable ignored) {
                }
                callAllOnCanReadConfig();
            }
        }
    };

    protected static Set<String> getAllowListSnapshot() {
        Set<String> snapshot = allowList;
        return snapshot == null ? Collections.emptySet() : snapshot;
    }

    protected boolean targetIsAllow(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        if ("com.kooritea.fcmfix".equals(packageName)) {
            return true;
        }
        if (config.get("init") == null && isUserUnlockedSafe()) {
            scheduleConfigLoadIfDue();
        }
        return getAllowListSnapshot().contains(packageName);
    }

    protected boolean getBooleanConfig(String key, boolean defaultValue) {
        if (config.get("init") == null && isUserUnlockedSafe()) {
            scheduleConfigLoadIfDue();
        }
        if (config.get("init") == null) {
            return defaultValue;
        }
        Object value = config.get(key);
        return value instanceof Boolean ? (Boolean) value : defaultValue;
    }

    private static void scheduleConfigLoadIfDue() {
        if (FcmLogic.shouldRetryConfigLoad(SystemClock.elapsedRealtime(), lastConfigLoadFailureMs, CONFIG_RETRY_COOLDOWN_MS)) {
            loadConfigAsync();
        }
    }

    protected static void loadConfigAsync() {
        if (configLoadQueued) {
            return;
        }
        configLoadQueued = true;
        try {
            CONFIG_EXECUTOR.execute(() -> {
                try {
                    loadConfigSync();
                } finally {
                    configLoadQueued = false;
                }
            });
        } catch (Throwable e) {
            configLoadQueued = false;
        }
    }

    protected static void loadConfigSync() {
        Set<String> snapshot = null;
        synchronized (CONFIG_LOCK) {
            try {
                SharedPreferences remotePreferences = XposedBridge.getRemotePreferences("config");
                if (remotePreferences == null) {
                    throw new IllegalStateException("remotePreferences 不可用");
                }
                if (remotePreferences != cachedRemotePrefs) {
                    try {
                        remotePreferences.registerOnSharedPreferenceChangeListener(remotePrefsListener);
                    } catch (Throwable ignored) {
                    }
                    cachedRemotePrefs = remotePreferences;
                }
                Set<String> rawAllow = remotePreferences.getStringSet("allowList", Collections.emptySet());
                snapshot = rawAllow == null
                        ? Collections.emptySet()
                        : Collections.unmodifiableSet(new HashSet<>(rawAllow));
                allowList = snapshot;
                if ("android".equals(getSelfPackageName())) {
                    printLog("[Modern Xposed API]onUpdateConfig allowList size: " + snapshot.size());
                }
                config.put("disableAutoCleanNotification", remotePreferences.getBoolean("disableAutoCleanNotification", false));
                config.put("includeIceBoxDisableApp", remotePreferences.getBoolean("includeIceBoxDisableApp", false));
                config.put("noResponseNotification", remotePreferences.getBoolean("noResponseNotification", false));
                config.put("exemptFromDozeAndStandby", remotePreferences.getBoolean("exemptFromDozeAndStandby", true));
                config.put("init", true);
                lastConfigLoadFailureMs = -1L;
            } catch (Throwable e) {
                lastConfigLoadFailureMs = SystemClock.elapsedRealtime();
                printLog("通过现代Xposed API读取配置失败: " + e.getMessage());
                return;
            }
        }
        HyperOsHelper.clearUidCache();
        for (XposedModule instance : instances) {
            try {
                instance.onConfigUpdated(snapshot);
            } catch (Throwable e) {
                printLog("onConfigUpdated error: " + e.getMessage());
            }
        }
    }

    protected static void onUpdateConfig() {
        loadConfigAsync();
    }

    protected static void markRecentFcmWake(String packageName) {
        if (packageName != null && !packageName.isEmpty()) {
            recentFcmWakes.put(packageName, SystemClock.elapsedRealtime());
        }
    }

    protected static boolean isRecentFcmWake(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        Long lastWake = recentFcmWakes.get(packageName);
        if (lastWake == null) {
            return false;
        }
        boolean allowed = FcmLogic.shouldAllowRecentWake(SystemClock.elapsedRealtime(), lastWake, RECENT_WAKE_WINDOW_MS);
        if (!allowed) {
            recentFcmWakes.remove(packageName, lastWake);
        }
        return allowed;
    }

    public static int getPackageUidForUser(Context ctx, String pkg, int rawUserId) {
        if (ctx == null || pkg == null || pkg.isEmpty()) {
            return -1;
        }
        int userId = FcmLogic.normalizeUserId(rawUserId);
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) {
            return -1;
        }
        if (!packageUidAsUserResolved) {
            try {
                Method m = PackageManager.class.getMethod("getPackageUidAsUser", String.class, int.class);
                m.setAccessible(true);
                getPackageUidAsUserMethod = m;
            } catch (Throwable ignored) {
                getPackageUidAsUserMethod = null;
            }
            packageUidAsUserResolved = true;
        }
        Method m = getPackageUidAsUserMethod;
        if (m != null) {
            try {
                Object result = m.invoke(pm, pkg, userId);
                return result instanceof Integer ? (Integer) result : -1;
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof PackageManager.NameNotFoundException) {
                    return -1;
                }
            } catch (Throwable ignored) {
            }
        }
        if (userId == 0) {
            try {
                return pm.getPackageUid(pkg, 0);
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    private static void onUninstallFcmfix() {
        NotificationManager notificationManager = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
        if (notificationManager == null) {
            return;
        }
        NotificationChannel channel = notificationManager.getNotificationChannel("fcmfix");
        if (channel != null) {
            notificationManager.deleteNotificationChannel(channel.getId());
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private static synchronized void initReceiver() {
        if (!isInitReceiver && context != null) {
            isInitReceiver = true;

            IntentFilter updateConfigIntentFilter = new IntentFilter();
            updateConfigIntentFilter.addAction("com.kooritea.fcmfix.update.config");
            if (Build.VERSION.SDK_INT >= 34) {
                context.registerReceiver(new BroadcastReceiver() {
                    public void onReceive(Context context, Intent intent) {
                        if ("com.kooritea.fcmfix.update.config".equals(intent.getAction())) {
                            onUpdateConfig();
                        }
                    }
                }, updateConfigIntentFilter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(new BroadcastReceiver() {
                    public void onReceive(Context context, Intent intent) {
                        if ("com.kooritea.fcmfix.update.config".equals(intent.getAction())) {
                            onUpdateConfig();
                        }
                    }
                }, updateConfigIntentFilter);
            }

            IntentFilter unInstallIntentFilter = new IntentFilter();
            unInstallIntentFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            unInstallIntentFilter.addDataScheme("package");
            context.registerReceiver(new BroadcastReceiver() {
                public void onReceive(Context context, Intent intent) {
                    String action = intent.getAction();
                    String pkg = intent.getData() != null ? intent.getData().getSchemeSpecificPart() : null;
                    if (Intent.ACTION_PACKAGE_REMOVED.equals(action) && "com.kooritea.fcmfix".equals(pkg)) {
                        Bundle extras = intent.getExtras();
                        if (extras != null && extras.getBoolean(Intent.EXTRA_REPLACING, false)) {
                            return;
                        }
                        onUninstallFcmfix();
                        if ("android".equals(getSelfPackageName())) {
                            printLog("Fcmfix已卸载，重启后停止生效。");
                        }
                    }
                }
            }, unInstallIntentFilter);
        }
    }

    protected void sendNotification(String title) {
        sendNotification(title, null, null);
    }

    protected void sendNotification(String title, String content) {
        sendNotification(title, content, null);
    }

    @SuppressLint("MissingPermission")
    protected void sendNotification(String title, String content, PendingIntent pendingIntent) {
        printLog(title, false);
        title = "[fcmfix]" + title;
        NotificationManagerCompat notificationManager = NotificationManagerCompat.from(context);
        this.createFcmfixChannel(notificationManager);
        NotificationCompat.Builder notification = new NotificationCompat.Builder(context, "fcmfix")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(content)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        if (pendingIntent != null) {
            notification.setContentIntent(pendingIntent).setAutoCancel(true);
        }
        notificationManager.notify((int) System.currentTimeMillis(), notification.build());
    }

    protected void createFcmfixChannel(NotificationManagerCompat notificationManager) {
        if (notificationManager.getNotificationChannel("fcmfix") == null) {
            NotificationChannel channel = new NotificationChannel("fcmfix", "fcmfix", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("[xposed] fcmfix");
            notificationManager.createNotificationChannel(channel);
        }
    }

    protected boolean isFCMAction(String action) {
        return FcmLogic.isFCMAction(action);
    }

    protected boolean isFCMIntent(Intent intent) {
        return intent != null && isFCMAction(intent.getAction());
    }

    protected static String extractTarget(Intent intent) {
        if (intent == null) {
            return null;
        }
        String componentPkg = intent.getComponent() != null ? intent.getComponent().getPackageName() : null;
        return FcmLogic.extractTargetPackage(componentPkg, intent.getPackage());
    }

    protected static String getSelfPackageName() {
        return selfPackageName;
    }
}
