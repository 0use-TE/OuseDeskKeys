package io.github.ouse.deskkeys;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.regex.Pattern;

final class GitHubRelease {
    static final String PAGE = "https://github.com/0use-TE/OuseDeskKeys/releases/";
    static final String API = "https://api.github.com/repos/0use-TE/OuseDeskKeys/releases/latest";
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}(\\.[0-9]{1,9}){2}");
    final String version, url, digest, notes;
    final long bytes;

    private GitHubRelease(String version, String name, String digest, long bytes, String notes) {
        this.version = version;
        this.url = PAGE + "download/v" + version + "/" + name;
        this.digest = digest;
        this.bytes = bytes;
        this.notes = notes;
    }

    static boolean newer(String candidate, String current) {
        if (!VERSION.matcher(candidate).matches() || !VERSION.matcher(current).matches()) return false;
        String[] left = candidate.split("\\."), right = current.split("\\.");
        for (int i = 0; i < 3; i++) {
            int delta = Integer.parseInt(left[i]) - Integer.parseInt(right[i]);
            if (delta != 0) return delta > 0;
        }
        return false;
    }

    static GitHubRelease parse(String json, String installed, String[] abis) throws JSONException, IOException {
        JSONObject release = new JSONObject(json);
        if (release.getBoolean("draft") || release.getBoolean("prerelease")) return null;
        String tag = release.getString("tag_name");
        if (!tag.startsWith("v") || !VERSION.matcher(tag.substring(1)).matches())
            throw new IOException("Invalid stable tag");
        String version = tag.substring(1);
        if (!newer(version, installed)) return null;
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i <= abis.length; i++) {
            String abi = i == abis.length ? "universal" : abis[i];
            String name = "OuseDeskKeys-" + version + "-" + abi + ".apk";
            for (int j = 0; j < assets.length(); j++) {
                JSONObject asset = assets.getJSONObject(j);
                if (!name.equals(asset.optString("name")) || !"uploaded".equals(asset.optString("state"))) continue;
                String digest = asset.optString("digest");
                long bytes = asset.optLong("size");
                if (!digest.matches("sha256:[0-9a-f]{64}") || bytes <= 0 || bytes > 512L * 1024 * 1024) continue;
                return new GitHubRelease(version, name, digest.substring(7), bytes, release.optString("body", ""));
            }
        }
        throw new IOException("No compatible verified asset");
    }
}
