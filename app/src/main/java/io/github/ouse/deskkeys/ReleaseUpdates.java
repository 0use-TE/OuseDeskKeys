package io.github.ouse.deskkeys;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import android.app.AlertDialog;
import androidx.activity.ComponentActivity;
import androidx.core.content.FileProvider;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;




import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ReleaseUpdates implements DefaultLifecycleObserver {
    private static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();
    private static final String LAST = "ouseLastReleaseCheck";
    private final ComponentActivity activity;
    private final SharedPreferences prefs;
    private final boolean automatic;
    private final ActivityResultLauncher<Intent> permission;
    private static final String FAILURES = "updateFailures", SKIP = "ignoredRelease";
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable retry = () -> schedule(false);
    private android.net.ConnectivityManager.NetworkCallback listener;
    private boolean resumed, busy;

    private void schedule(boolean reconnected) {
        handler.removeCallbacks(retry);
        if (!automatic || !resumed || busy || destroyed || !prefs.getBoolean("ouseAutoUpdate", true)) return;
        int failures = prefs.getInt(FAILURES, 0);
        long wait = UpdatePolicy.remaining(System.currentTimeMillis(), prefs.getLong(LAST, 0), failures);
        if (wait == 0 || (reconnected && failures > 0 && wait + 30000 < UpdatePolicy.delay(failures))) check(false);
        else handler.postDelayed(retry, wait);
    }

    private void watchNetwork(boolean start) {
        if (!automatic || Build.VERSION.SDK_INT < 24) return;
        var cm = (android.net.ConnectivityManager) activity.getSystemService("connectivity");
        if (cm == null) return;
        try {
            if (start && listener == null) {
                listener = new android.net.ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(android.net.Network network) {
                        handler.post(() -> { if (listener == this) schedule(true); });
                    }
                };
                cm.registerDefaultNetworkCallback(listener);
            } else if (!start && listener != null) {
                var old = listener;
                listener = null;
                cm.unregisterNetworkCallback(old);
            }
        } catch (RuntimeException denied) { listener = null; }
    }
    private volatile boolean destroyed, cancelled;
    private Runnable pending;
    private AlertDialog dialog;
    private File verified;
    private final String version;

    static String installedVersion(ComponentActivity activity) {
        try {
            return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    ReleaseUpdates(ComponentActivity activity, boolean automatic) {
        this.activity = activity;
        this.automatic = automatic;
        prefs = activity.getSharedPreferences("desk_keys", 0);
        version = installedVersion(activity);
        permission = activity.registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (verified != null && allowed()) install();
            else toast("请允许安装应用后重新检查更新");
        });
        activity.getLifecycle().addObserver(this);
        if (automatic) {
            File installed = new File(activity.getCacheDir(), "updates/" + version + ".apk");
            NETWORK.execute(installed::delete);
        }
    }

    @Override public void onResume(LifecycleOwner owner) {
        resumed = true;
        if (pending != null) {
            Runnable action = pending;
            pending = null;
            action.run();
        }
        watchNetwork(true);
        schedule(false);
    }

    @Override public void onPause(LifecycleOwner owner) {
        resumed = false;
        handler.removeCallbacks(retry);
        watchNetwork(false);
    }

    @Override public void onDestroy(LifecycleOwner owner) {
        destroyed = true;
        pending = null;
        if (dialog != null) dialog.dismiss();
    }

    private void deliver(Runnable action) {
        activity.runOnUiThread(() -> {
            if (destroyed || activity.isFinishing()) return;
            if (resumed) action.run();
            else pending = action;
        });
    }

    void check(boolean manual) {
        if (busy || (dialog != null && dialog.isShowing())) return;
        busy = true;
        if (manual) toast("正在检查 GitHub 正式版…");
        handler.removeCallbacks(retry);
        NETWORK.execute(() -> {
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                fetch(GitHubRelease.API, output, 1024 * 1024, null);
                GitHubRelease release = GitHubRelease.parse(output.toString("UTF-8"), version, Build.SUPPORTED_ABIS);
                prefs.edit().putLong(LAST, System.currentTimeMillis()).remove(FAILURES).apply();
                deliver(() -> {
                    busy = false;
                    schedule(false);
                    if (!manual && !prefs.getBoolean("ouseAutoUpdate", true)) return;
                    if (release != null && (manual || !release.version.equals(prefs.getString(SKIP, "")))) offer(release);
                    else if (manual) toast("当前已是最新正式版");
                });
            } catch (Exception failure) {
                prefs.edit().putLong(LAST, System.currentTimeMillis())
                        .putInt(FAILURES, Math.min(10, prefs.getInt(FAILURES, 0) + 1)).apply();
                deliver(() -> {
                    busy = false;
                    schedule(false);
                    if (manual) error("无法检查更新，请检查网络或查看 GitHub 发布页。");
                });
            }
        });
    }

    private void offer(GitHubRelease release) {
        String notes = release.notes.substring(0, Math.min(800, release.notes.length()));
        dialog = new AlertDialog.Builder(activity)
                .setTitle("发现新版本 " + release.version)
                .setMessage("当前版本 " + version + " · 下载约 " + ((release.bytes + 1048575) / 1048576)
                        + " MB\n安装后请检查桌面快捷键服务是否已连接。\n\n" + notes)
                .setNegativeButton("稍后", null)
                .setNeutralButton("跳过此版", (d, w) -> prefs.edit().putString(SKIP, release.version).apply())
                .setPositiveButton("下载更新", (d, which) -> download(release)).show();
    }

    private void download(GitHubRelease release) {
        busy = true;
        cancelled = false;
        dialog = new AlertDialog.Builder(activity).setTitle("正在下载更新")
                .setMessage("连接 GitHub…").setNegativeButton("取消", (d, w) -> cancelled = true)
                .setOnCancelListener(d -> cancelled = true).show();
        NETWORK.execute(() -> {
            File directory = new File(activity.getCacheDir(), "updates");
            File file = new File(directory, release.version + ".apk");
            File partial = new File(directory, release.digest + ".part");
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
                File[] stale = directory.listFiles((dir, name) -> name.endsWith(".part"));
                if (stale != null) for (File old : stale) if (!old.equals(partial)) old.delete();
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                if (partial.length() != release.bytes) fetch(release.url, null, release.bytes, partial);
                if (partial.length() != release.bytes) throw new IOException("Incomplete download");
                try (InputStream in = new FileInputStream(partial)) {
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) != -1;) hash.update(buf, 0, n);
                }
                if (!matches(hash.digest(), release.digest)) {
                    partial.delete();
                    throw new IOException("Digest mismatch");
                }
                PackageManager pm = activity.getPackageManager();
                PackageInfo installed = pm.getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNATURES);
                PackageInfo apk = pm.getPackageArchiveInfo(partial.getPath(), PackageManager.GET_SIGNATURES);
                if (!compatible(installed, apk, release.version)) throw new SecurityException();
                if (cancelled || destroyed || !partial.renameTo(file)) throw new IOException();
                deliver(() -> {
                    busy = false;
                    dialog.dismiss();
                    if (cancelled) return;
                    verified = file;
                    install();
                });
            } catch (Exception failure) {
                if (failure instanceof SecurityException || partial.length() > release.bytes) partial.delete();
                deliver(() -> {
                    busy = false;
                    dialog.dismiss();
                    if (!cancelled) error(failure instanceof SecurityException
                            ? "安装包的应用、版本或签名不匹配。调试版不能直接覆盖为正式版。"
                            : "下载或校验失败，请检查网络和存储空间后重试。");
                });
            }
        });
    }

    static boolean compatible(PackageInfo current, PackageInfo apk, String expected) {
        return apk != null && current.packageName.equals(apk.packageName)
                && expected.equals(apk.versionName) && apk.versionCode > current.versionCode
                && current.signatures != null && current.signatures.length > 0
                && Arrays.equals(current.signatures, apk.signatures);
    }

    static boolean matches(byte[] bytes, String hex) {
        if (bytes.length != 32 || hex.length() != 64) return false;
        for (int i = 0; i < bytes.length; i++)
            if ((bytes[i] & 255) != Integer.parseInt(hex.substring(2*i, 2*i+2), 16)) return false;
        return true;
    }

    private void fetch(String url, OutputStream out, long limit, File partial) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "OuseDeskKeys/" + version);
        long offset = partial == null || partial.length() >= limit ? 0 : partial.length();
        if (offset > 0) connection.setRequestProperty("Range", "bytes=" + offset + "-");
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setUseCaches(false);
        try {
            int status = connection.getResponseCode();
            boolean append = UpdatePolicy.resume(status, connection.getHeaderField("Content-Range"), offset, limit);
            if (!append && status != 200) {
                if (offset > 0 && (status == 416 || status == 206)) partial.delete();
                throw new IOException("HTTP " + status);
            }
            try (InputStream stream = connection.getInputStream();
                 OutputStream target = partial == null ? out : new FileOutputStream(partial, append)) {
                byte[] buffer = new byte[65536];
                long total = append ? offset : 0, lastPercent = -1;
                for (int n; (n = stream.read(buffer)) != -1;) {
                    total += n;
                    if (destroyed || (partial != null && cancelled) || total > limit) throw new IOException();
                    target.write(buffer, 0, n);
                    if (partial == null) continue;
                    long percent = total * 100 / limit;
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        deliver(() -> dialog.setMessage(percent == 100 ? "正在校验安装包…" : "已下载 " + percent + "%"));
                    }
                }
            }
        } finally { connection.disconnect(); }
    }

    private boolean allowed() {
        return Build.VERSION.SDK_INT < 26 || activity.getPackageManager().canRequestPackageInstalls();
    }

    private void install() {
        try {
            if (!allowed()) {
                permission.launch(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
                return;
            }
            Uri apk = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updates", verified);
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(apk, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException unavailable) {
            error("无法打开系统安装程序，请在发布页手动下载。");
        }
    }

    private void error(String message) {
        dialog = new AlertDialog.Builder(activity).setTitle("更新未完成").setMessage(message)
                .setNegativeButton("关闭", null).setPositiveButton("打开发布页", (d, w) -> {
                    try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GitHubRelease.PAGE + "latest"))); }
                    catch (RuntimeException unavailable) { toast("请使用浏览器访问 OuseDeskKeys 的 GitHub 发布页"); }
                }).show();
    }

    private void toast(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }
}
