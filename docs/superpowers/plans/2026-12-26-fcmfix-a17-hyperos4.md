# fcmfix Android 17 / HyperOS 4.0 Continuation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Continue `HiwaYoshihiro/fcmfix` faithfully for Android 17 (SDK 37) and HyperOS `OS4.0.5.0.XOKCNXM`, coexisting cleanly with `io.github.howard20181.hyperos.fcmlive` v1.5.0, adding dynamic in-memory Doze/Standby exemption, Greeze `thawUid`, thread-safe remote config sync, and EN/ZH/VI localization — then build, install, and verify live on `zorn`.

**Architecture:** Keep `fcmfix`'s exact package (`com.kooritea.fcmfix`), class structure, UI layout, and `scope.list` (`system`, `com.miui.powerkeeper`). Extract pure parameter/action/merge logic into `FcmLogic` for fast JVM JUnit testing, add `HyperOsHelper` for safe Greeze thaw (with Dual App user `999` UID resolution), add `DozeStandbyFix` for dynamic in-memory `AppStandbyController` + `DeviceIdleController` hooks (zero `deviceidle.xml` mutation), fix every A17/HyperOS 4.0 hook and coexistence bug, and localize `MainActivity` + `app_item.xml` in English, Chinese, and Vietnamese using stable menu IDs.

**Tech Stack:** Java 17, Android Gradle Plugin 8.13.0, OpenJDK 21, Android SDK 36 (`compileSdkVersion 36`, `minSdkVersion 29`, `targetSdkVersion 34`), `io.github.libxposed:api:101.0.1` / `interface:101.0.0` / `service:101.0.0`, JUnit 4.13.2 (JVM unit tests), ADB root + LSPosed `v2.2.2 (7982)` on `zorn`.

**Spec:** `docs/superpowers/specs/2026-12-26-fcmfix-a17-hyperos4-design.md`

## Global Constraints

- Keep package name `com.kooritea.fcmfix`, `minSdkVersion 29`, `targetSdkVersion 34`, `compileSdkVersion 36`, `libxposed:api:101.0.1`, `scope.list` (`system`, `com.miui.powerkeeper`), and original UI layout/sorting faithfully unchanged.
- Do not hook `com.google.android.gms` or replicate `hyperos.fcmlive` v1.5.0 hooks (`GreezeManagerService.isAllowBroadcast`, `deferBroadcastForMiui`, `triggerGMSLimitAction`, `updateGmsNetStatus`, `AurogonImmobulusMode`, `DomesticPolicyManager`, `InternationalPolicyManager`, `ListAppsManager`, `ProcessPolicy`, `ProcessManagerService.isForceStopEnable`, `AwareResourceControl`, `ActivityManagerService.broadcastIntentWithFeature`, PowerKeeper `GmsObserver`, `GlobalFeatureConfigureHelper`).
- Do not persistently mutate `/data/system/deviceidle.xml`, `MILLET_NO_RESTRICT_APP`, or PowerKeeper `miuiAuto` DB entries.
- Only User `0` needs `fcmfix` installed and enabled in LSPosed; `system_server` hooks cover Dual App User `999` automatically.
- Every reflection hook must fail gracefully (`catch (Throwable)`), never crashing `system_server` or `com.miui.powerkeeper`.
- Three complete translations required: `res/values/strings.xml` (English default), `res/values-zh/strings.xml` (Simplified Chinese), `res/values-vi/strings.xml` (Vietnamese).
- Do not push to GitHub unless the user explicitly asks; keep `MIUIOP(10008)` untouched during initial live verification on `zorn`.

## Review Focus

1. **Null or empty `Intent`, `ComponentName`, `BroadcastRecord`, or `ProcessRecord` fields** in `broadcastIntentLocked`, `checkApplicationAutoStart`, `checkReceiverIfRestricted`, and `isAllowStartService` — must fall through safely without throwing NPE into `system_server`.
2. **Pre-unlock calls in `DeviceIdleController` / `AppStandbyController` / `BroadcastFix`** before `ACTION_USER_UNLOCKED` — `targetIsAllow` must return `false`, `DozeStandbyFix` must return original values untouched with empty `cachedAllowAppIds`, and no exception or deadlock may occur.
3. **`hyperos.fcmlive` already set `FLAG_INCLUDE_STOPPED_PACKAGES` (`0x20`) and `android:broadcast.temporaryAppAllowlistDuration` in `bOptions`** — `BroadcastFix` must still check `appOp == -1`, call `markRecentFcmWake`, and thaw Greeze, without overwriting existing `bOptions` temp-allowlist entries.
4. **Dual App User `999` broadcast (`userId=999`) or `UserHandle.USER_ALL` (`-1`) / negative `userId`** — UID lookup and 20s temp allowlist must target user `999` for User `999` broadcasts and safely fall back to user `0` when `userId < 0`.
5. **Recursive or null array returns in `DeviceIdleController` whitelist getters** (`getFullPowerWhitelistInternal*`, `getAppIdWhitelist*`) and duplicate entries — merging must tolerate `null`/empty inputs, preserve order, deduplicate cleanly, and never allocate on disabled/empty-allowlist hot paths.

