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
    private boolean resumed, busy;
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
        } else if (automatic && prefs.getBoolean("ouseAutoUpdate", true)) {
            long age = System.currentTimeMillis() - prefs.getLong(LAST, 0);
            if (age < 0 || age >= 86400000L) check(false);
        }
    }

    @Override public void onPause(LifecycleOwner owner) { resumed = false; }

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
        else prefs.edit().putLong(LAST, System.currentTimeMillis()).apply();
        NETWORK.execute(() -> {
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                fetch(GitHubRelease.API, output, 1024 * 1024, null);
                GitHubRelease release = GitHubRelease.parse(output.toString("UTF-8"), version, Build.SUPPORTED_ABIS);
                deliver(() -> {
                    busy = false;
                    if (!manual && !prefs.getBoolean("ouseAutoUpdate", true)) return;
                    if (release != null) offer(release);
                    else if (manual) toast("当前已是最新正式版");
                });
            } catch (Exception failure) {
                deliver(() -> {
                    busy = false;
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
            File partial = new File(directory, "download.tmp.apk");
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                try (FileOutputStream out = new FileOutputStream(partial)) {
                    fetch(release.url, out, release.bytes, hash);
                }
                if (partial.length() != release.bytes || !matches(hash.digest(), release.digest))
                    throw new IOException("Digest mismatch");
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
                partial.delete();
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

    private void fetch(String url, OutputStream out, long limit, MessageDigest hash) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "OuseDeskKeys/" + version);
        connection.setUseCaches(false);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("HTTP failure");
            try (InputStream stream = connection.getInputStream()) {
                byte[] buffer = new byte[65536];
                long total = 0, lastPercent = -1;
                for (int n; (n = stream.read(buffer)) != -1;) {
                    total += n;
                    if (destroyed || (hash != null && cancelled) || total > limit) throw new IOException();
                    out.write(buffer, 0, n);
                    if (hash == null) continue;
                    hash.update(buffer, 0, n);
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
