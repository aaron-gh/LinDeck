package io.github.aaron_gh.lindeck;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Progress in the output of LinDeck's scripts, package managers and builds. */
final class Progress {
    /** "@lindeck-step I N TEXT": step() in distro.sh, the start of step I of N. */
    static final String STEP = "@lindeck-step ";

    private static final Pattern STEP_LINE = Pattern.compile("^" + STEP + "(\\d+) (\\d+) (.*)$");
    /** apt with -o APT::Status-Fd on standard output: downloads (dlstatus), then dpkg (pmstatus), each 0 to 100. */
    private static final Pattern APT = Pattern.compile("^(dl|pm)status:[^:]*:([0-9.]+):");
    /** dnf's transaction: "[ 3/40] Installing foo". */
    private static final Pattern DNF_TRANSACTION = Pattern.compile(
            "^\\[\\s*(\\d+)/(\\d+)\\]\\s+(Installing|Upgrading|Reinstalling|Downgrading|Removing|Erasing|Verify|Prepare|Running|Cleanup)\\b.*");
    /** dnf's downloads: "[ 3/40] foo-1.0.aarch64 100% | 1.0 MiB/s | ...". */
    private static final Pattern DNF_DOWNLOAD = Pattern.compile("^\\[\\s*(\\d+)/(\\d+)\\]\\s+\\S.*\\d+%\\s*\\|.*");
    /** pacman: "( 3/40) installing foo". */
    private static final Pattern PACMAN = Pattern.compile(
            "^\\(\\s*(\\d+)/(\\d+)\\)\\s+(installing|upgrading|reinstalling|downgrading|removing)\\b.*");
    /** ninja (meson builds): "[12/345] Compiling C object ...". */
    private static final Pattern NINJA = Pattern.compile("^\\[(\\d+)/(\\d+)\\]\\s.*");

    static final class Step {
        final int index;
        final int count;
        final String text;

        Step(int index, int count, String text) {
            this.index = index;
            this.count = count;
            this.text = text;
        }
    }

    private Progress() {
    }

    /** The step a line starts, or null. */
    static Step step(String line) {
        Matcher m = STEP_LINE.matcher(line);
        if (!m.matches()) return null;
        try {
            return new Step(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group(3).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Progress within the current step that a line shows, from 0 to 1, or -1. */
    static double within(String line) {
        Matcher m = APT.matcher(line);
        if (m.find()) {
            double p = parse(m.group(2)) / 100;
            if (p < 0) return -1;
            return "dl".equals(m.group(1)) ? p / 2 : 0.5 + p / 2;
        }
        m = DNF_TRANSACTION.matcher(line);
        if (m.matches()) return 0.5 + ratio(m) / 2;
        m = DNF_DOWNLOAD.matcher(line);
        if (m.matches()) return ratio(m) / 2;
        m = PACMAN.matcher(line);
        if (m.matches()) return ratio(m);
        m = NINJA.matcher(line);
        if (m.matches()) return ratio(m);
        return -1;
    }

    /** Lines that are for progress only and stay out of the log. */
    static boolean hidden(String line) {
        return line.startsWith(STEP) || line.startsWith("dlstatus:") || line.startsWith("pmstatus:");
    }

    private static double ratio(Matcher m) {
        double n = parse(m.group(1));
        double total = parse(m.group(2));
        if (n < 0 || total <= 0) return -1;
        return Math.min(1, n / total);
    }

    private static double parse(String s) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