---

### Task 1: Pure Logic Helpers (`FcmLogic`) & JVM Test Harness

**Files:**
- Modify: `app/build.gradle`
- Create: `app/src/main/java/com/kooritea/fcmfix/util/FcmLogic.java`
- Create: `app/src/test/java/com/kooritea/fcmfix/util/FcmLogicTest.java`

**Interfaces:**
- Produces:
  - `FcmLogic.isFCMAction(String action) -> boolean`
  - `FcmLogic.extractTargetPackage(String componentPkg, String intentPkg) -> String`
  - `FcmLogic.resolveBroadcastParamIndices(Class<?>[] paramTypes, int sdkInt) -> int[]` (`{intentIdx, appOpIdx, bOptionsIdx, userIdIdx}`, or `null` if types do not match; `bOptionsIdx`/`userIdIdx` may be `-1` on older A10–A14 signatures where unavailable)
  - `FcmLogic.isValidKeepNotificationSignature(Class<?>[] paramTypes, int pkgIdx, int reasonIdx) -> boolean`
  - `FcmLogic.isValidLocalNotificationSignature(Class<?>[] paramTypes, int pkgIdx) -> boolean`
  - `FcmLogic.mergeUniqueStrings(String[] existing, Collection<String> additions) -> String[]`
  - `FcmLogic.mergeUniqueInts(int[] existing, int[] additions) -> int[]`
  - `FcmLogic.shouldAllowRecentWake(long nowMs, Long lastWakeMs, long windowMs) -> boolean`
  - `FcmLogic.clampStandbyBucket(int bucket) -> int` (returns `10` if `bucket > 10`, else `bucket`)
  - `FcmLogic.normalizeUserId(int rawUserId) -> int` (returns `rawUserId >= 0 ? rawUserId : 0`)

- [ ] **Step 1: Add JUnit dependency and bump version in `app/build.gradle`**

Add `testImplementation 'junit:junit:4.13.2'` inside `dependencies { ... }`. Bump `versionCode 54` and `versionName "dev-a17"`. Leave `compileSdkVersion 36`, `minSdkVersion 29`, `targetSdkVersion 34`, and all other dependencies unchanged.

- [ ] **Step 2: Write failing unit tests in `app/src/test/java/com/kooritea/fcmfix/util/FcmLogicTest.java`**

Cover every helper and Review Focus edge cases:
- `isFCMAction`: matches `"com.google.android.c2dm.intent.RECEIVE"`, `"org.microg.gms.android.c2dm.intent.RECEIVE"`, `"com.google.firebase.MESSAGING_EVENT"`, `"com.google.firebase.INSTANCE_ID_EVENT"`; rejects `null`, `""`, `"android.intent.action.BOOT_COMPLETED"`.
- `extractTargetPackage`: prefers non-empty `componentPkg`, falls back to non-empty `intentPkg`, returns `null` when both are `null`/empty.
- `resolveBroadcastParamIndices`:
  - Exact A17 25-param `BroadcastController.broadcastIntentLocked` signature (`[Object, String, String, Intent, String, Object, Object, int, String, Bundle, String[], String[], String[], int, Bundle, boolean, boolean, int, int, int, int, int, Object, int[], Object]`) at SDK `37` -> `{3, 13, 14, 21}`.
  - Legacy 21-param `ActivityManagerService.broadcastIntentLocked` signature (no `ProcessRecord` at index 5; `intent=3`, `appOp=12`, `bOptions=13`, `userId=20`) at SDK `34` -> verifies valid indices matching `Intent`/`int`/`Bundle`/`int`.
  - Mismatched signature (e.g. `params[13]` is `String.class` instead of `int.class`) -> returns `null` (refuses to guess).
  - `null` or short array -> returns `null`.
