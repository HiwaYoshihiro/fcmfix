package com.kooritea.fcmfix;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.kooritea.fcmfix.util.IceboxUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

public class MainActivity extends AppCompatActivity {
    private static final int MENU_DISABLE_AUTO_CLEAN = 1;
    private static final int MENU_INCLUDE_ICEBOX = 2;
    private static final int MENU_EXEMPT_DOZE_STANDBY = 3;
    private static final int MENU_SELECT_ALL_FCM = 4;
    private static final int MENU_OPEN_DIAGNOSTICS = 5;
    private static final int MENU_CHECK_UPDATES = 6;

    private AppListAdapter appListAdapter;
    private UpdateChecker updateChecker;
    private static XposedService xposedService;
    Set<String> allowList = new HashSet<>();
    JSONObject config = new JSONObject();

    private SharedPreferences getRemotePreferencesOrNull() {
        if (xposedService == null) {
            return null;
        }
        try {
            return xposedService.getRemotePreferences("config");
        } catch (Throwable e) {
            Log.e("getRemotePreferences", e.toString());
            return null;
        }
    }

    private void initXposedService() {
        try {
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(@NonNull XposedService service) {
                    xposedService = service;
                    runOnUiThread(() -> {
                        loadConfigFromRemotePreferences();
                        invalidateOptionsMenu();
                        if (appListAdapter != null) {
                            appListAdapter.syncAllowList(allowList);
                        }
                    });
                }

                @Override
                public void onServiceDied(@NonNull XposedService service) {
                    if (xposedService == service) {
                        xposedService = null;
                    }
                }
            });
        } catch (Throwable e) {
            Log.e("initXposedService", e.toString());
        }
    }

    private void ensureDefaultConfigValues() {
        try {
            if (!this.config.has("allowList")) {
                this.config.put("allowList", new JSONArray());
            }
            if (!this.config.has("disableAutoCleanNotification")) {
                this.config.put("disableAutoCleanNotification", false);
            }
            if (!this.config.has("includeIceBoxDisableApp")) {
                this.config.put("includeIceBoxDisableApp", false);
            }
            if (!this.config.has("noResponseNotification")) {
                this.config.put("noResponseNotification", false);
            }
            if (!this.config.has("exemptFromDozeAndStandby")) {
                this.config.put("exemptFromDozeAndStandby", true);
            }
        } catch (JSONException e) {
            Log.e("ensureDefaultConfig", e.toString());
        }
    }

    private void loadConfigFromRemotePreferences() {
        ensureDefaultConfigValues();
        SharedPreferences pref = getRemotePreferencesOrNull();
        if (pref == null) {
            return;
        }
        Set<String> remoteAllow = pref.getStringSet("allowList", new HashSet<>());
        this.allowList.clear();
        if (remoteAllow != null) {
            this.allowList.addAll(remoteAllow);
        }
        try {
            this.config.put("allowList", new JSONArray(this.allowList));
            this.config.put("disableAutoCleanNotification", pref.getBoolean("disableAutoCleanNotification", false));
            this.config.put("includeIceBoxDisableApp", pref.getBoolean("includeIceBoxDisableApp", false));
            this.config.put("noResponseNotification", pref.getBoolean("noResponseNotification", false));
            this.config.put("exemptFromDozeAndStandby", pref.getBoolean("exemptFromDozeAndStandby", true));
        } catch (JSONException e) {
            Log.e("loadRemoteConfig", e.toString());
        }
    }

    private class AppInfo {
        public String name;
        public String packageName;
        public Drawable icon;
        public Boolean isAllow = false;
        public Boolean includeFcm = false;

        public AppInfo(PackageInfo packageInfo) {
            this.name = packageInfo.applicationInfo.loadLabel(getPackageManager()).toString();
            this.packageName = packageInfo.packageName;
            this.icon = packageInfo.applicationInfo.loadIcon(getPackageManager());
        }
    }

    private class AppListAdapter extends RecyclerView.Adapter<AppListAdapter.ViewHolder> {

        private final List<AppInfo> mAppList;

        class ViewHolder extends RecyclerView.ViewHolder {
            View appView;
            ImageView icon;
            TextView name;
            TextView packageName;
            TextView includeFcm;
            CheckBox isAllow;

            public ViewHolder(View view) {
                super(view);
                appView = view;
                icon = view.findViewById(R.id.icon);
                name = view.findViewById(R.id.name);
                packageName = view.findViewById(R.id.packageName);
                includeFcm = view.findViewById(R.id.includeFcm);
                isAllow = view.findViewById(R.id.isAllow);
            }
        }

        public AppListAdapter() {
            Set<String> allowListSet = new HashSet<>(allowList);
            List<AppInfo> _allowList = new ArrayList<>();
            List<AppInfo> _notAllowList = new ArrayList<>();
            List<AppInfo> _notFoundFcm = new ArrayList<>();
            PackageManager packageManager = getPackageManager();
            for (PackageInfo packageInfo : packageManager.getInstalledPackages(PackageManager.GET_RECEIVERS | PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES)) {
                boolean flag = false;
                AppInfo appInfo = new AppInfo(packageInfo);
                if (packageInfo.receivers != null) {
                    for (ActivityInfo receiverInfo : packageInfo.receivers) {
                        if ("com.google.firebase.iid.FirebaseInstanceIdReceiver".equals(receiverInfo.name)
                                || "com.google.android.gms.measurement.AppMeasurementReceiver".equals(receiverInfo.name)) {
                            flag = true;
                            appInfo.includeFcm = true;
                            break;
                        }
                    }
                } else {
                    continue;
                }
                if (allowListSet.contains(appInfo.packageName)) {
                    appInfo.isAllow = true;
                    _allowList.add(appInfo);
                } else {
                    if (flag) {
                        _notAllowList.add(appInfo);
                    } else {
                        _notFoundFcm.add(appInfo);
                    }
                }
            }
            class SortName implements Comparator<AppInfo> {
                final Collator localCompare = Collator.getInstance(Locale.getDefault());

                @Override
                public int compare(AppInfo a1, AppInfo a2) {
                    return Integer.compare(localCompare.compare(a1.name, a2.name), 0);
                }
            }
            final SortName sortName = new SortName();
            _allowList.sort(sortName);
            _notAllowList.sort(sortName);
            _notFoundFcm.sort(sortName);
            _allowList.addAll(_notAllowList);
            _allowList.addAll(_notFoundFcm);
            this.mAppList = _allowList;
            if (_allowList.isEmpty() || (_allowList.size() == 1 && "com.kooritea.fcmfix".equals(_allowList.get(0).packageName))) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(R.string.dialog_app_list_permission_title)
                        .setMessage(R.string.dialog_app_list_permission_message)
                        .setPositiveButton(R.string.ok, (dialog, which) -> {})
                        .show();
            }
        }

        @SuppressLint("NotifyDataSetChanged")
        void syncAllowList(Set<String> newAllowList) {
            for (AppInfo appInfo : mAppList) {
                appInfo.isAllow = newAllowList.contains(appInfo.packageName);
            }
            notifyDataSetChanged();
        }

        @SuppressLint("NotifyDataSetChanged")
        @NonNull
        @Override
        public AppListAdapter.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.app_item, parent, false);
            final ViewHolder holder = new ViewHolder(view);
            holder.appView.setOnClickListener(v -> {
                int position = holder.getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION) {
                    return;
                }
                AppInfo appInfo = mAppList.get(position);
                boolean updated = appInfo.isAllow
                        ? deleteAppInAllowList(appInfo.packageName)
                        : addAppInAllowList(appInfo.packageName);
                if (updated) {
                    appInfo.isAllow = !appInfo.isAllow;
                    appListAdapter.notifyDataSetChanged();
                }
            });
            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull AppListAdapter.ViewHolder holder, int position) {
            AppInfo appInfo = mAppList.get(position);
            holder.icon.setImageDrawable(appInfo.icon);
            holder.name.setText(appInfo.name);
            holder.packageName.setText(appInfo.packageName);
            holder.includeFcm.setVisibility(appInfo.includeFcm ? View.VISIBLE : View.GONE);
            holder.isAllow.setChecked(appInfo.isAllow);
        }

        @Override
        public int getItemCount() {
            return mAppList.size();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        ensureDefaultConfigValues();
        updateChecker = new UpdateChecker(this);
        RecyclerView recyclerView = findViewById(R.id.recycler_view);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));

        initXposedService();

        try {
            if (ContextCompat.checkSelfPermission(this, IceboxUtils.SDK_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{IceboxUtils.SDK_PERMISSION}, IceboxUtils.REQUEST_CODE);
            }
        } catch (Throwable ignored) {
        }

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            appListAdapter = new AppListAdapter();
            recyclerView.setAdapter(appListAdapter);
            findViewById(R.id.progress_bar).setVisibility(View.GONE);
            recyclerView.setVisibility(View.VISIBLE);
        }, 1000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (updateChecker != null) {
            updateChecker.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        if (updateChecker != null) {
            updateChecker.onDestroy();
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public View onCreateView(@Nullable View parent, @NonNull String name, @NonNull Context context, @NonNull AttributeSet attrs) {
        return super.onCreateView(parent, name, context, attrs);
    }

    private boolean addAppInAllowList(String packageName) {
        boolean added = this.allowList.add(packageName);
        if (this.updateConfig()) {
            return true;
        }
        if (added) {
            this.allowList.remove(packageName);
        }
        return false;
    }

    private boolean deleteAppInAllowList(String packageName) {
        boolean removed = this.allowList.remove(packageName);
        if (this.updateConfig()) {
            return true;
        }
        if (removed) {
            this.allowList.add(packageName);
        }
        return false;
    }

    private boolean updateConfig() {
        try {
            SharedPreferences pref = getRemotePreferencesOrNull();
            if (pref == null) {
                throw new IllegalStateException(getString(R.string.error_xposed_service_unavailable));
            }
            ensureDefaultConfigValues();
            this.config.put("allowList", new JSONArray(this.allowList));
            boolean saved = pref.edit()
                    .putBoolean("init", true)
                    .putStringSet("allowList", new HashSet<>(this.allowList))
                    .putBoolean("disableAutoCleanNotification", this.config.getBoolean("disableAutoCleanNotification"))
                    .putBoolean("includeIceBoxDisableApp", this.config.getBoolean("includeIceBoxDisableApp"))
                    .putBoolean("noResponseNotification", this.config.getBoolean("noResponseNotification"))
                    .putBoolean("exemptFromDozeAndStandby", this.config.getBoolean("exemptFromDozeAndStandby"))
                    .commit();
            if (!saved) {
                throw new IllegalStateException(getString(R.string.error_config_write_failed));
            }
            this.sendBroadcast(new Intent("com.kooritea.fcmfix.update.config"));
            return true;
        } catch (Throwable e) {
            Log.e("updateConfig", e.toString());
            new AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_update_config_failed_title)
                    .setMessage(e.getMessage())
                    .setPositiveButton(R.string.ok, (dialog, which) -> {})
                    .show();
            return false;
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_DISABLE_AUTO_CLEAN, Menu.NONE, R.string.menu_disable_auto_clean_notification).setCheckable(true);
        menu.add(Menu.NONE, MENU_INCLUDE_ICEBOX, Menu.NONE, R.string.menu_include_icebox_disable_app).setCheckable(true);
        menu.add(Menu.NONE, MENU_EXEMPT_DOZE_STANDBY, Menu.NONE, R.string.menu_exempt_doze_standby).setCheckable(true);
        menu.add(Menu.NONE, MENU_SELECT_ALL_FCM, Menu.NONE, R.string.menu_select_all_fcm);
        menu.add(Menu.NONE, MENU_OPEN_DIAGNOSTICS, Menu.NONE, R.string.menu_open_fcm_diagnostics);
        menu.add(Menu.NONE, MENU_CHECK_UPDATES, Menu.NONE, R.string.menu_check_updates);
        return true;
    }

    @Override
    public final boolean onPrepareOptionsMenu(Menu menu) {
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            int id = item.getItemId();
            if (id == MENU_DISABLE_AUTO_CLEAN) {
                item.setChecked(this.config.optBoolean("disableAutoCleanNotification", false));
            } else if (id == MENU_INCLUDE_ICEBOX) {
                item.setChecked(this.config.optBoolean("includeIceBoxDisableApp", false));
            } else if (id == MENU_EXEMPT_DOZE_STANDBY) {
                item.setChecked(this.config.optBoolean("exemptFromDozeAndStandby", true));
            }
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @SuppressLint("NotifyDataSetChanged")
    @Override
    public final boolean onOptionsItemSelected(MenuItem menuItem) {
        int id = menuItem.getItemId();
        try {
            if (id == MENU_DISABLE_AUTO_CLEAN) {
                boolean prev = this.config.optBoolean("disableAutoCleanNotification", false);
                boolean next = !menuItem.isChecked();
                this.config.put("disableAutoCleanNotification", next);
                if (!this.updateConfig()) {
                    this.config.put("disableAutoCleanNotification", prev);
                    this.config.put("allowList", new JSONArray(this.allowList));
                }
                return true;
            } else if (id == MENU_INCLUDE_ICEBOX) {
                boolean prev = this.config.optBoolean("includeIceBoxDisableApp", false);
                boolean next = !menuItem.isChecked();
                this.config.put("includeIceBoxDisableApp", next);
                if (!this.updateConfig()) {
                    this.config.put("includeIceBoxDisableApp", prev);
                    this.config.put("allowList", new JSONArray(this.allowList));
                }
                return true;
            } else if (id == MENU_EXEMPT_DOZE_STANDBY) {
                boolean prev = this.config.optBoolean("exemptFromDozeAndStandby", true);
                boolean next = !menuItem.isChecked();
                this.config.put("exemptFromDozeAndStandby", next);
                if (!this.updateConfig()) {
                    this.config.put("exemptFromDozeAndStandby", prev);
                    this.config.put("allowList", new JSONArray(this.allowList));
                }
                return true;
            } else if (id == MENU_SELECT_ALL_FCM) {
                if (appListAdapter != null) {
                    Set<String> prevAllow = new HashSet<>(this.allowList);
                    for (AppInfo appInfo : appListAdapter.mAppList) {
                        if (appInfo.includeFcm) {
                            this.allowList.add(appInfo.packageName);
                        }
                    }
                    if (this.updateConfig()) {
                        appListAdapter.syncAllowList(this.allowList);
                    } else {
                        this.allowList.clear();
                        this.allowList.addAll(prevAllow);
                        this.config.put("allowList", new JSONArray(this.allowList));
                    }
                }
                return true;
            } else if (id == MENU_OPEN_DIAGNOSTICS) {
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.setPackage("com.google.android.gms");
                intent.setComponent(new ComponentName("com.google.android.gms", "com.google.android.gms.gcm.GcmDiagnostics"));
                startActivity(intent);
                return true;
            } else if (id == MENU_CHECK_UPDATES) {
                if (updateChecker != null) {
                    updateChecker.checkForUpdates();
                }
                return true;
            }
        } catch (JSONException e) {
            Log.e("onOptionsItemSelected", e.toString());
        }
        return super.onOptionsItemSelected(menuItem);
    }
}
