package io.github.ouse.deskkeys;

import android.content.pm.PackageInfo;
import android.content.pm.Signature;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.IOException;
import java.security.MessageDigest;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(application = android.app.Application.class, sdk = 36)
public class GitHubReleaseTest {
    private static final String SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static JSONObject release(String... abis) throws Exception {
        JSONArray assets = new JSONArray();
        for (String abi : abis) {
            assets.put(new JSONObject().put("name", "OuseDeskKeys-0.1.18-" + abi + ".apk")
                    .put("state", "uploaded").put("digest", "sha256:" + SHA).put("size", 3)
                    .put("browser_download_url", "https://invalid.example/app.apk"));
        }
        return new JSONObject().put("draft", false).put("prerelease", false)
                .put("tag_name", "v0.1.18").put("assets", assets);
    }

    @Test public void versionsCompareNumerically() {
        assertTrue(GitHubRelease.newer("0.1.18", "0.1.9"));
        assertTrue(GitHubRelease.newer("1.0.0", "0.99.99"));
        assertFalse(GitHubRelease.newer("0.1.18", "0.1.18"));
        assertFalse(GitHubRelease.newer("0.1.18", "0.2.0"));
        assertFalse(GitHubRelease.newer("0.1.19-rc1", "0.1.18"));
    }

    @Test public void onlyOffersNewStableReleases() throws Exception {
        JSONObject item = release("universal");
        assertNull(GitHubRelease.parse(item.toString(), "0.1.18", new String[0]));
        assertNull(GitHubRelease.parse(item.put("draft", true).toString(), "0.1.17", new String[0]));
        assertNull(GitHubRelease.parse(item.put("draft", false).put("prerelease", true).toString(),
                "0.1.17", new String[0]));
    }

    @Test public void selectsPreferredAbiFromFixedRepository() throws Exception {
        String json = release("universal", "armeabi-v7a", "arm64-v8a").toString();
        GitHubRelease update = GitHubRelease.parse(json, "0.1.17", new String[]{"arm64-v8a", "armeabi-v7a"});
        assertEquals(GitHubRelease.PAGE + "download/v0.1.18/OuseDeskKeys-0.1.18-arm64-v8a.apk", update.url);
        assertTrue(GitHubRelease.parse(json, "0.1.17", new String[]{"x86"}).url.endsWith("-universal.apk"));
    }

    @Test public void refusesMissingHashAndWrongAbi() throws Exception {
        JSONObject item = release("arm64-v8a", "x86");
        item.getJSONArray("assets").getJSONObject(0).remove("digest");
        assertThrows(IOException.class, () -> GitHubRelease.parse(item.toString(), "0.1.17", new String[]{"arm64-v8a"}));
    }

    @Test public void detectsDamagedDownload() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(new byte[]{97,98,99});
        assertTrue(ReleaseUpdates.matches(digest, SHA));
        digest[0] ^= 1;
        assertFalse(ReleaseUpdates.matches(digest, SHA));
    }

    @Test public void requiresSameSignerPackageAndIncreasingCode() {
        PackageInfo current = new PackageInfo(), apk = new PackageInfo();
        current.packageName = apk.packageName = "io.github.ouse.deskkeys";
        current.signatures = new Signature[]{new Signature("aabb")};
        apk.signatures = new Signature[]{new Signature("aabb")};
        apk.versionName = "0.1.18";
        current.versionCode = 18;
        apk.versionCode = 19;
        assertTrue(ReleaseUpdates.compatible(current, apk, "0.1.18"));
        assertFalse(ReleaseUpdates.compatible(current, apk, "0.1.19"));
        apk.versionCode = 18;
        assertFalse(ReleaseUpdates.compatible(current, apk, "0.1.18"));
        apk.versionCode = 19;
        apk.signatures = new Signature[]{new Signature("abcd")};
        assertFalse(ReleaseUpdates.compatible(current, apk, "0.1.18"));
        apk.signatures = current.signatures;
        apk.packageName = "another.app";
        assertFalse(ReleaseUpdates.compatible(current, apk, "0.1.18"));
    }
}