- `isValidKeepNotificationSignature`: 8-param `(int, int, String, String, int, int, int, int)` with `(2, 7)` -> `true`; wrong types or short array -> `false`.
- `isValidLocalNotificationSignature`: 4-param `(Object, Object, int, String)` with `3` -> `true`; `3` out of bounds or non-`String` -> `false`.
- `mergeUniqueStrings`: merges missing entries, deduplicates, handles `null` existing, returns same reference if nothing new to add.
- `mergeUniqueInts`: merges missing appIds, deduplicates, handles `null` existing, returns same reference if nothing new to add.
- `shouldAllowRecentWake`: `null` -> `false`; within `20_000ms` -> `true`; past `20_000ms` -> `false`; negative clock jump (`nowMs < lastWakeMs`) -> `false`.
- `clampStandbyBucket`: `5` -> `5`, `10` -> `10`, `20` -> `10`, `40` -> `10`, `45` -> `10`, `50` -> `10`.
- `normalizeUserId`: `0` -> `0`, `999` -> `999`, `-1` -> `0`, `-2` -> `0`.

- [ ] **Step 3: Run unit tests to verify failure**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: FAIL (cannot find symbol `FcmLogic`).

- [ ] **Step 4: Implement `FcmLogic.java`**

Implement all pure static helpers with zero Android runtime calls. In `resolveBroadcastParamIndices(Class<?>[] paramTypes, int sdkInt)`, compare `t.getName()` against `"android.content.Intent"` and `"android.os.Bundle"` and `t == int.class` so `FcmLogicTest` runs 100% pure JVM without Robolectric.

- [ ] **Step 5: Run unit tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: PASS (`BUILD SUCCESSFUL`).

- [ ] **Step 6: Commit**

```bash
git add app/build.gradle app/src/main/java/com/kooritea/fcmfix/util/FcmLogic.java app/src/test/java/com/kooritea/fcmfix/util/FcmLogicTest.java docs/superpowers/specs/2026-12-26-fcmfix-a17-hyperos4-design.md docs/superpowers/plans/2026-12-26-fcmfix-a17-hyperos4.md
git commit -m "feat: add FcmLogic helpers and design/plan docs"
```

---

### Task 2: Thread-Safe `XposedBridge`, `XposedModule`, and `HyperOsHelper`

**Files:**
- Modify: `app/src/main/java/com/kooritea/fcmfix/libxposed/XposedBridge.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/XposedModule.java`
- Create: `app/src/main/java/com/kooritea/fcmfix/util/HyperOsHelper.java`

**Interfaces:**
- Consumes: `FcmLogic.isFCMAction`, `FcmLogic.extractTargetPackage`, `FcmLogic.shouldAllowRecentWake`, `FcmLogic.normalizeUserId`
- Produces:
  - `XposedModule.targetIsAllow(String packageName) -> boolean` (safe before unlock: returns `false` except `"com.kooritea.fcmfix"`)
  - `XposedModule.getBooleanConfig(String key, boolean defaultValue) -> boolean` (supports `"exemptFromDozeAndStandby"` default `true`)
  - `XposedModule.getAllowListSnapshot() -> Set<String>` (returns unmodifiable `Set<String>`, never `null`)
  - `XposedModule.isUserUnlockedSafe() -> boolean`
  - `XposedModule.onConfigUpdated(Set<String> newAllowList)` (overridable callback invoked after each config load)
  - `XposedModule.markRecentFcmWake(String packageName)` / `XposedModule.isRecentFcmWake(String packageName) -> boolean` (20s window)
  - `XposedModule.extractTarget(Intent intent) -> String`
  - `XposedModule.getPackageUidForUser(Context ctx, String pkg, int rawUserId) -> int` (uses `getPackageUidAsUser` reflection with `getPackageUid` fallback; returns `-1` on failure)
  - `HyperOsHelper.thawUidIfFrozen(ClassLoader classLoader, int uid, String reason) -> boolean`
  - `HyperOsHelper.thawForPackage(ClassLoader classLoader, Context ctx, String pkg, int rawUserId, String reason) -> boolean`

- [ ] **Step 1: Update `XposedBridge.java`**

Replace `new ArrayList<>()` with `new CopyOnWriteArrayList<>()` in `HOOKS.computeIfAbsent(...)`. Leave `invokeOriginalMethod` and hook dispatch semantics intact.

- [ ] **Step 2: Update `XposedModule.java`**

