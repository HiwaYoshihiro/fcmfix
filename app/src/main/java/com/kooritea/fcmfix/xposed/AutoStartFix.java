package com.kooritea.fcmfix.xposed;

import android.content.Intent;

import com.kooritea.fcmfix.libxposed.XC_MethodHook;
import com.kooritea.fcmfix.libxposed.XposedBridge;
import com.kooritea.fcmfix.libxposed.XposedHelpers;
import com.kooritea.fcmfix.util.HyperOsHelper;
import com.kooritea.fcmfix.util.XposedUtils;

import java.lang.reflect.Method;

public class AutoStartFix extends XposedModule {

    public AutoStartFix(ClassLoader classLoader) {
        super(classLoader);
        try {
            this.startHook();
            this.startHookRemovePowerPolicy();
        } catch (Throwable e) {
            printLog("hook error AutoStartFix:" + e.getMessage());
        }
    }

    protected void startHook() {
        hookMiui12AutoStart();
        hookMiui13AutoStart();
        hookHyperOsBroadcastQueue();
        hookAutoStartManagerService();
        hookSmartPowerBroadcast();
        hookOplusAppStartup();
    }

    private void hookMiui12AutoStart() {
        try {
            Class<?> BroadcastQueueInjector = XposedHelpers.findClassIfExists("com.android.server.am.BroadcastQueueInjector", classLoader);
            if (BroadcastQueueInjector == null) {
                return;
            }
            Method method = XposedUtils.tryFindMethodMostParam(BroadcastQueueInjector, "checkApplicationAutoStart");
            if (method == null) {
                return;
            }
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                    if (methodHookParam.args == null || methodHookParam.args.length < 3 || methodHookParam.args[2] == null) {
                        return;
                    }
                    Object intentObj = XposedHelpers.getObjectField(methodHookParam.args[2], "intent");
                    if (!(intentObj instanceof Intent)) {
                        return;
                    }
                    Intent intent = (Intent) intentObj;
                    if (isFCMIntent(intent)) {
                        String target = extractTarget(intent);
                        if (targetIsAllow(target)) {
                            XposedHelpers.callStaticMethod(BroadcastQueueInjector, "checkAbnormalBroadcastInQueueLocked", methodHookParam.args[1], methodHookParam.args[0]);
                            markRecentFcmWake(target);
                            printLog("Allow Auto Start: " + target, true);
                            methodHookParam.setResult(true);
                        }
                    }
                }
            });
        } catch (Throwable e) {
            printLog("BroadcastQueueInjector.checkApplicationAutoStart absent; skipped");
        }
    }

    private void hookMiui13AutoStart() {
        try {
            Class<?> BroadcastQueueImpl = XposedHelpers.findClassIfExists("com.android.server.am.BroadcastQueueImpl", classLoader);
            if (BroadcastQueueImpl == null) {
                return;
            }
            Method method = XposedUtils.tryFindMethodMostParam(BroadcastQueueImpl, "checkApplicationAutoStart");
            if (method == null) {
                return;
            }
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                    if (methodHookParam.args == null || methodHookParam.args.length < 2 || methodHookParam.args[1] == null) {
                        return;
                    }
                    Object intentObj = XposedHelpers.getObjectField(methodHookParam.args[1], "intent");
                    if (!(intentObj instanceof Intent)) {
                        return;
                    }
                    Intent intent = (Intent) intentObj;
                    if (isFCMIntent(intent)) {
                        String target = extractTarget(intent);
                        if (targetIsAllow(target)) {
                            XposedHelpers.callMethod(methodHookParam.thisObject, "checkAbnormalBroadcastInQueueLocked", methodHookParam.args[0]);
                            markRecentFcmWake(target);
                            printLog("Allow Auto Start: " + target, true);
                            methodHookParam.setResult(true);
                        }
                    }
                }
            });
        } catch (Throwable e) {
            printLog("BroadcastQueueImpl.checkApplicationAutoStart absent; skipped");
        }
    }

    private void hookHyperOsBroadcastQueue() {
        Class<?> stubImpl = XposedHelpers.findClassIfExists("com.android.server.am.BroadcastQueueModernStubImpl", classLoader);
        if (stubImpl == null) {
            printLog("BroadcastQueueModernStubImpl absent; skipped");
            return;
        }
        try {
            Method checkAutoStart = XposedUtils.tryFindMethodMostParam(stubImpl, "checkApplicationAutoStart");
            if (checkAutoStart != null) {
                printLog("start hook com.android.server.am.BroadcastQueueModernStubImpl.checkApplicationAutoStart");
                XposedBridge.hookMethod(checkAutoStart, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                        if (!isUserUnlockedSafe() || methodHookParam.args == null || methodHookParam.args.length < 3 || methodHookParam.args[1] == null) {
                            return;
                        }
                        Intent intent = getBroadcastRecordIntent(methodHookParam.args[1]);
                        if (!isFCMIntent(intent)) {
                            return;
                        }
                        String target = extractTarget(intent);
                        if (targetIsAllow(target)) {
                            markRecentFcmWake(target);
                            printLog("[" + intent.getAction() + "]checkApplicationAutoStart package_name: " + target, true);
                            methodHookParam.setResult(true);
                        }
                    }
                });
            }
        } catch (Throwable e) {
            printLog("hook error checkApplicationAutoStart: " + e.getMessage());
        }

        try {
            Method checkRestricted = XposedUtils.tryFindMethodMostParam(stubImpl, "checkReceiverIfRestricted");
            if (checkRestricted != null) {
                printLog("start hook com.android.server.am.BroadcastQueueModernStubImpl.checkReceiverIfRestricted");
                XposedBridge.hookMethod(checkRestricted, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                        if (!isUserUnlockedSafe() || methodHookParam.args == null || methodHookParam.args.length < 3 || methodHookParam.args[1] == null || methodHookParam.args[2] == null) {
                            return;
                        }
                        Intent intent = getBroadcastRecordIntent(methodHookParam.args[1]);
                        if (!isFCMIntent(intent)) {
                            return;
                        }
                        String target = extractTarget(intent);
                        if (targetIsAllow(target)) {
                            try {
                                Object uidObj = XposedHelpers.getObjectField(methodHookParam.args[2], "uid");
                                if (uidObj instanceof Integer) {
                                    final int targetUid = (Integer) uidObj;
                                    runWakeAsync(() -> HyperOsHelper.thawUidIfFrozen(classLoader, targetUid, "fcmfix"));
                                }
                            } catch (Throwable ignored) {
                            }
                            markRecentFcmWake(target);
                            printLog("BroadcastQueueModernStubImpl.checkReceiverIfRestricted package_name: " + target, true);
                            methodHookParam.setResult(false);
                        }
                    }
                });
            }
        } catch (Throwable e) {
            printLog("hook error checkReceiverIfRestricted: " + e.getMessage());
        }
    }

    private void hookAutoStartManagerService() {
        Class<?> autoStartClass = XposedHelpers.findClassIfExists("com.android.server.am.AutoStartManagerServiceStubImpl", classLoader);
        if (autoStartClass == null) {
            printLog("AutoStartManagerServiceStubImpl absent; skipped");
            return;
        }
        try {
            XC_MethodHook methodHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                    if (!isUserUnlockedSafe() || methodHookParam.args == null || methodHookParam.args.length < 2) {
                        return;
                    }
                    Object intentObj = methodHookParam.args[1];
                    if (!(intentObj instanceof Intent)) {
                        return;
                    }
                    Intent intent = (Intent) intentObj;
                    String target = extractTarget(intent);
                    if (targetIsAllow(target) && (isFCMIntent(intent) || isRecentFcmWake(target))) {
                        printLog("[" + intent.getAction() + "]AutoStartManagerServiceStubImpl.isAllowStartService package_name: " + target, true);
                        methodHookParam.setResult(true);
                    }
                }
            };

            // 3-arg overload delegates to 4-arg on HyperOS 4.0; hook 4-arg only when present.
            XC_MethodHook.Unhook unhook4 = XposedUtils.tryFindAndHookMethod(autoStartClass, "isAllowStartService", 4, methodHook);
            if (unhook4 != null) {
                printLog("start hook AutoStartManagerServiceStubImpl.isAllowStartService(4)");
            } else {
                XC_MethodHook.Unhook unhook3 = XposedUtils.tryFindAndHookMethod(autoStartClass, "isAllowStartService", 3, methodHook);
                if (unhook3 != null) {
                    printLog("start hook AutoStartManagerServiceStubImpl.isAllowStartService(3)");
                } else {
                    printLog("AutoStartManagerServiceStubImpl.isAllowStartService absent; skipped");
                }
            }
        } catch (Throwable e) {
            printLog("hook error isAllowStartService: " + e.getMessage());
        }
    }

    private void hookSmartPowerBroadcast() {
        Class<?> smartPowerClass = XposedHelpers.findClassIfExists("com.android.server.am.SmartPowerService", classLoader);
        if (smartPowerClass == null) {
            printLog("SmartPowerService absent on this ROM; skipped");
            return;
        }
        Method method = XposedUtils.tryFindMethodMostParam(smartPowerClass, "shouldInterceptBroadcast");
        if (method == null) {
            printLog("SmartPowerService.shouldInterceptBroadcast absent on this ROM; skipped");
            return;
        }
        printLog("start hook com.android.server.am.SmartPowerService.shouldInterceptBroadcast");
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                if (!isUserUnlockedSafe() || methodHookParam.args == null || methodHookParam.args.length < 2 || methodHookParam.args[1] == null) {
                    return;
                }
                Intent intent = getBroadcastRecordIntent(methodHookParam.args[1]);
                if (!isFCMIntent(intent)) {
                    return;
                }
                String target = extractTarget(intent);
                if (targetIsAllow(target)) {
                    markRecentFcmWake(target);
                    printLog("SmartPowerService.shouldInterceptBroadcast package_name: " + target, true);
                    methodHookParam.setResult(false);
                }
            }
        });
    }

    private void hookOplusAppStartup() {
        Class<?> oplusStartup = XposedHelpers.findClassIfExists("com.android.server.am.OplusAppStartupManager", classLoader);
        if (oplusStartup == null) {
            return;
        }
        try {
            Method method = XposedUtils.findMethod(oplusStartup, "shouldPreventSendReceiverReal", 4);
            if (method == null) {
                return;
            }
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                    if (!isUserUnlockedSafe() || methodHookParam.args == null || methodHookParam.args.length < 1 || methodHookParam.args[0] == null) {
                        return;
                    }
                    Intent intent = getBroadcastRecordIntent(methodHookParam.args[0]);
                    if (isFCMIntent(intent) && targetIsAllow(extractTarget(intent))) {
                        markRecentFcmWake(extractTarget(intent));
                        methodHookParam.setResult(false);
                    }
                }
            });
        } catch (Throwable e) {
            printLog("hook error OplusAppStartupManager.shouldPreventSendReceiverReal: " + e.getMessage());
        }
    }

    protected void startHookRemovePowerPolicy() {
        Class<?> policyClass = XposedHelpers.findClassIfExists("com.miui.server.smartpower.SmartPowerPolicyManager", classLoader);
        if (policyClass == null) {
            printLog("SmartPowerPolicyManager absent on this ROM; skipped");
            return;
        }
        Method method = XposedUtils.tryFindMethodMostParam(policyClass, "shouldInterceptService");
        if (method == null) {
            printLog("SmartPowerPolicyManager.shouldInterceptService absent on this ROM; skipped");
            return;
        }
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!isUserUnlockedSafe() || param.args == null || param.args.length < 1 || !(param.args[0] instanceof Intent)) {
                    return;
                }
                Intent intent = (Intent) param.args[0];
                if ("com.google.firebase.MESSAGING_EVENT".equals(intent.getAction())) {
                    String target = extractTarget(intent);
                    if (targetIsAllow(target)) {
                        printLog("Disable MIUI Intercept: " + target, true);
                        param.setResult(false);
                    }
                }
            }
        });
    }

    private static Intent getBroadcastRecordIntent(Object record) {
        try {
            Object intentObj = XposedHelpers.getObjectField(record, "intent");
            return intentObj instanceof Intent ? (Intent) intentObj : null;
        } catch (Throwable e) {
            return null;
        }
    }
}
