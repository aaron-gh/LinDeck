package io.github.aaron_gh.lindeck;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** The LinDeck User Guide (assets/user-guide.md). EXTRA_SECTION opens a section by its ID. */
public class UserGuideActivity extends AppCompatActivity {
    static final String EXTRA_SECTION = "section";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WebView web = new WebView(this);
        web.setFitsSystemWindows(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                }
                return false;
            }
        });
        setContentView(web);
        String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>LinDeck User Guide</title><style>body{font-family:sans-serif;line-height:1.5;margin:1em}"
                + "pre{white-space:pre-wrap}code{font-family:monospace}"
                + "@media (prefers-color-scheme: dark){body{background:#121212;color:#eee}a{color:#8ab4f8}}"
                + "</style></head><body>" + Markdown.toHtml(read()) + "</body></html>";
        String section = getIntent().getStringExtra(EXTRA_SECTION);
        web.loadDataWithBaseURL("file:///android_asset/user-guide.html" + (section == null ? "" : "#" + section),
                html, "text/html", "utf-8", null);
    }

    private String read() {
        try (InputStream in = getAssets().open("user-guide.md")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            return bos.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            return "# LinDeck User Guide\n\nThe guide could not be read: " + e.getMessage();
        }
    }
}
