package com.kooritea.fcmfix.xposed;

import android.content.Context;

import com.kooritea.fcmfix.libxposed.XC_MethodHook;
import com.kooritea.fcmfix.libxposed.XposedHelpers;
import com.kooritea.fcmfix.util.XposedUtils;

import java.lang.reflect.Field;
import java.util.List;

public class PowerkeeperFix extends XposedModule {
    public PowerkeeperFix(ClassLoader classLoader) {
        super(classLoader);
        this.startHook();
    }

    protected void startHook() {
        hookMilletConfig();
        hookGmsControlSetting();
        hookMilletPolicy();
    }

    private void hookMilletConfig() {
        try {
            Class<?> milletConfig = XposedHelpers.findClassIfExists("com.miui.powerkeeper.millet.MilletConfig", classLoader);
            if (milletConfig == null) {
                printLog("PowerkeeperFix: MilletConfig absent on this PowerKeeper version; skipped");
                return;
            }
            XposedHelpers.setStaticBooleanField(milletConfig, "isGlobal", true);
            printLog("Set com.miui.powerkeeper.millet.MilletConfig.isGlobal to true");
        } catch (Throwable e) {
            printLog("PowerkeeperFix: MilletConfig hook skipped: " + e.getMessage());
        }
    }

    private void hookGmsControlSetting() {
        try {
            Class<?> misc = XposedHelpers.findClassIfExists("com.miui.powerkeeper.provider.SimpleSettings$Misc", classLoader);
            if (misc == null) {
                printLog("PowerkeeperFix: SimpleSettings$Misc absent on this PowerKeeper version; skipped");
                return;
            }
            printLog("start hook com.miui.powerkeeper.provider.SimpleSettings.Misc.getBoolean");
            XposedUtils.findAndHookMethod(misc, "getBoolean", 3, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam methodHookParam) {
                    if (methodHookParam.hasThrowable()) {
                        return;
                    }
                    if (methodHookParam.args != null && methodHookParam.args.length >= 2 && "gms_control".equals(methodHookParam.args[1])) {
                        printLog("Success: PowerKeeper GMS Limitation bypassed.", true);
                        methodHookParam.setResult(false);
                    }
                }
            });
        } catch (Throwable e) {
            printLog("PowerkeeperFix: SimpleSettings$Misc hook skipped: " + e.getMessage());
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void hookMilletPolicy() {
        try {
            Class<?> milletPolicy = XposedHelpers.findClassIfExists("com.miui.powerkeeper.millet.MilletPolicy", classLoader);
            if (milletPolicy == null) {
                printLog("PowerkeeperFix: MilletPolicy absent on this PowerKeeper version; skipped");
                return;
            }
            XC_MethodHook methodHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                    boolean hasBlackList = false;
                    boolean hasWhiteApps = false;
                    boolean hasDataWhiteList = false;

                    for (Field field : milletPolicy.getDeclaredFields()) {
                        String name = field.getName();
                        if ("mSystemBlackList".equals(name)) {
                            hasBlackList = true;
                        } else if ("whiteApps".equals(name)) {
                            hasWhiteApps = true;
                        } else if ("mDataWhiteList".equals(name)) {
                            hasDataWhiteList = true;
                        }
                    }

                    if (hasBlackList) {
                        List blackList = (List) XposedHelpers.getObjectField(methodHookParam.thisObject, "mSystemBlackList");
                        if (blackList != null) {
                            blackList.remove("com.google.android.gms");
                            XposedHelpers.setObjectField(methodHookParam.thisObject, "mSystemBlackList", blackList);
                            printLog("Success: MilletPolicy mSystemBlackList.");
                        }
                    }
                    if (hasWhiteApps) {
                        List whiteAppList = (List) XposedHelpers.getObjectField(methodHookParam.thisObject, "whiteApps");
                        if (whiteAppList != null) {
                            whiteAppList.remove("com.google.android.gms");
                            whiteAppList.remove("com.google.android.ext.services");
                            XposedHelpers.setObjectField(methodHookParam.thisObject, "whiteApps", whiteAppList);
                            printLog("Success: MilletPolicy whiteApps.");
                        }
                    }
                    if (hasDataWhiteList) {
                        List dataWhiteList = (List) XposedHelpers.getObjectField(methodHookParam.thisObject, "mDataWhiteList");
                        if (dataWhiteList != null) {
                            if (!dataWhiteList.contains("com.google.android.gms")) {
                                dataWhiteList.add("com.google.android.gms");
                            }
                            XposedHelpers.setObjectField(methodHookParam.thisObject, "mDataWhiteList", dataWhiteList);
                            printLog("Success: MilletPolicy mDataWhiteList.");
                        }
                    }
                }
            };
            printLog("start hook com.miui.powerkeeper.millet.MilletPolicy constructor");
            XposedHelpers.findAndHookConstructor(milletPolicy, Context.class, methodHook);
        } catch (Throwable e) {
            printLog("PowerkeeperFix: MilletPolicy hook skipped: " + e.getMessage());
        }
    }
}
