package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public class MarkdownTest {
    @Test public void headingsListsAndLinks() {
        String html = Markdown.toHtml("## Set up {#setup}\n\nChoose **Install**. See [](#setup).\n\n- One\n- Two\n\n1. First\n2. Second\n\n```\nadb shell\n```\n");
        assertTrue(html, html.contains("<h2 id=\"setup\">Set up</h2>"));
        assertTrue(html, html.contains("<strong>Install</strong>"));
        assertTrue(html, html.contains("<a href=\"#setup\">Set up</a>"));
        assertTrue(html, html.contains("<ul>\n<li>One</li>\n<li>Two</li>\n</ul>"));
        assertTrue(html, html.contains("<ol>\n<li>First</li>"));
        assertTrue(html, html.contains("<pre><code>adb shell\n</code></pre>"));
    }

    @Test public void tables() {
        String html = Markdown.toHtml("Modes:\n\n| | proot | gVisor |\n|---|---|---|\n| Docker | no | **yes** |\n\nAfter.\n");
        assertTrue(html, html.contains("<p>Modes:</p>\n<table>\n<tr><th></th><th>proot</th><th>gVisor</th></tr>\n"
                + "<tr><td>Docker</td><td>no</td><td><strong>yes</strong></td></tr>\n</table>\n<p>After.</p>"));
    }

    @Test public void everyLinkInTheUserGuideHasATarget() throws Exception {
        String md = new String(Files.readAllBytes(Paths.get("../docs/user-guide/user-guide.md")), StandardCharsets.UTF_8);
        java.util.regex.Matcher links = java.util.regex.Pattern.compile("\\]\\(#([\\w-]+)\\)").matcher(md);
        while (links.find()) {
            assertTrue("missing section " + links.group(1), md.contains("{#" + links.group(1) + "}"));
        }
    }
}
