# fcmfix — Android 17 / HyperOS 4.0 Continuation & HyperOS FCM Live Companion Design

Date: 2026-12-26  
Repository: `HiwaYoshihiro/fcmfix` (base commit `e5ba88a`, `versionCode 53`)  
Target device verified: `Redmi/zorn` (`24117RK2CC`), Android `17` (SDK `37`), HyperOS `OS4.0.5.0.XOKCNXM`, KernelSU + Zygisk Next `1.5.3` + LSPosed `v2.2.2 (7982)`, `com.miui.powerkeeper` `4.2.00` (`minSdk=37`), `com.google.android.gms` `26.50.31`, Dual App user `999` (has `com.google.android.gms`, `com.google.android.gsf`, `com.whatsapp`), alongside `io.github.howard20181.hyperos.fcmlive` `v1.5.0`.

---

## 1. Intent & Why

Upstream `kooritea/fcmfix` has not been updated for Android 17 / HyperOS 4.0, leaving several hooks broken or outdated, and the phone currently suffers multi-minute push notification delays. Live diagnostics on `zorn` established three concrete root causes:

1. **GMS Doze deferral (`BLOCKED_BY_DOZE`)**: When the device enters Doze (`Client Entering doze`), `GcmService` held 7 `tw.nekomimi.nekogram` messages (`pri=REDUCED`) for 76–542s (9 minutes) until Doze exit. Messaging apps (`tw.nekomimi.nekogram`, `com.zing.zalo`, `com.facebook.orca`, `com.discord`, `com.instagram.android`) are absent from `deviceidle whitelist` and `MILLET_NO_RESTRICT_APP`, while `com.whatsapp` is whitelisted.
2. **Aggressive App Standby demotion & AutoStart denial**: `usagestats` shows apps repeatedly forced back to `standbyBucket=40` (`RARE`, `reason=f`) ~60s after activity; `tw.nekomimi.nekogram` and `com.discord` have `MIUIOP(10008): ignore`. Contextually, `PowerKeeper` keeps all 5 messaging apps on `miuiAuto` and they are absent from `MILLET_NO_RESTRICT_APP` (not modified by this change — handled dynamically at wake/standby boundaries instead, see Non-Goals).
3. **`fcmfix` incompatibilities on Android 17 / HyperOS 4.0 & overlap with `hyperos.fcmlive`**:
   - `PowerkeeperFix` throws an uncaught `NullPointerException` because `MilletConfig` and `MilletPolicy` were removed from `PowerKeeper 4.2.00`.
   - `SmartPowerService.shouldInterceptBroadcast` and `SmartPowerPolicyManager.shouldInterceptService` no longer exist in `miui-services.jar`.
   - `BroadcastFix` skips processing (`appOp=11`, unfreeze, IceBox, log) whenever `hyperos.fcmlive` already added `FLAG_INCLUDE_STOPPED_PACKAGES` (`0x20`) upstream in `ActivityManagerService.broadcastIntentWithFeature`.
   - `AutoStartFix.checkReceiverIfRestricted` returns `false` without calling `GreezeManagerInternal.thawUid` when the target UID is `FULLY_FROZEN` in Greeze (upstream Issue #241).
   - `AutoStartManagerServiceStubImpl.isAllowStartService` can NPE when `intent.getComponent() == null`, and both `checkApplicationAutoStart` and `isAllowStartService` bypass auto-start for non-FCM intents.
   - `XposedModule` reads `remotePreferences` asynchronously into an unsynchronized `HashMap`, risking missed early FCMs and data races; `BroadcastFix` waits 60s after unlock (`isBootComplete`).

The goal is a clean, reliable, minimal-overhead `fcmfix` update that fixes Android 17 / HyperOS 4.0 compatibility, runs cleanly beside `hyperos.fcmlive` without conflicting hooks, and dynamically reduces Doze/App Standby delays for allowlisted apps.

---

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- Keep `fcmfix` strictly faithful to the original project (same package name `com.kooritea.fcmfix`, class structure, UI layout, and behavior — only update for A17 / HyperOS 4.0 compatibility, `hyperos.fcmlive` coexistence, dynamic Doze/Standby exemption, and localization).
- Fix all broken/fragile hooks on Android 17 (SDK 37) and HyperOS `OS4.0.5.0.XOKCNXM` while keeping backward compatibility with older Android 10–16 / MIUI / ColorOS builds.
- Add English (default `values/`), Chinese (`values-zh/`), and Vietnamese (`values-vi/`) localization for `MainActivity` and `app_item.xml` using resource IDs for menu items instead of hardcoded title matching.
- Coexist cleanly with `io.github.howard20181.hyperos.fcmlive` `v1.5.0` (no duplicate hooks on GMS-limiting paths; composable behavior on `checkApplicationAutoStart` and `broadcastIntentLocked`).
- Unfreeze Greeze-frozen allowlisted apps (`GreezeManagerInternal.thawUid` / `GreezeManagerService.thawUidAsync`) on FCM broadcast delivery and `checkReceiverIfRestricted`, using the target broadcast's `userId` (supporting Dual App user `999`).
- Prevent allowlisted apps from being forced below `STANDBY_BUCKET_ACTIVE` (`10`) or treated as non-whitelisted by `DeviceIdleController` via **dynamic in-memory hooks** (behind a user-controllable toggle, default `true`), without mutating `/data/system/deviceidle.xml`.
- Make config loading thread-safe and immediate after unlock, with live updates via `OnSharedPreferenceChangeListener` + existing `com.kooritea.fcmfix.update.config` broadcast.
- Build, install via ADB, enable in LSPosed (`system`, `com.miui.powerkeeper`), and verify hooks, logcat, standby/whitelist state, and real `GcmService` behavior on `zorn`.

### Non-Goals
- No hooks inside `com.google.android.gms` (keep `scope.list` as `system` and `com.miui.powerkeeper`; `ReconnectManagerFix` stays dormant unless a user explicitly scopes GMS).
- Do not replicate or replace `hyperos.fcmlive`'s GMS keep-alive / network-limit hooks (`GreezeManagerService.isAllowBroadcast`, `deferBroadcastForMiui`, `triggerGMSLimitAction`, `updateGmsNetStatus`, `AurogonImmobulusMode`, `DomesticPolicyManager`, `InternationalPolicyManager`, `ListAppsManager`, `ProcessPolicy`, `ProcessManagerService.isForceStopEnable`, `AwareResourceControl`, `ActivityManagerService.broadcastIntentWithFeature`, PowerKeeper `GmsObserver`, `GlobalFeatureConfigureHelper`).
- Do not rewrite the UI framework or redesign `MainActivity` beyond adding the new preference toggle and keeping existing controls intact.
- Do not modify system partitions, persistently mutate `/data/system/deviceidle.xml`, or alter `MILLET_NO_RESTRICT_APP` / PowerKeeper `miuiAuto` per-app database entries (intentionally deferred unless live testing on `zorn` proves `thawUid` + `DozeStandbyFix` insufficient).

### Anti-Goals (failures even if code compiles)
- Leaving persistent garbage in `/data/system/deviceidle.xml` if `fcmfix` is uninstalled or an app is unchecked.
- Bypassing AutoStart for *all* non-FCM background traffic of allowlisted apps continuously (hurting battery).
- Double-hooking or conflicting with `hyperos.fcmlive` in a way that breaks either module depending on LSPosed load order.
- Crashing `system_server` or `com.miui.powerkeeper` when an OEM class/method is absent (every hook must fail gracefully and log cleanly).
- Claiming `pri=REDUCED` / `BLOCKED_BY_DOZE` is completely cured before verifying against live `GcmService` output on the device.

---

## 3. Constraints

- **Platform & APIs**: Existing Gradle setup (`AGP 8.13.0`, Java 17 source/target, `io.github.libxposed:api:101.0.1`, `interface:101.0.0`, `service:101.0.0`). Local machine has OpenJDK 21, Android SDK platforms 34–37.2, build-tools 34–37.0. `compileSdkVersion` stays `36` (or `37` if needed — not required since all A17 server classes are accessed via reflection).
- **LSPosed**: `v2.2.2 (7982)` on Android 17 supports libxposed API 101 and `exceptionMode=protective`, `staticScope=false`. Keep `scope.list` as `system` and `com.miui.powerkeeper`.
- **Module coexistence with `hyperos.fcmlive` v1.5.0**:
  - `fcmlive` hooks `ActivityManagerService.broadcastIntentWithFeature` (`com.google.android.gms` + `com.google.android.c2dm.intent.RECEIVE` only) and calls `PowerExemptionManager.addToTemporaryAllowList(pkg, 102, "GOOGLE_C2DM", 20000L)` + `intent.addFlags(FLAG_INCLUDE_STOPPED_PACKAGES)`.
  - `fcmlive` hooks `BroadcastQueueModernStubImpl.checkApplicationAutoStart` (`com.google.android.gms` + `com.google.android.c2dm.intent.RECEIVE` only) and returns `true` on match, otherwise calls `chain.proceed()`.
  - `fcmfix` must handle `*.android.c2dm.intent.RECEIVE` (including microG `app.revanced.android.gms`), `com.google.firebase.MESSAGING_EVENT`, `com.google.firebase.INSTANCE_ID_EVENT`, explicit `component` targets, and Dual App user `999`.
- **Dual App user `999`**: `system_server` (`android`) is a single system-wide process serving both User `0` and User `999`, so `fcmfix` only needs to be installed and enabled in LSPosed under **User `0`** (scoped to `system` and `com.miui.powerkeeper`). Cloning/installing `fcmfix` into User `999` is **not** required unless hooking a per-user app process (such as `com.google.android.gms`), which this design does not do.
- **Device environment**: `adb shell` runs as `uid=0(root)` (`u:r:ksu:s0`). Do not push to GitHub without user asking; keep device test changes documented and reversible.

---

## 4. Approaches Considered

| Approach | Description | Trade-offs | Decision |
| --- | --- | --- | --- |
| **A. Dynamic in-memory hooks (chosen)** | Fix all A17/HyperOS 4.0 hooks, add Greeze `thawUid`, add `DozeStandbyFix` hooking `AppStandbyController` + `DeviceIdleController` (both package-name and `appId` whitelist APIs) using an in-memory `allowList` / `appId` snapshot. | Zero mutation of `/data/system/deviceidle.xml`; instant revert when unchecking apps or uninstalling. Slightly more hooks in `DeviceIdleController` to keep `appId` arrays consistent; must verify empirically whether GMS honors hooked whitelist for `pri=REDUCED`. | **Selected by user** |
| **B. Persisted `deviceidle.xml` mutation** | Call `DeviceIdleController.addPowerSaveWhitelistAppsInternal` to write allowlisted apps into `deviceidle.xml`, plus hook `AppStandbyController`. | Fewer `DeviceIdleController` hooks and identical to manual whitelist, but risks leaving stale entries in `deviceidle.xml` if `fcmfix` is uninstalled or crashes mid-sync. | Rejected |
| **C. Hybrid + drop `PowerkeeperFix`** | Write `deviceidle.xml` with cleanup on uncheck and delete `PowerkeeperFix` entirely. | Slightly less code, but retains stale-XML risk on abrupt removal and drops `SimpleSettings$Misc` compatibility on older MIUI/HyperOS builds. | Rejected |

---

## 5. Detailed Design (Approach A)

### 5.1 Verified Target Signatures (`OS4.0.5.0.XOKCNXM`, SDK 37)

| Class (JAR/APK) | Method | Parameter Indices / Notes |
| --- | --- | --- |
| `com.android.server.am.BroadcastController` (`services.jar`) | `broadcastIntentLocked` (25 params) | `3`: `Intent intent`, `13`: `int appOp`, `14`: `Bundle bOptions`, `21`: `int userId` |
| `com.android.server.am.BroadcastQueueModernStubImpl` (`miui-services.jar`) | `checkApplicationAutoStart(BroadcastQueue, BroadcastRecord, ResolveInfo)Z` | `1`: `BroadcastRecord` (`intent`, `callerPackage`), `2`: `ResolveInfo` |
| `com.android.server.am.BroadcastQueueModernStubImpl` (`miui-services.jar`) | `checkReceiverIfRestricted(BroadcastQueue, BroadcastRecord, ProcessRecord, boolean)Z` | `1`: `BroadcastRecord`, `2`: `ProcessRecord` (`uid`, `info.packageName`, `processName`) |
| `com.android.server.am.AutoStartManagerServiceStubImpl` (`miui-services.jar`) | `isAllowStartService(Context, Intent, int, int)Z` | 3-arg overload delegates to 4-arg; hook 4-arg only when present (fallback 3-arg) |
| `com.miui.server.greeze.GreezeManagerInternal` (`miui-services.jar`) | `getInstance()`, `isUidFrozen(int)Z`, `isUidFullyFrozen(int)Z`, `thawUid(int uid, int fromWho, String reason)Z` | `GreezeManagerService` also has `thawUidAsync(int uid, int caller, String reason)V` |
| `com.android.server.notification.NotificationManagerServiceImpl` (`miui-services.jar`) | `isDeniedLocalNotification(AppOpsManager, Notification, int, String)Z` | `3`: `String callingPkg` |
| `com.android.server.notification.NotificationManagerService` (`services.jar`) | `cancelAllNotificationsInt(int, int, String, String, int, int, int, int)V` | `2`: `String pkg`, `7`: `int reason` |
| `com.android.server.usage.AppStandbyController` (`services.jar`) | `setAppStandbyBucket(String, int, int, int, long, boolean)V` | `0`: `pkg`, `1`: `userId`, `2`: `newBucket` |
| `com.android.server.usage.AppStandbyController` (`services.jar`) | `getAppStandbyBucket(String, int, long, boolean)I` | `0`: `pkg`, `1`: `userId` |
| `com.android.server.usage.AppStandbyController` (`services.jar`) | `restrictApp(String, int, int)V` & `(String, int, int, int)V` | `0`: `pkg`, `1`: `userId` |
| `com.android.server.usage.AppStandbyController` (`services.jar`) | `isAppIdleFiltered(String, int, long, boolean)Z` & `(String, int, int, long)Z` | `0`: `pkg` |
| `com.android.server.DeviceIdleController` (`services.jar`) | `isPowerSaveWhitelistAppInternal(String)Z`, `isPowerSaveWhitelistExceptIdleAppInternal(String)Z`, `isAppOnWhitelistInternal(int)Z`, `getFullPowerWhitelistInternal(int, int)[String`, `getFullPowerWhitelistInternalUnchecked()[String`, `getFullPowerWhitelistExceptIdleInternal(int, int)[String`, `getAppIdWhitelistInternal()[I`, `getAppIdWhitelistExceptIdleInternal()[I`, `getAppIdUserWhitelistInternal()[I`, `getPowerSaveWhitelistUserAppIds()[I` | Also `getPowerSaveWhitelistAppInternal(String)Z` / `getPowerSaveWhitelistExceptIdleInternal(String)Z` exist (verify during implementation whether they delegate to `is*`) |
| `com.miui.powerkeeper.provider.SimpleSettings$Misc` (`PowerKeeper.apk`) | `getBoolean(Context, String, boolean)Z` | Exists in `4.2.00`; `MilletConfig` and `MilletPolicy` are absent |

### 5.2 Component Changes

1. **`XposedModule.java` (config sync, thread safety, FCM wake tracking)**
   - Replace unsynchronized `config` `HashMap` with `ConcurrentHashMap<String, Object>` and `allowList` with `private static volatile Set<String> allowList = Collections.emptySet()`.
   - When loading `remotePreferences`, copy `getStringSet("allowList", ...)` into an unmodifiable `HashSet` snapshot before assigning `allowList`, and read all boolean keys including new `exemptFromDozeAndStandby` (default `true`).
   - Add a `synchronized` config load helper (`loadConfigSync()`): trigger immediately in `callAllOnCanReadConfig()` (and synchronously on first lookup after unlock if not yet initialized), plus register a `SharedPreferences.OnSharedPreferenceChangeListener` (kept in a static field so it is not GC'd) alongside the existing `com.kooritea.fcmfix.update.config` broadcast receiver.
   - Add an `onConfigUpdated(Set<String> newAllowList)` hook callback so `DozeStandbyFix` can rebuild its cached `appId` set whenever config changes (in `android` process only).
   - Provide a thread-safe `markRecentFcmWake(String pkg)` / `isRecentFcmWake(String pkg)` helper (`ConcurrentHashMap<String, Long>`, 20s window) so `AutoStartFix.isAllowStartService` can permit follow-up service starts triggered right after an FCM broadcast without globally disabling AutoStart for all background services.
   - Resolve `target` package consistently: `intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage()`.
   - Add `resolveUserId(int rawUserId)` / `getPackageUidForUser(String pkg, int userId)` helper using `PackageManager.getPackageUidAsUser` (with safe fallback to `getPackageUid`) so Dual App user `999` is handled accurately.
   - Remove the unconditional 60s `isBootComplete` gate for core hooks (`BroadcastFix`, `AutoStartFix`, `MiuiLocalNotificationFix`, `DozeStandbyFix`); instead check `isUserUnlocked()` and config readiness safely (before unlock, `targetIsAllow` safely returns `false` and `DozeStandbyFix` uses empty allowlist without throwing or blocking boot). Keep `isBootComplete` (or `isUserUnlocked()`) for `KeepNotification` to avoid early-boot notification races.

2. **`HyperOsHelper.java` (new, in `com.kooritea.fcmfix.util`)**
   - Encapsulate HyperOS Greeze lookup & thaw so `BroadcastFix` and `AutoStartFix` share one clean, fail-safe implementation:
     - Lazily resolve `com.miui.server.greeze.GreezeManagerInternal` (`getInstance`, `isUidFrozen`, `thawUid`) — return gracefully if class/method is absent (non-HyperOS ROMs).
     - `thawUidIfFrozen(int uid, String reason)`: check `uid >= 10000`, query `isUidFrozen(uid)`, if true call `thawUid(uid, 1000, reason)` and log result. Wrap all reflection in `catch (Throwable)`.
   - Also keep `thawForPackage(Context ctx, String pkg, int userId, String reason)` resolving UID via `getPackageUidAsUser` (when `userId >= 0`, else user `0` and any known profile users if needed — or exact broadcast `userId`).

3. **`BroadcastFix.java`**
   - Resolve `broadcastIntentLocked` parameters safely:
     - Prefer `com.android.server.am.BroadcastController#broadcastIntentLocked` on SDK `>= 35`, fallback to `ActivityManagerService#broadcastIntentLocked`.
     - Verify expected param types dynamically (`intent` is `Intent.class`, `appOp` is `int.class`, `bOptions` is `Bundle.class`, `userId` is `int.class`): check known A17 `BroadcastController` indices (`3, 13, 14, 21`) and A10–A16 indices, and log exact resolved signature at startup. Abort hook cleanly (with clear error log) if types don't match rather than corrupting an unrelated `int` arg.
   - **Coexistence with `hyperos.fcmlive`**:
     - Do **not** gate the entire hook on `(intent.getFlags() & FLAG_INCLUDE_STOPPED_PACKAGES) == 0`. Gate on `isFCMIntent(intent)` and `targetIsAllow(target)` first!
     - If `FLAG_INCLUDE_STOPPED_PACKAGES` is not yet set, add it.
     - If `appOp == -1`, set it to `11` (`OP_POST_NOTIFICATION`).
     - Ensure `temporaryAppAllowlist` exists only when `bOptions` doesn't already carry `android:broadcast.temporaryAppAllowlistDuration` (so we don't overwrite `fcmlive` or GMS `high-prio FCM` options; for microG / `MESSAGING_EVENT` / missing options, add a 20s temporary allowlist for the broadcast's `userId` — e.g. `context.createContextAsUser(UserHandle.of(broadcastUserId), 0)` with `PowerExemptionManager.addToTemporaryAllowList(target, 102, "fcmfix", 20000L)`, falling back cleanly to user `0` when `broadcastUserId < 0` so Dual App user `999` is handled accurately).
     - Record `markRecentFcmWake(target)`.
     - Call `HyperOsHelper.thawForPackage(context, target, broadcastUserId, "fcmfix")` (plus `OplusProxyFix.unfreeze(target)` if present).
     - Keep IceBox wake-up logic working when `includeIceBoxDisableApp` is true. Note: avoid double-invoking when IceBox re-dispatches; log clearly whether `0x20` was already present (`[fcmlive/caller]`) or added by `fcmfix`.
   - Remove the dead commented-out `startHookScheduleResultTo` only? No — leave minimal diff; only touch what's needed (or leave commented block alone).

4. **`AutoStartFix.java`**
   - `BroadcastQueueModernStubImpl.checkApplicationAutoStart`:
     - Safely null-check `args[1]` (`BroadcastRecord`), `intent`, `args[2]` (`ResolveInfo`), `target`.
     - Narrow bypass to `isFCMIntent(intent) && targetIsAllow(target)`. Mark `markRecentFcmWake(target)`. Return `true`. Non-FCM intents fall through (`chain.proceed()`), keeping battery clean and composing seamlessly with `hyperos.fcmlive`.
   - `BroadcastQueueModernStubImpl.checkReceiverIfRestricted`:
     - Safely null-check `r`, `intent`, `app` (`ProcessRecord`).
     - When `isFCMIntent(intent) && targetIsAllow(target)`: call `HyperOsHelper.thawUidIfFrozen(appUid, "fcmfix")` (where `appUid` is read from `app.uid`), `markRecentFcmWake(target)`, and return `false`.
   - `AutoStartManagerServiceStubImpl.isAllowStartService`:
     - Prefer hooking the 4-arg overload `(Context, Intent, int, int)` when present; only fall back to the 3-arg overload if 4-arg is missing (avoiding double hook invocation).
     - Fix NPE: null-check `intent`; extract `target` safely via `component != null ? component.getPackageName() : intent.getPackage()`.
     - Allow when `targetIsAllow(target)` AND (`isFCMIntent(intent)` OR `isRecentFcmWake(target)`).
   - `SmartPowerService.shouldInterceptBroadcast` and `SmartPowerPolicyManager.shouldInterceptService`:
     - Check class and method existence cleanly (`tryFindMethod` / `findClassIfExists`) before hooking; log a single informational line (`absent on HyperOS 4.0; skipped`) instead of noisy errors.
   - Keep legacy MIUI 12/13 and ColorOS `OplusAppStartupManager` hooks guarded cleanly.

5. **`DozeStandbyFix.java` (new, in `com.kooritea.fcmfix.xposed`)**
   - Enabled only when `getBooleanConfig("exemptFromDozeAndStandby", true)` is `true` and `context != null`.
   - Maintains a `private static volatile int[] cachedAllowAppIds = new int[0]` and `private static volatile Set<Integer> cachedAllowAppIdSet = Collections.emptySet()`, rebuilt whenever `onConfigUpdated(Set<String> allowList)` fires (resolving `UserHandle.getAppId(uid)` for all existing users via `UserManager.getUserHandles(true)` + `PackageManager.getPackageUidAsUser` — fallback to user `0` — catching `NameNotFoundException` quietly).
   - **`AppStandbyController` hooks** (class `com.android.server.usage.AppStandbyController`):
     - `setAppStandbyBucket(String, int, int, int, long, boolean)`: if enabled, `targetIsAllow(pkg)`, and `newBucket > 10` (`STANDBY_BUCKET_ACTIVE`), clamp `args[2] = 10`.
     - `getAppStandbyBucket(String, int, long, boolean)`: in `afterHookedMethod`, if enabled, `targetIsAllow(pkg)`, and `(int) param.getResult() > 10`, set result to `10`.
     - `restrictApp(String, int, int)` and `restrictApp(String, int, int, int)`: if enabled and `targetIsAllow(pkg)`, return early (`param.setResult(null)`).
     - `isAppIdleFiltered` (both 4-arg overloads): in `beforeHookedMethod`, if enabled and `targetIsAllow(pkg)`, return `false`.
   - **`DeviceIdleController` hooks** (class `com.android.server.DeviceIdleController`):
     - Package-name checks: `isPowerSaveWhitelistAppInternal(String)`, `isPowerSaveWhitelistExceptIdleAppInternal(String)`, `getPowerSaveWhitelistAppInternal(String)`, `getPowerSaveWhitelistExceptIdleInternal(String)` -> return `true` when enabled and `targetIsAllow(pkg)`.
     - AppId check: `isAppOnWhitelistInternal(int)` -> return `true` when enabled and `cachedAllowAppIdSet.contains(appId)`.
     - String-array getters: `getFullPowerWhitelistInternal(int, int)`, `getFullPowerWhitelistInternalUnchecked()`, `getFullPowerWhitelistExceptIdleInternal(int, int)` -> in `afterHookedMethod`, merge any missing packages from `allowList` (only those actually installed for the requested userId when `userId` param exists, or `allowList` for unchecked). Guard against recursion/null.
     - Int-array getters: `getAppIdWhitelistInternal()`, `getAppIdWhitelistExceptIdleInternal()`, `getAppIdUserWhitelistInternal()`, `getPowerSaveWhitelistUserAppIds()` -> in `afterHookedMethod`, merge any missing `appId`s from `cachedAllowAppIds` (deduplicated).
     - **Important**: Does NOT write to `/data/system/deviceidle.xml`. Unchecking an app or uninstalling `fcmfix` immediately restores stock behavior.
     - Note: Check `deviceidle` hook performance — `isAppOnWhitelistInternal` and `isPowerSaveWhitelist*` are on hot paths; use `volatile Set` / `HashSet` O(1) lookup with zero allocations on miss/false, and avoid logging per-call (log only on config rebuild / startup!).
     - Also: when `exemptFromDozeAndStandby` is toggled **on** or apps are added, refresh `DeviceIdleController`'s listeners? Do not mutate internal `mPowerSaveWhitelist*` maps on disk; simply rebuild `cachedAllowAppIds`. (Optional: call `reportPowerSaveWhitelistChangedLocked`? Avoid holding internal locks blindly — builder may verify if needed; safer not to poke internal locked methods from arbitrary threads.)

6. **`PowerkeeperFix.java`**
   - Wrap each target hook (`MilletConfig`, `SimpleSettings$Misc`, `MilletPolicy`) in its own `try/catch (Throwable)` with null checks after `findClassIfExists`.
   - Fix the misleading catch message (`ProcessMemoryCleaner...`) to clear `PowerkeeperFix` logs.
   - Skip `MilletConfig` / `MilletPolicy` cleanly when absent on `PowerKeeper 4.2.00`.
   - Do **not** hook `GmsObserver` or `GlobalFeatureConfigureHelper` (owned by `hyperos.fcmlive`).

7. **`KeepNotification.java` & `MiuiLocalNotificationFix.java`**
   - Verified on A17 / HyperOS 4.0:
     - `KeepNotification`: `cancelAllNotificationsInt` (`8` params, `pkg=2`, `reason=7`). Add parameter type assertion (`params[2] == String.class && params[7] == int.class`) before hooking.
     - `MiuiLocalNotificationFix`: `isDeniedLocalNotification` (`4` params, `pkg=3`). Add parameter type assertion (`params[3] == String.class`) before hooking.

8. **`OplusProxyFix.java`**
   - Check `XposedHelpers.findClassIfExists("com.android.server.power.OplusProxyWakeLock", classLoader)` and `OplusProxyBroadcast` first; if neither exists (non-Oplus ROM such as HyperOS), return quietly after one short debug line instead of logging 5 stack errors on boot.

9. **`XposedMain.java`, `MainActivity.java`, `app_item.xml`, and Localization (`strings.xml`)**
   - `XposedMain.onSystemServerStarting`: register `new DozeStandbyFix(classLoader);` alongside existing modules.
   - `MainActivity`:
     - Keep the exact existing layout, list sorting, and behavior of original `fcmfix`.
     - Add menu item for `exemptFromDozeAndStandby` (default `true`, matching `XposedModule`), save it in `updateConfig()`, and load it in `loadConfigFromRemotePreferences()` / `ensureDefaultConfigValues()`.
     - Replace hardcoded Chinese strings in `MainActivity.java` and `app_item.xml` (`包含 FCM`) with `@string/...` resources, and switch menu item dispatch in `onCreateOptionsMenu`/`onPrepareOptionsMenu`/`onOptionsItemSelected` from `item.getTitle()` comparisons to stable integer menu item IDs (keeping all menu actions identical to original `fcmfix`).
     - Provide three complete translations:
       - `app/src/main/res/values/strings.xml` — English (default fallback)
       - `app/src/main/res/values-zh/strings.xml` — Simplified Chinese (matches original repo wording)
       - `app/src/main/res/values-vi/strings.xml` — Vietnamese

10. **`XposedBridge.java`**
    - Change `HOOKS` list from `ArrayList` to `CopyOnWriteArrayList` (prevent `ConcurrentModificationException` if hooks ever mutate concurrently).
    - **Check `invokeOriginalMethod`**: only used in IceBox retry path; verify `setType(Type.ORIGIN)` API matches `libxposed:api:101.0.1` cleanly.

---

## 6. Verification Plan (on `zorn`, Android 17 / HyperOS 4.0)

1. **Build**: `.\gradlew.bat assembleDebug` (verify zero compilation errors and valid APK).
2. **Install & LSPosed Activation**:
   - `com.kooritea.fcmfix` is currently **not installed** on `zorn`, so install the debug APK directly via `adb install` (no signature conflict and no existing `remotePreferences` to migrate; debug keystore is fine for local verification). Enable `com.kooritea.fcmfix` in LSPosed scoped to `system` and `com.miui.powerkeeper`, keeping `io.github.howard20181.hyperos.fcmlive` enabled.
   - Reboot (or soft reboot if supported; full reboot verifies clean `system_server` startup without bootloop/NPE).
3. **Hook & Coexistence Verification**:
   - Inspect `/data/adb/lspd/log/modules_*.log` and `logcat -s fcmfix FcmFix HyperGreeze`:
     - Confirm BOTH `io.github.howard20181.hyperos.fcmlive` and `com.kooritea.fcmfix` loaded with zero uncaught exceptions.
     - Confirm `BroadcastController.broadcastIntentLocked` resolved (`intent=3, appOp=13, bOptions=14, userId=21`).
     - Confirm `PowerkeeperFix` does NOT crash `com.miui.powerkeeper` and cleanly logs absent `MilletConfig`/`MilletPolicy`.
     - Confirm `DozeStandbyFix` hooked `AppStandbyController` and `DeviceIdleController`.
     - Confirm `AutoStartFix` hooked `checkApplicationAutoStart`, `checkReceiverIfRestricted`, and `isAllowStartService` (4-arg only).
     - Confirm `OplusProxyFix` skipped quietly on HyperOS.
4. **Functional & Anti-Delay Verification**:
   - Configure allowlist with user's messaging apps (`tw.nekomimi.nekogram`, `com.zing.zalo`, `com.facebook.orca`, `com.discord`, `com.whatsapp`) — verify `remotePreferences` syncs immediately in logs.
   - Check `am get-standby-bucket <pkg>` and test forcing `am set-standby-bucket <pkg> rare` -> confirm `DozeStandbyFix` keeps it at `10` (`ACTIVE`).
   - Check `PowerManager.isIgnoringBatteryOptimizations` / `dumpsys deviceidle` behavior (confirm `/data/system/deviceidle.xml` was **not** dirtied for newly allowlisted apps!).
   - Test force-stopped FCM delivery: force-stop a messaging app (e.g., `tw.nekomimi.nekogram` or `com.discord`), note `MIUIOP(10008): ignore` still denied at OS level, trigger/observe an incoming FCM broadcast, confirm `fcmfix` + `fcmlive` wake it without `Failed to broadcast to stopped app` or `AutoStart` rejection!
   - **Empirical Doze test**: inspect `dumpsys activity service com.google.android.gms/.gcm.GcmService` over real Doze (`dumpsys deviceidle force-idle` if appropriate, restoring `unforce` after!) to observe whether `pri=REDUCED` messages for allowlisted apps are delivered immediately instead of `BLOCKED_BY_DOZE`. Report findings honestly (whether GMS honors hooked whitelist for `pri=REDUCED`, or if any residual server/GMS-side deferral remains).

---

## 7. Left to the Builder

- Exact Gradle version bump (`versionCode` / `versionName`, e.g. `54` / `"a17-hyperos4-dev"` or leave `dev`).
- Exact helper method names, log message wording, and unit-testable pure helper extraction (e.g., param-index resolver, `isFCMAction` / target extractor).
- Whether `getFullPowerWhitelistInternal(int, int)` filters by `userId` via `PackageManager` or simply checks `isAppInstalledForUser`.
- Exact timing/method to handle `MainActivity` initial load when `XposedService` binds after 1s delay (avoid overwriting user toggles before bind completes).
- Whether to also adjust `MIUIOP(10008)` on `zorn` directly during testing (default: test *without* granting `MIUIOP(10008)` first to prove `fcmfix` truly bypasses it!).
