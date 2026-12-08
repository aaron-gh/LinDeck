package io.github.aaron_gh.lindeck;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the user guide's Markdown into HTML: headings with {#id} anchors, paragraphs, lists, tables
 * (the first row is the header), code blocks, **bold**, `code` and links. A link with no text to "#id", "[](#id)", takes the title of
 * that heading, as in the SandFly user guide.
 */
final class Markdown {
    private static final Pattern HEADING = Pattern.compile("^(#{1,4}) (.*?)(?: \\{#([\\w-]+)\\})?$");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)\\]\\(([^)]+)\\)");

    private Markdown() {
    }

    static String toHtml(String md) {
        Map<String, String> titles = new HashMap<>();
        for (String line : md.split("\n")) {
            Matcher h = HEADING.matcher(line);
            if (h.matches() && h.group(3) != null) titles.put(h.group(3), h.group(2));
        }
        StringBuilder out = new StringBuilder();
        StringBuilder para = new StringBuilder();
        String list = null;
        boolean code = false;
        boolean table = false;
        for (String line : md.split("\n")) {
            if (line.startsWith("```")) {
                flush(out, para, titles);
                list = closeList(out, list);
                out.append(code ? "</code></pre>\n" : "<pre><code>");
                code = !code;
                continue;
            }
            if (code) {
                out.append(escape(line)).append('\n');
                continue;
            }
            if (line.startsWith("|")) {
                if (!table) {
                    flush(out, para, titles);
                    list = closeList(out, list);
                    out.append("<table>\n");
                }
                // The row under the header, such as |---|---|, only marks it.
                if (!line.matches("^[|:\\s-]+$")) {
                    String cell = table ? "td" : "th";
                    out.append("<tr>");
                    for (String c : line.replaceAll("^\\||\\|\\s*$", "").split("\\|", -1)) {
                        out.append('<').append(cell).append('>').append(inline(c.trim(), titles))
                                .append("</").append(cell).append('>');
                    }
                    out.append("</tr>\n");
                }
                table = true;
                continue;
            }
            if (table) {
                out.append("</table>\n");
                table = false;
            }
            Matcher h = HEADING.matcher(line);
            if (h.matches()) {
                flush(out, para, titles);
                list = closeList(out, list);
                int level = h.group(1).length();
                out.append("<h").append(level);
                if (h.group(3) != null) out.append(" id=\"").append(h.group(3)).append('"');
                out.append('>').append(inline(h.group(2), titles)).append("</h").append(level).append(">\n");
                continue;
            }
            String item = null, kind = null;
            if (line.startsWith("- ")) {
                item = line.substring(2);
                kind = "ul";
            } else if (line.matches("^\\d+\\. .*")) {
                item = line.substring(line.indexOf(". ") + 2);
                kind = "ol";
            }
            if (item != null) {
                flush(out, para, titles);
                if (!kind.equals(list)) {
                    list = closeList(out, list);
                    out.append('<').append(kind).append(">\n");
                    list = kind;
                }
                out.append("<li>").append(inline(item, titles)).append("</li>\n");
                continue;
            }
            if (line.trim().isEmpty()) {
                flush(out, para, titles);
                list = closeList(out, list);
                continue;
            }
            if (list != null) list = closeList(out, list);
            if (para.length() > 0) para.append(' ');
            para.append(line.trim());
        }
        flush(out, para, titles);
        closeList(out, list);
        if (table) out.append("</table>\n");
        return out.toString();
    }

    private static void flush(StringBuilder out, StringBuilder para, Map<String, String> titles) {
        if (para.length() == 0) return;
        out.append("<p>").append(inline(para.toString(), titles)).append("</p>\n");
        para.setLength(0);
    }

    private static String closeList(StringBuilder out, String list) {
        if (list != null) out.append("</").append(list).append(">\n");
        return null;
    }

    private static String inline(String text, Map<String, String> titles) {
        StringBuilder sb = new StringBuilder();
        Matcher m = LINK.matcher(text);
        int at = 0;
        while (m.find()) {
            sb.append(format(text.substring(at, m.start())));
            String label = m.group(1), href = m.group(2);
            if (label.isEmpty() && href.startsWith("#")) {
                String title = titles.get(href.substring(1));
                label = title == null ? href.substring(1) : title;
            }
            sb.append("<a href=\"").append(escape(href)).append("\">").append(format(label)).append("</a>");
            at = m.end();
        }
        sb.append(format(text.substring(at)));
        return sb.toString();
    }

    private static String format(String text) {
        String s = escape(text);
        s = s.replaceAll("`([^`]+)`", "<code>$1</code>");
        s = s.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
        return s;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