- Change `allowList` to `private static volatile Set<String> allowList = Collections.emptySet();` and `config` to `private static final ConcurrentHashMap<String, Object> config = new ConcurrentHashMap<>();`.
- Add `private static final ConcurrentHashMap<String, Long> recentFcmWakes = new ConcurrentHashMap<>();` with `RECENT_WAKE_WINDOW_MS = 20_000L`.
- Add `private static volatile SharedPreferences cachedRemotePrefs;` and a static `SharedPreferences.OnSharedPreferenceChangeListener` field (prevents GC) registered once after unlock (wrapped in `try/catch (Throwable)` in case a provider doesn't support listeners).
- Implement `protected static synchronized void loadConfigSync()` that reads `XposedBridge.getRemotePreferences("config")`, copies `getStringSet("allowList", Collections.emptySet())` into `Collections.unmodifiableSet(new HashSet<>(...))`, populates `"disableAutoCleanNotification"` (false), `"includeIceBoxDisableApp"` (false), `"noResponseNotification"` (false), `"exemptFromDozeAndStandby"` (true), `"init"` (true), logs size once for `"android"`, and notifies all `instances` via `instance.onConfigUpdated(snapshot)` (each wrapped in `try/catch (Throwable)`).
- Keep `onUpdateConfig()` delegating to `loadConfigSync()` (no unsynchronized background race). Call `loadConfigSync()` immediately inside `callAllOnCanReadConfig()`, and lazily in `targetIsAllow`/`getBooleanConfig` only when `isUserUnlockedSafe()` is `true` and `config.get("init") == null`.
- Guard `context.getSystemService(UserManager.class)` for `null` inside `isUserUnlockedSafe()`.
- Delegate `isFCMAction(String)` to `FcmLogic.isFCMAction(action)` and `extractTarget(Intent)` to `FcmLogic.extractTargetPackage(...)`.
- Add `getPackageUidForUser(Context ctx, String pkg, int rawUserId)` normalizing `rawUserId` via `FcmLogic.normalizeUserId`, invoking hidden `PackageManager.getPackageUidAsUser(String, int)` via reflection, falling back to `pm.getPackageUid(pkg, 0)` only when `userId == 0`.
- Keep existing `isBootComplete` thread (still used by `KeepNotification` to avoid early-boot races) and keep `com.kooritea.fcmfix.update.config` broadcast receiver + uninstall receiver intact.

- [ ] **Step 3: Create `HyperOsHelper.java`**

Implement lazy reflection lookup of `com.miui.server.greeze.GreezeManagerInternal` (`getInstance()`, `isUidFrozen(int)`, `thawUid(int, int, String)`):
- Cache a `boolean resolved` flag + `Method` handles (volatile) so non-HyperOS ROMs pay the lookup cost once and return `false` quietly.
- In `thawUidIfFrozen(classLoader, uid, reason)`: return `false` if `uid < 10000`; call `getInstance()`; if `instance != null && (boolean) isUidFrozen.invoke(instance, uid)`, call `thawUid.invoke(instance, uid, 1000, reason)` and log via `XposedBridge.log("[fcmfix] Greeze thaw uid=" + uid + " reason=" + reason + " ok=" + thawed)`.
- In `thawForPackage(classLoader, ctx, pkg, rawUserId, reason)`: resolve UID via `XposedModule.getPackageUidForUser(ctx, pkg, rawUserId)` and delegate to `thawUidIfFrozen`.
- Wrap all reflection in `catch (Throwable)` so `system_server` can never crash.

- [ ] **Step 4: Compile check**

Run: `.\gradlew.bat compileDebugJavaWithJavac testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/kooritea/fcmfix/libxposed/XposedBridge.java app/src/main/java/com/kooritea/fcmfix/xposed/XposedModule.java app/src/main/java/com/kooritea/fcmfix/util/HyperOsHelper.java
git commit -m "feat: add thread-safe remote config sync, user-aware UID helper, and Greeze thaw"
```

---

### Task 3: Fix `BroadcastFix`, `AutoStartFix`, `PowerkeeperFix`, `KeepNotification`, `MiuiLocalNotificationFix`, and `OplusProxyFix`

**Files:**
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/BroadcastFix.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/AutoStartFix.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/PowerkeeperFix.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/KeepNotification.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/MiuiLocalNotificationFix.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/xposed/OplusProxyFix.java`

**Interfaces:**
- Consumes: `FcmLogic.*`, `XposedModule.*`, `HyperOsHelper.*`
- Produces: Clean A17 / HyperOS 4.0 hook behavior for all 6 existing fix classes, composable with `hyperos.fcmlive` v1.5.0.

- [ ] **Step 1: Update `BroadcastFix.java`**

- Resolve `BroadcastController#broadcastIntentLocked` (SDK >= 35, fallback `ActivityManagerService#broadcastIntentLocked`) using `FcmLogic.resolveBroadcastParamIndices(targetMethod.getParameterTypes(), Build.VERSION.SDK_INT)`. Abort and log exact param types if `null`.
- Log resolved `targetClass`, `paramCount`, `intentIdx`, `appOpIdx`, `bOptionsIdx`, `userIdIdx`.
- In `beforeHookedMethod`:
  - Replace `if (!isBootComplete)` with `if (!isUserUnlockedSafe()) return;`.
  - Null-check `intent`, check `isFCMIntent(intent)` first (do NOT require `(flags & FLAG_INCLUDE_STOPPED_PACKAGES) == 0`).
  - Extract `target = extractTarget(intent)`; skip if `!targetIsAllow(target)`.
  - Track `boolean hadIncludeStopped = (intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) != 0;`. If not set, call `intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)`.
  - If `args[appOpIdx]` is `Integer` and equals `-1`, set `args[appOpIdx] = 11`.
  - Extract `int broadcastUserId = (userIdIdx >= 0 && args[userIdIdx] instanceof Integer) ? FcmLogic.normalizeUserId((Integer) args[userIdIdx]) : 0;`.
  - Check `bOptions` (when `bOptionsIdx >= 0 && args[bOptionsIdx] instanceof Bundle`): only if it does NOT already contain `"android:broadcast.temporaryAppAllowlistDuration"`, call `addTempAllowlistForUser(target, broadcastUserId)` using `PowerExemptionManager` (via `context.createContextAsUser(UserHandle.of(broadcastUserId), 0)` when `broadcastUserId != 0`, wrapped in `try/catch (Throwable)`).
  - Call `markRecentFcmWake(target)`.
  - Call `HyperOsHelper.thawForPackage(classLoader, context, target, broadcastUserId, "fcmfix")` and `OplusProxyFix.unfreeze(target)`.
  - Preserve existing IceBox wake-up path when `includeIceBoxDisableApp` is `true` and app is disabled; log clearly whether `0x20` was already present (`[already 0x20]`).

- [ ] **Step 2: Update `AutoStartFix.java`**

- `BroadcastQueueModernStubImpl.checkApplicationAutoStart`: null-check `args[1]`, `intent`, `args[2]`; extract `target = extractTarget(intent)`; bypass (return `true`) **only** when `isFCMIntent(intent) && targetIsAllow(target)`, calling `markRecentFcmWake(target)`. Fall through on non-FCM intents.
- `BroadcastQueueModernStubImpl.checkReceiverIfRestricted`: null-check `args[1]`, `intent`, `args[2]`; extract `target = extractTarget(intent)`; when `isFCMIntent(intent) && targetIsAllow(target)`, read `int appUid = (Integer) XposedHelpers.getObjectField(args[2], "uid")` (safely guarded), call `HyperOsHelper.thawUidIfFrozen(classLoader, appUid, "fcmfix")`, call `markRecentFcmWake(target)`, and return `false`.
- `AutoStartManagerServiceStubImpl.isAllowStartService`: prefer 4-arg overload `(Context, Intent, int, int)` only; fall back to 3-arg if 4-arg is absent (no double-hook). Null-check `args[1]`, extract `target = extractTarget(intent)`, return `true` only when `targetIsAllow(target) && (isFCMIntent(intent) || isRecentFcmWake(target))`.
- `SmartPowerService.shouldInterceptBroadcast` and `SmartPowerPolicyManager.shouldInterceptService`: use `findClassIfExists` + `XposedUtils.findMethod` / `tryFindMethodMostParam`; if absent, log one informational message (`"... absent on this ROM; skipped"`).
- Legacy MIUI 12/13 and ColorOS `OplusAppStartupManager` hooks: check with `findClassIfExists` first and guard nulls inside callbacks.

- [ ] **Step 3: Update `PowerkeeperFix.java`**

Wrap `MilletConfig`, `SimpleSettings$Misc`, and `MilletPolicy` hooks each in its own `try/catch (Throwable)` with null check after `findClassIfExists`. Log `"absent on this PowerKeeper version; skipped"` cleanly when missing (no NPE, fix misleading catch log message). Do not hook `GmsObserver` or `GlobalFeatureConfigureHelper`.

- [ ] **Step 4: Update `KeepNotification.java`, `MiuiLocalNotificationFix.java`, and `OplusProxyFix.java`**

- `KeepNotification`: validate `FcmLogic.isValidKeepNotificationSignature(targetMethod.getParameterTypes(), pkg_args_index, reason_args_index)` before hooking; abort with clear log if false. Keep `isBootComplete` gate as before.
- `MiuiLocalNotificationFix`: validate `FcmLogic.isValidLocalNotificationSignature(targetMethod.getParameterTypes(), 3)` before hooking; abort with clear log if false. Also remove `!isBootComplete` blocker? Already has none; just null-check `args[3]`.
- `OplusProxyFix`: check `findClassIfExists` for `OplusProxyWakeLock` and `OplusProxyBroadcast` at start of constructor; if both are `null`, log one short line (`"Oplus proxy classes absent; skipping OplusProxyFix"`) and return without throwing 5 exceptions. Also guard `unfreeze` against `s_oplusProxyWakeLock == null`.

- [ ] **Step 5: Compile & run unit tests**

Run: `.\gradlew.bat compileDebugJavaWithJavac testDebugUnitTest`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/kooritea/fcmfix/xposed/BroadcastFix.java app/src/main/java/com/kooritea/fcmfix/xposed/AutoStartFix.java app/src/main/java/com/kooritea/fcmfix/xposed/PowerkeeperFix.java app/src/main/java/com/kooritea/fcmfix/xposed/KeepNotification.java app/src/main/java/com/kooritea/fcmfix/xposed/MiuiLocalNotificationFix.java app/src/main/java/com/kooritea/fcmfix/xposed/OplusProxyFix.java
git commit -m "fix: adapt hooks for Android 17 / HyperOS 4.0 and fcmlive coexistence"
```

---

### Task 4: Dynamic `DozeStandbyFix` & Registration in `XposedMain`

**Files:**
- Create: `app/src/main/java/com/kooritea/fcmfix/xposed/DozeStandbyFix.java`
- Modify: `app/src/main/java/com/kooritea/fcmfix/XposedMain.java`

**Interfaces:**
- Consumes: `XposedModule` (`getBooleanConfig`, `targetIsAllow`, `getAllowListSnapshot`, `isUserUnlockedSafe`, `getPackageUidForUser`, `onConfigUpdated`), `FcmLogic` (`mergeUniqueStrings`, `mergeUniqueInts`, `clampStandbyBucket`)
- Produces: In-memory Doze whitelist & App Standby bucket protection with zero mutation of `/data/system/deviceidle.xml`.

- [ ] **Step 1: Implement `DozeStandbyFix.java`**

- Maintain `private static volatile int[] cachedAllowAppIds = new int[0];` and `private static volatile Set<Integer> cachedAllowAppIdSet = Collections.emptySet();`.
- Helper `private boolean isEnabled()`: returns `isUserUnlockedSafe() && getBooleanConfig("exemptFromDozeAndStandby", true)`.
- Override `onConfigUpdated(Set<String> newAllowList)`: rebuild `cachedAllowAppIds` / `cachedAllowAppIdSet` by resolving `UserHandle.getAppId(uid)` across all users from `UserManager.getUserHandles(true)` (fallback to user `0`), skipping missing packages quietly. Log count once (`"DozeStandbyFix updated appIds count=" + ...`).
- **`AppStandbyController` hooks** (use `findClassIfExists("com.android.server.usage.AppStandbyController", classLoader)`):
  - `setAppStandbyBucket(String, int, int, int, long, boolean)`: before hook; if `isEnabled()`, `args[0] instanceof String`, `targetIsAllow((String) args[0])`, clamp `args[2] = FcmLogic.clampStandbyBucket((Integer) args[2])`.
  - `getAppStandbyBucket(String, int, long, boolean)`: after hook; if `isEnabled()`, `args[0] instanceof String`, `targetIsAllow((String) args[0])`, `param.getResult() instanceof Integer`, clamp result to `FcmLogic.clampStandbyBucket(...)`.
  - `restrictApp(String, int, int)` and `restrictApp(String, int, int, int)`: before hook; if `isEnabled()` and `targetIsAllow((String) args[0])`, `param.setResult(null)`.
  - `isAppIdleFiltered(String, int, long, boolean)` and `isAppIdleFiltered(String, int, int, long)`: before hook; if `isEnabled()` and `targetIsAllow((String) args[0])`, `param.setResult(false)`.
- **`DeviceIdleController` hooks** (use `findClassIfExists("com.android.server.DeviceIdleController", classLoader)`):
  - Package boolean methods: `isPowerSaveWhitelistAppInternal(String)`, `isPowerSaveWhitelistExceptIdleAppInternal(String)`, `getPowerSaveWhitelistAppInternal(String)`, `getPowerSaveWhitelistExceptIdleInternal(String)` -> before hook; if `isEnabled()` and `targetIsAllow((String) args[0])`, `param.setResult(true)`. (Zero allocation on miss.)
  - AppId boolean method: `isAppOnWhitelistInternal(int)` -> before hook; if `isEnabled()` and `cachedAllowAppIdSet.contains((Integer) args[0])`, `param.setResult(true)`.
  - String-array getters: `getFullPowerWhitelistInternal(int, int)`, `getFullPowerWhitelistInternalUnchecked()`, `getFullPowerWhitelistExceptIdleInternal(int, int)` -> after hook; if `isEnabled()`, merge `getAllowListSnapshot()` via `FcmLogic.mergeUniqueStrings((String[]) param.getResult(), additions)`. Verify in `services.jar_classes.dex` which `int` parameter is `userId` on the 2-arg overloads before filtering by userId (otherwise merge all allowlisted packages).
  - Int-array getters: `getAppIdWhitelistInternal()`, `getAppIdWhitelistExceptIdleInternal()`, `getAppIdUserWhitelistInternal()`, `getPowerSaveWhitelistUserAppIds()` -> after hook; if `isEnabled()`, merge `cachedAllowAppIds` via `FcmLogic.mergeUniqueInts((int[]) param.getResult(), cachedAllowAppIds)`.
- Note: Use `try/catch (Throwable)` per individual method hook so an absent overload on older Android versions skips quietly without aborting remaining hooks. Do NOT call any disk-mutating whitelist method.

- [ ] **Step 2: Register `DozeStandbyFix` in `XposedMain.java`**

In `onSystemServerStarting`, after `new OplusProxyFix(classLoader);`, add:
```java
XposedBridge.log("[fcmfix] start hook DozeStandbyFix");
new DozeStandbyFix(classLoader);
```

- [ ] **Step 3: Compile & run unit tests**

Run: `.\gradlew.bat compileDebugJavaWithJavac testDebugUnitTest`
Expected: PASS.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/kooritea/fcmfix/xposed/DozeStandbyFix.java app/src/main/java/com/kooritea/fcmfix/XposedMain.java
git commit -m "feat: add dynamic in-memory DozeStandbyFix for allowlisted apps"
```

---

### Task 5: `MainActivity` Toggle, Stable Menu IDs, and EN / ZH / VI Localization

**Files:**
- Modify: `app/src/main/java/com/kooritea/fcmfix/MainActivity.java`
- Modify: `app/src/main/res/layout/app_item.xml`
- Modify: `app/src/main/res/values/strings.xml`
- Create: `app/src/main/res/values-zh/strings.xml`
- Create: `app/src/main/res/values-vi/strings.xml`

**Interfaces:**
- Consumes: `XposedService.getRemotePreferences("config")` keys (`"allowList"`, `"disableAutoCleanNotification"`, `"includeIceBoxDisableApp"`, `"noResponseNotification"`, `"exemptFromDozeAndStandby"`)
- Produces: Localized EN/ZH/VI UI matching original `fcmfix` layout and behavior, with `exemptFromDozeAndStandby` toggle (default `true`).

- [ ] **Step 1: Add EN (default), ZH, and VI string resources**

Define identical keys across all three `strings.xml` files:
- `app_name`: `fcmfix`
- `include_fcm`: `FCM` / `包含 FCM` / `Có FCM`
- `menu_disable_auto_clean_notification`: `Keep notifications when app stops` / `阻止应用停止时自动清除通知` / `Giữ thông báo khi ứng dụng bị dừng`
- `menu_include_icebox_disable_app`: `Wake apps frozen by IceBox` / `允许唤醒被冰箱冻结的应用` / `Cho phép đánh thức ứng dụng bị đóng băng (IceBox)`
- `menu_exempt_doze_standby`: `Exempt from Doze & Standby throttling` / `豁免 Doze 与应用待机限制` / `Miễn giới hạn Doze & Standby cho app đã chọn`
- `menu_select_all_fcm`: `Select all apps with FCM` / `全选包含 FCM 的应用` / `Chọn tất cả ứng dụng có FCM`
- `menu_open_fcm_diagnostics`: `Open FCM Diagnostics` / `打开 FCM Diagnostics` / `Mở FCM Diagnostics`
- `dialog_app_list_permission_title`: `Grant app list permission in system settings` / `请在系统设置中授予读取应用列表权限` / `Vui lòng cấp quyền đọc danh sách ứng dụng`
- `dialog_app_list_permission_message`: `Or enable fcmfix in LSPosed and retry after granting access.` / `请在系统设置中允许读取应用列表后重试。` / `Hãy cấp quyền đọc danh sách ứng dụng trong cài đặt hệ thống rồi thử lại.`
- `dialog_update_config_failed_title`: `Failed to update config` / `更新配置文件失败` / `Cập nhật cấu hình thất bại`
- `error_xposed_service_unavailable`: `XposedService is not connected. Cannot write remote config.` / `XposedService 未连接，无法写入远程配置` / `Chưa kết nối XposedService, không thể ghi cấu hình từ xa.`
- `error_config_write_failed`: `Failed to save configuration.` / `配置写入失败` / `Ghi cấu hình thất bại.`
- `ok`: `OK` / `确定` / `OK`

- [ ] **Step 2: Update `app/src/main/res/layout/app_item.xml`**

Replace hardcoded `android:text="包含 FCM"` with `android:text="@string/include_fcm"`. Keep all other layout attributes unchanged.

- [ ] **Step 3: Update `MainActivity.java`**

- Add integer menu item ID constants:
  - `MENU_DISABLE_AUTO_CLEAN = 1`
  - `MENU_INCLUDE_ICEBOX = 2`
  - `MENU_EXEMPT_DOZE_STANDBY = 3`
  - `MENU_SELECT_ALL_FCM = 4`
  - `MENU_OPEN_DIAGNOSTICS = 5`
- Add `"exemptFromDozeAndStandby"` default `true` in `ensureDefaultConfigValues()`, load in `loadConfigFromRemotePreferences()`, and persist in `updateConfig()` using `commit()`.
- Replace all hardcoded Chinese strings in `MainActivity.java` with `getString(R.string....)` and switch `onPrepareOptionsMenu` / `onOptionsItemSelected` to switch on `item.getItemId()`.
- Ensure `MainActivity` waits cleanly if `XposedService` hasn't bound yet before mutating/clearing state (call `ensureDefaultConfigValues()` on `onCreate` and reload on `onServiceBind`, calling `invalidateOptionsMenu()` too).

- [ ] **Step 4: Build debug APK & run unit tests**

Run: `.\gradlew.bat testDebugUnitTest assembleDebug`
Expected: PASS, APK created at `app/build/outputs/apk/debug/app-debug.apk`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/kooritea/fcmfix/MainActivity.java app/src/main/res/layout/app_item.xml app/src/main/res/values/strings.xml app/src/main/res/values-zh/strings.xml app/src/main/res/values-vi/strings.xml
git commit -m "feat: add Doze/Standby toggle and EN/ZH/VI localization"
```

---

### Task 6: Live Install, LSPosed Activation, and End-to-End Verification on `zorn`

**Files:** (device verification only — fix code only if live verification uncovers a real defect)

- [ ] **Step 1: Install debug APK on `zorn`**

Run: `adb install app/build/outputs/apk/debug/app-debug.apk`
Expected: `Success`.

- [ ] **Step 2: Enable `com.kooritea.fcmfix` in LSPosed (`system`, `com.miui.powerkeeper`) alongside `io.github.howard20181.hyperos.fcmlive`**

Verify via `lspctl` (if available on device) or `/data/adb/lspd/config/modules_config.db` (or ask user to toggle in LSPosed Manager if CLI isn't available). Keep `io.github.howard20181.hyperos.fcmlive` enabled and untouched.

- [ ] **Step 3: Reboot `zorn` and inspect LSPosed logs**

Run: `adb reboot`, wait for boot complete, then inspect `/data/adb/lspd/log/modules_*.log` and `adb logcat -d -s fcmfix FcmFix`.
Verify:
- Both `hyperos.fcmlive` (16 system + 2 powerkeeper hooks) and `com.kooritea.fcmfix` load with zero uncaught exceptions.
- `BroadcastFix` reports `BroadcastController#broadcastIntentLocked` with `intentIdx=3, appOpIdx=13, bOptionsIdx=14, userIdIdx=21`.
- `PowerkeeperFix` logs clean skip for `MilletConfig`/`MilletPolicy` without crashing `com.miui.powerkeeper`.
- `DozeStandbyFix` hooks `AppStandbyController` and `DeviceIdleController`.
- `AutoStartFix` hooks `checkApplicationAutoStart`, `checkReceiverIfRestricted`, and 4-arg `isAllowStartService`.
- `OplusProxyFix` skips cleanly.

- [ ] **Step 4: Configure allowlist & run functional + anti-delay verification**

- Allowlist messaging apps (`tw.nekomimi.nekogram`, `com.zing.zalo`, `com.facebook.orca`, `com.discord`, `com.whatsapp`) via `MainActivity` UI (also verifying EN/VI locale rendering). Confirm `fcmfix` logs `allowList size: 5` and `DozeStandbyFix updated appIds count=...`.
- Test standby protection: `adb shell am set-standby-bucket tw.nekomimi.nekogram rare && adb shell am get-standby-bucket tw.nekomimi.nekogram` -> expected `10` (ACTIVE).
- Confirm `/data/system/deviceidle.xml` was NOT modified for newly allowlisted apps (`dumpsys deviceidle whitelist` still shows only original entries).
- Test force-stopped delivery and real Doze (`dumpsys deviceidle force-idle` briefly, then `unforce` afterwards!): observe `dumpsys activity service com.google.android.gms/.gcm.GcmService` and `logcat -s fcmfix FcmFix` to determine whether `pri=REDUCED` / `BLOCKED_BY_DOZE` is resolved empirically. Report exact observed numbers honestly to the user.
