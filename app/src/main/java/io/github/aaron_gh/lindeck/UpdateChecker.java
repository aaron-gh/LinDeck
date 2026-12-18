package io.github.aaron_gh.lindeck;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Reads this app's GitHub releases, which CI updates in place: its stable release (STABLE_TAG:
 * lindeck-stable or go-stable; LinDeck and LinDeck Go share the repository) and, with development
 * builds on, its development build (DEV_TAG: dev or go-dev). The release with the higher build
 * number is returned if it is newer than the running build.
 *
 * <p>CI writes the release notes as a line "build: N". A development build's notes continue with
 * one "- <7-character hash> <subject>" line per commit, newest first; a stable release's with its
 * written notes ("## " headings, "* " items).
 */
final class UpdateChecker {
    static final String RELEASES_URL = "https://api.github.com/repos/aaron-gh/LinDeck/releases/";
    static final String STABLE_URL = RELEASES_URL + "tags/" + BuildConfig.STABLE_TAG;
    static final String DEV_URL = RELEASES_URL + "tags/" + BuildConfig.DEV_TAG;
    static final String APK_NAME = BuildConfig.APK_NAME;
    private static final int TIMEOUT_MS = 30_000;
    private static final int SHORT_HASH = 7;
    private static final int MAX_CHANGES = 50;
    private static final Pattern BUILD_LINE = Pattern.compile("build:\\s*(\\d+)");

    /** A build newer than the running one. */
    static final class UpdateInfo {
        final int build;
        final String name;
        final String downloadUrl;
        final String apiDownloadUrl;
        final List<String> changes;

        UpdateInfo(int build, String name, String downloadUrl, String apiDownloadUrl, List<String> changes) {
            this.build = build;
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.apiDownloadUrl = apiDownloadUrl;
            this.changes = changes;
        }
    }

    private UpdateChecker() {
    }

    /** Returns the newest build, or null if the running build is current. Blocks on the network. */
    static UpdateInfo check(boolean devBuilds, String userAgent) throws IOException, JSONException {
        List<String> releases = new ArrayList<>();
        String stable = fetch(STABLE_URL, userAgent);
        if (stable != null) releases.add(stable);
        if (devBuilds) {
            String dev = fetch(DEV_URL, userAgent);
            if (dev != null) releases.add(dev);
        }
        if (releases.isEmpty()) throw new IOException("GitHub has no LinDeck release");
        return newest(releases, BuildConfig.BUILD_NUMBER, BuildConfig.COMMIT_HASH);
    }

    static UpdateInfo newest(List<String> releases, int currentBuild, String currentHash) throws JSONException {
        UpdateInfo best = null;
        for (String json : releases) {
            UpdateInfo info = parseRelease(json, currentBuild, currentHash);
            if (info != null && (best == null || info.build > best.build)) best = info;
        }
        return best;
    }

    static UpdateInfo parseRelease(String json, int currentBuild, String currentHash) throws JSONException {
        JSONObject release = new JSONObject(json);
        String[] lines = release.optString("body").split("\n");
        int build = -1;
        for (String line : lines) {
            Matcher m = BUILD_LINE.matcher(line.trim());
            if (m.matches()) {
                build = Integer.parseInt(m.group(1));
                break;
            }
        }
        if (build < 0) throw new JSONException("The release has no build number");
        if (build <= currentBuild) return null;

        JSONArray assets = release.getJSONArray("assets");
        JSONObject asset = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (APK_NAME.equals(a.optString("name"))) {
                asset = a;
                break;
            }
        }
        if (asset == null) throw new JSONException("The release has no " + APK_NAME);
        String apiUrl = asset.optString("url");

        List<String> commits = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        boolean prerelease = release.optBoolean("prerelease");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || BUILD_LINE.matcher(line).matches()) continue;
            if (line.startsWith("- ")) {
                commits.add(line.substring(2));
            } else if (!prerelease) {
                notes.add(line.replaceFirst("^## ", "").replaceFirst("^\\* ", ""));
            }
        }
        List<String> changes = notes;
        if (changes.isEmpty()) {
            String shortHash = currentHash.length() >= SHORT_HASH ? currentHash.substring(0, SHORT_HASH) : "";
            int current = -1;
            for (int i = 0; i < commits.size() && !shortHash.isEmpty(); i++) {
                if (commits.get(i).startsWith(shortHash + " ")) {
                    current = i;
                    break;
                }
            }
            int count = current >= 0 ? current : Math.min(build - currentBuild, MAX_CHANGES);
            changes = new ArrayList<>();
            for (int i = 0; i < Math.min(count, commits.size()); i++) {
                String c = commits.get(i);
                int space = c.indexOf(' ');
                changes.add(space >= 0 ? c.substring(space + 1) : c);
            }
        }
        String name = release.optString("name");
        if (name.isEmpty()) name = "LinDeck build " + build;
        return new UpdateInfo(build, name, asset.getString("browser_download_url"),
                apiUrl.isEmpty() ? null : apiUrl, changes);
    }

    /** Returns the release at [url] as JSON, or null if it does not exist. */
    private static String fetch(String url, String userAgent) throws IOException {
        HttpURLConnection c = open(url, userAgent);
        try {
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("GitHub returned HTTP " + code);
            try (java.io.InputStream in = c.getInputStream()) {
                return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    static HttpURLConnection open(String url, String userAgent) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setRequestProperty("User-Agent", userAgent);
        return c;
    }
}
