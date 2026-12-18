package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class UpdateCheckerTest {
    private static final String HASH = "abcdef0123456789abcdef0123456789abcdef01";

    private static String release(String name, boolean pre, String body, String asset) throws Exception {
        JSONObject a = new JSONObject().put("name", asset)
                .put("browser_download_url", "https://example.invalid/" + asset)
                .put("url", "https://api.example.invalid/assets/1");
        return new JSONObject().put("name", name).put("prerelease", pre).put("body", body)
                .put("assets", new JSONArray().put(a)).toString();
    }

    @Test
    public void devBuildListsCommitsNewerThanRunningBuild() throws Exception {
        String dev = release("Development build 12 (1234567)", true,
                "build: 12\n\n- 1234567 Add updater\n- 7654321 Fix keys\n- abcdef0 Add LinDeck", UpdateChecker.APK_NAME);
        UpdateChecker.UpdateInfo info = UpdateChecker.parseRelease(dev, 10, HASH);
        assertEquals(12, info.build);
        assertEquals(Arrays.asList("Add updater", "Fix keys"), info.changes);
        assertEquals("https://example.invalid/" + UpdateChecker.APK_NAME, info.downloadUrl);
    }

    @Test
    public void stableReleaseUsesWrittenNotes() throws Exception {
        String stable = release("LinDeck 0.2.0", false, "build: 20\n\n## Changes\n* Updater", UpdateChecker.APK_NAME);
        UpdateChecker.UpdateInfo info = UpdateChecker.parseRelease(stable, 10, HASH);
        assertEquals(Arrays.asList("Changes", "Updater"), info.changes);
        assertEquals("LinDeck 0.2.0", info.name);
    }

    @Test
    public void olderOrSameBuildIsNotOffered() throws Exception {
        assertNull(UpdateChecker.parseRelease(release("x", true, "build: 10", UpdateChecker.APK_NAME), 10, HASH));
    }

    @Test
    public void newestPicksHigherBuild() throws Exception {
        String stable = release("LinDeck 0.2.0", false, "build: 20\n\n* Notes", UpdateChecker.APK_NAME);
        String dev = release("Development build 25", true, "build: 25\n\n- 1111111 Change", UpdateChecker.APK_NAME);
        assertEquals(25, UpdateChecker.newest(Arrays.asList(stable, dev), 10, HASH).build);
        assertEquals(20, UpdateChecker.newest(Arrays.asList(stable), 10, HASH).build);
    }

    @Test(expected = org.json.JSONException.class)
    public void missingApkFails() throws Exception {
        UpdateChecker.parseRelease(release("x", true, "build: 30", "other.apk"), 10, HASH);
    }
}
