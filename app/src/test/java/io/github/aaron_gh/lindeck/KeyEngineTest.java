package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class KeyEngineTest {
    private static final int A = 30, B = 48, C = 46, E = 18, TAB = 15, ESC = 1, GRAVE = KeyCodes.GRAVE;

    private final List<String> out = new ArrayList<>();
    private final Map<Integer, Character> alt = new HashMap<>();
    private boolean capture = true;
    private boolean session = true;
    private long now;
    private final List<Object[]> tasks = new ArrayList<>();
    private InputConfig config;
    private KeyEngine engine;

    private final KeyEngine.Sink sink = new KeyEngine.Sink() {
        @Override public void press(int code) { out.add("+" + code); }
        @Override public void release(int code) { out.add("-" + code); }
        @Override public void text(String text) { out.add("t:" + text); }
        @Override public void run(Action a) {
            out.add("a:" + a.type);
            if (a.type == Action.Type.CAPTURE) {
                if (capture) engine.releaseAll();
                capture = !capture;
            }
        }
        @Override public char altChar(Object e) { Character c = alt.get((Integer) e); return c == null ? 0 : c; }
        @Override public boolean replayAndroid(int code) { out.add("r:" + code); return true; }
        @Override public boolean captureActive() { return capture && session; }
        @Override public boolean sessionConnected() { return session; }
        @Override public void cue(boolean on) { }
    };

    private final KeyEngine.Scheduler scheduler = new KeyEngine.Scheduler() {
        @Override public void post(Runnable r, long delayMs) { tasks.add(new Object[]{now + delayMs, r}); }
        @Override public void cancel(Runnable r) { tasks.removeIf(t -> t[1] == r); }
    };

    @Before
    public void setUp() {
        config = new InputConfig();
        config.defaults();
        engine = new KeyEngine(sink, config, scheduler);
        alt.put(E, '2');
        alt.put(A, '*');
        // The Q25's Alt + Space: a private use character, not a symbol.
        alt.put(KeyCodes.SPACE, '\uef01');
    }

    private void advance(long ms) {
        long end = now + ms;
        while (true) {
            Object[] next = null;
            for (Object[] t : tasks) if ((Long) t[0] <= end && (next == null || (Long) t[0] < (Long) next[0])) next = t;
            if (next == null) break;
            tasks.remove(next);
            now = (Long) next[0];
            ((Runnable) next[1]).run();
        }
        now = end;
    }

    private boolean down(int code) { return engine.onKey(true, 0, code, code); }
    private boolean up(int code) { return engine.onKey(false, 0, code, code); }

    private void profileMode() {
        config.direct = false;
        config.activeKeyboard = StockProfiles.KEYBOARD_PHONE;
    }

    private String log() {
        String s = String.join(" ", out);
        out.clear();
        return s;
    }

    @Test public void directModeTypesAtOnceInOrder() {
        down(A); down(B); up(A); up(B);
        assertEquals("+30 +48 -30 -48", log());
    }

    @Test public void heldKeyRepeatsAreConsumed() {
        down(A);
        assertTrue(engine.onKey(true, 1, A, A));
        up(A);
        assertEquals("+30 -30", log());
    }

    @Test public void letterTapInKeyboardPhoneProfile() {
        profileMode();
        down(A);
        assertEquals("", log());
        advance(100);
        up(A);
        assertEquals("+30 -30", log());
    }

    @Test public void letterHoldTypesCapital() {
        profileMode();
        down(A);
        advance(400);
        assertEquals("+42 +30 -30 -42", log());
        advance(500);
        up(A);
        assertEquals("", log());
    }

    @Test public void rolledTypingKeepsOrder() {
        profileMode();
        // A waits for its hold time; B interrupts it, so A goes down first. B, pressed with A
        // held, gets no letter hold and goes down at once.
        down(A); down(B); up(A); up(B);
        assertEquals("+30 +48 -30 -48", log());
        down(A); up(A); down(B); up(B);
        assertEquals("+30 -30 +48 -48", log());
    }

    @Test public void rightShiftTapLatchesControl() {
        profileMode();
        down(KeyCodes.RIGHTSHIFT); up(KeyCodes.RIGHTSHIFT);
        advance(300);
        assertEquals("", log());
        down(C); up(C);
        assertEquals("+29 +46 -46 -29", log());
        down(C); up(C);
        assertEquals("+46 -46", log());
    }

    @Test public void latchThenQuickKeyStillApplies() {
        profileMode();
        down(KeyCodes.RIGHTSHIFT); up(KeyCodes.RIGHTSHIFT);
        advance(50);
        down(C); up(C);
        assertEquals("+29 +46 -46 -29", log());
    }

    @Test public void rightShiftHeldIsControlForEveryKeyPressed() {
        profileMode();
        // Pressed at once, before any hold time: Ctrl is down for both keys.
        down(KeyCodes.RIGHTSHIFT);
        down(C); up(C);
        down(A); up(A);
        up(KeyCodes.RIGHTSHIFT);
        assertEquals("+29 +46 -46 +30 -30 -29", log());
        // Nothing is left latched.
        advance(1000);
        down(C); up(C);
        assertEquals("+46 -46", log());
    }

    @Test public void rightShiftHeldAloneLatchesWithoutSendingControl() {
        profileMode();
        down(KeyCodes.RIGHTSHIFT);
        advance(1000);
        up(KeyCodes.RIGHTSHIFT);
        advance(300);
        assertEquals("", log());
        down(C); up(C);
        assertEquals("+29 +46 -46 -29", log());
    }

    @Test public void rightShiftDoubleLatchesAlt() {
        profileMode();
        down(KeyCodes.RIGHTSHIFT); up(KeyCodes.RIGHTSHIFT);
        advance(100);
        down(KeyCodes.RIGHTSHIFT); up(KeyCodes.RIGHTSHIFT);
        down(KeyCodes.F11 - 87 + 59); up(KeyCodes.F11 - 87 + 59);
        assertEquals("+56 +59 -59 -56", log());
    }

    @Test public void rightAltHoldIsInsertForLinda() {
        profileMode();
        down(KeyCodes.RIGHTALT);
        advance(400);
        down(20); up(20);
        up(KeyCodes.RIGHTALT);
        assertEquals("+110 +20 -20 -110", log());
    }

    @Test public void altTapGivesOneSymbol() {
        profileMode();
        down(KeyCodes.LEFTALT); up(KeyCodes.LEFTALT);
        down(E); up(E);
        assertEquals("t:2", log());
        down(E); up(E);
        assertEquals("+18 -18", log());
    }

    @Test public void altHeldGivesSymbols() {
        profileMode();
        down(KeyCodes.LEFTALT);
        down(E); up(E);
        down(A); up(A);
        up(KeyCodes.LEFTALT);
        assertEquals("t:2 t:*", log());
        down(E); up(E);
        assertEquals("+18 -18", log());
    }

    @Test public void altDoubleTapLocks() {
        profileMode();
        down(KeyCodes.LEFTALT); up(KeyCodes.LEFTALT);
        down(KeyCodes.LEFTALT); up(KeyCodes.LEFTALT);
        down(E); up(E); down(E); up(E);
        assertEquals("t:2 t:2", log());
        down(KeyCodes.LEFTALT); up(KeyCodes.LEFTALT);
        down(E); up(E);
        assertEquals("+18 -18", log());
    }

    @Test public void spaceTypesAtOnceAlone() {
        profileMode();
        down(KeyCodes.SPACE); up(KeyCodes.SPACE);
        assertEquals("+57 -57", log());
        down(KeyCodes.SPACE);
        advance(1000);
        up(KeyCodes.SPACE);
        assertEquals("+57 -57", log());
    }

    @Test public void keyPressedAndReleasedWithinSpaceIsTheCombination() {
        profileMode();
        down(KeyCodes.SPACE);
        down(StockProfiles.U);
        assertEquals("", log());
        up(StockProfiles.U);
        assertEquals("+102 -102", log());
        // Space is now held for combinations: the next keys act at once.
        down(StockProfiles.W); up(StockProfiles.W);
        down(KeyCodes.BACKSPACE);
        assertEquals("+59 -59 +111", log());
        up(KeyCodes.BACKSPACE);
        up(KeyCodes.SPACE);
        assertEquals("-111", log());
    }

    @Test public void spaceWithTAndGIsF11AndF12() {
        profileMode();
        down(KeyCodes.SPACE);
        down(StockProfiles.T); up(StockProfiles.T);
        down(StockProfiles.G); up(StockProfiles.G);
        up(KeyCodes.SPACE);
        assertEquals("+87 -87 +88 -88", log());
    }

    @Test public void f11AndF12AreAddedToAnExistingKeyboardPhone() {
        InputConfig old = new InputConfig();
        old.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        Profile phone = StockProfiles.keyboardPhone();
        phone.bindings.removeIf(b -> b.with.length == 1 && (b.key == StockProfiles.T || b.key == StockProfiles.G));
        Action mine = Action.of(Action.Type.SPEAK_PROFILE);
        phone.put(new Binding(StockProfiles.G, Binding.Kind.PRESS, new int[]{KeyCodes.SPACE}, mine));
        old.profiles.add(phone);
        old.stockVersion = 7;
        old.addNewStockForTest();
        Action t = null, g = null;
        for (Binding b : phone.bindings) {
            if (b.with.length == 1 && b.key == StockProfiles.T) t = b.action;
            if (b.with.length == 1 && b.key == StockProfiles.G) g = b.action;
        }
        assertEquals(KeyCodes.F11, t.keys[0]);
        assertEquals(mine, g);
    }

    @Test public void spaceReleasedFirstIsTyping() {
        profileMode();
        // Rolling from Space to I: a space, then i.
        down(KeyCodes.SPACE);
        down(StockProfiles.I);
        up(KeyCodes.SPACE);
        assertEquals("+57 -57", log());
        up(StockProfiles.I);
        assertEquals("+23 -23", log());
    }

    @Test public void aThirdKeyMeansTyping() {
        profileMode();
        // " is" typed fast: Space, I and S down before any release.
        down(KeyCodes.SPACE);
        down(StockProfiles.I);
        down(StockProfiles.S);
        up(KeyCodes.SPACE);
        up(StockProfiles.I);
        up(StockProfiles.S);
        assertEquals("+57 +23 +31 -57 -23 -31", log());
    }

    @Test public void bothHeldForTheHoldTimeIsTheCombinationAndRepeats() {
        profileMode();
        down(KeyCodes.SPACE);
        down(StockProfiles.K);
        advance(400);
        assertEquals("+108", log());
        assertTrue(engine.onKey(true, 1, StockProfiles.K, StockProfiles.K));
        up(StockProfiles.K);
        up(KeyCodes.SPACE);
        assertEquals("-108", log());
    }

    @Test public void altWithAKeyWithoutSymbolSendsAlt() {
        profileMode();
        // Held: Alt goes down with the first such key and up with Left Alt.
        down(KeyCodes.LEFTALT);
        down(KeyCodes.SPACE); up(KeyCodes.SPACE);
        down(KeyCodes.ENTER); up(KeyCodes.ENTER);
        down(E); up(E);
        up(KeyCodes.LEFTALT);
        assertEquals("+56 +57 -57 +28 -28 t:2 -56", log());
        // Pressed once: Alt with the next key only.
        down(KeyCodes.LEFTALT); up(KeyCodes.LEFTALT);
        down(KeyCodes.UP); up(KeyCodes.UP);
        down(KeyCodes.UP); up(KeyCodes.UP);
        assertEquals("+56 +103 -103 -56 +103 -103", log());
    }

    @Test public void altHeldWithCallSwitchesWindows() {
        profileMode();
        down(KeyCodes.LEFTALT);
        down(KeyCodes.SEND); up(KeyCodes.SEND);
        down(KeyCodes.SEND); up(KeyCodes.SEND);
        up(KeyCodes.LEFTALT);
        assertEquals("+56 +15 -15 +15 -15 -56", log());
    }

    @Test public void phoneKeysAreTabEscapeAndMenu() {
        profileMode();
        down(KeyCodes.SEND); up(KeyCodes.SEND);
        assertEquals("+15 -15", log());
        down(KeyCodes.LEFTSHIFT);
        down(KeyCodes.SEND); up(KeyCodes.SEND);
        up(KeyCodes.LEFTSHIFT);
        assertEquals("+42 +15 -15 -42", log());
        down(KeyCodes.BACK); up(KeyCodes.BACK);
        assertEquals("+1 -1", log());
        down(KeyCodes.BACK); up(KeyCodes.BACK);
        assertEquals("+1 -1", log());
        down(KeyCodes.APPSELECT); up(KeyCodes.APPSELECT);
        assertEquals("+127 -127", log());
        down(KeyCodes.APPSELECT);
        advance(400);
        up(KeyCodes.APPSELECT);
        assertEquals("a:NEXT_PROFILE", log());
    }

    @Test public void backspaceTypesAtOnce() {
        profileMode();
        down(KeyCodes.BACKSPACE); up(KeyCodes.BACKSPACE);
        down(KeyCodes.BACKSPACE); up(KeyCodes.BACKSPACE);
        assertEquals("+14 -14 +14 -14", log());
    }

    @Test public void metaGraveSwitchesCaptureAndReleasesMeta() {
        down(KeyCodes.LEFTMETA);
        down(GRAVE);
        assertEquals("+125 a:CAPTURE -125", log());
        assertFalse(capture);
        up(GRAVE);
        up(KeyCodes.LEFTMETA);
        assertEquals("", log());
    }

    @Test public void captureOffLeavesKeysToAndroidButGlobalPressWorks() {
        capture = false;
        assertFalse(down(A));
        assertFalse(up(A));
        assertFalse(down(KeyCodes.LEFTMETA));
        assertTrue(down(GRAVE));
        assertEquals("a:CAPTURE", log());
        assertTrue(capture);
        assertTrue(up(GRAVE));
        assertFalse(up(KeyCodes.LEFTMETA));
    }

    @Test public void backTapReplaysAndBackHoldSwitchesCapture() {
        // Back also has a double press binding, so its tap waits for the double press time.
        assertTrue(down(KeyCodes.BACK));
        up(KeyCodes.BACK);
        advance(300);
        assertEquals("r:158", log());
        down(KeyCodes.BACK);
        advance(400);
        up(KeyCodes.BACK);
        assertEquals("a:CAPTURE", log());
        assertFalse(capture);
        down(KeyCodes.BACK);
        up(KeyCodes.BACK);
        advance(300);
        assertEquals("r:158", log());
        down(KeyCodes.BACK);
        advance(400);
        assertEquals("a:CAPTURE", log());
        assertTrue(capture);
    }

    @Test public void phoneKeysStayWithAndroid() {
        assertFalse(down(KeyCodes.HOMEPAGE));
        assertFalse(up(KeyCodes.HOMEPAGE));
        assertFalse(down(KeyCodes.VOLUMEUP));
        assertEquals("", log());
    }

    @Test public void homeHeldWithAKeyRunsTheCombination() {
        profileMode();
        config.active(Profile.Kind.KEYBOARD).put(new Binding(C, Binding.Kind.PRESS, new int[]{KeyCodes.HOMEPAGE},
                Action.of(Action.Type.GESTURE_PAD)));
        assertTrue(down(KeyCodes.HOMEPAGE));
        assertTrue(engine.onKey(true, 1, KeyCodes.HOMEPAGE, KeyCodes.HOMEPAGE));
        assertTrue(down(C));
        assertTrue(up(C));
        assertTrue(up(KeyCodes.HOMEPAGE));
        advance(1000);
        assertEquals("a:GESTURE_PAD", log());
        // Held for several keys in turn.
        down(KeyCodes.HOMEPAGE); down(C); up(C); down(C); up(C); up(KeyCodes.HOMEPAGE);
        assertEquals("a:GESTURE_PAD a:GESTURE_PAD", log());
    }

    @Test public void homeAloneStillGoesHome() {
        profileMode();
        config.active(Profile.Kind.KEYBOARD).put(new Binding(C, Binding.Kind.PRESS, new int[]{KeyCodes.HOMEPAGE},
                Action.of(Action.Type.GESTURE_PAD)));
        assertTrue(down(KeyCodes.HOMEPAGE));
        assertEquals("", log());
        assertTrue(up(KeyCodes.HOMEPAGE));
        assertEquals("r:172", log());
        // A key without a binding for the combination: Home acts first, then the key types.
        down(KeyCodes.HOMEPAGE); down(A); up(A); up(KeyCodes.HOMEPAGE);
        assertEquals("r:172 +30 -30", log());
    }

    @Test public void homeHeldCombinationWorksWithCaptureOff() {
        config.global.put(new Binding(GRAVE, Binding.Kind.PRESS, new int[]{KeyCodes.HOMEPAGE}, Action.of(Action.Type.CAPTURE)));
        capture = false;
        assertTrue(down(KeyCodes.HOMEPAGE));
        assertTrue(down(GRAVE));
        assertEquals("a:CAPTURE", log());
        assertTrue(capture);
        assertTrue(up(GRAVE));
        assertTrue(up(KeyCodes.HOMEPAGE));
        assertEquals("", log());
        capture = false;
        down(KeyCodes.HOMEPAGE); up(KeyCodes.HOMEPAGE);
        assertEquals("r:172", log());
        // Letters aren't taken from Android for global combinations while capture is off.
        config.global.put(new Binding(GRAVE, Binding.Kind.PRESS, new int[]{A}, Action.of(Action.Type.CAPTURE)));
        assertFalse(down(A));
        assertFalse(up(A));
    }

    @Test public void captureOffLeavesPhoneKeysToAndroidExceptTheCaptureSwitch() {
        config.global.put(new Binding(KeyCodes.HOMEPAGE, Binding.Kind.PRESS, null, Action.of(Action.Type.GESTURE_PAD)));
        config.global.put(new Binding(C, Binding.Kind.PRESS, new int[]{KeyCodes.APPSELECT}, Action.of(Action.Type.GESTURE_PAD)));
        capture = false;
        assertFalse(down(KeyCodes.HOMEPAGE));
        assertFalse(up(KeyCodes.HOMEPAGE));
        assertFalse(down(KeyCodes.APPSELECT));
        assertFalse(up(KeyCodes.APPSELECT));
        // Back: double press (next profile) doesn't apply; its hold still switches capture.
        down(KeyCodes.BACK); up(KeyCodes.BACK);
        assertEquals("r:158", log());
        down(KeyCodes.BACK); up(KeyCodes.BACK);
        assertEquals("r:158", log());
        down(KeyCodes.BACK);
        advance(400);
        assertEquals("a:CAPTURE", log());
        up(KeyCodes.BACK);
        // With capture on, the same bindings apply.
        assertTrue(down(KeyCodes.HOMEPAGE));
        assertEquals("a:GESTURE_PAD", log());
        up(KeyCodes.HOMEPAGE);
    }

    @Test public void withoutSessionKeysGoToAndroid() {
        // Meta+Escape, LinDeck 0.1.0's capture shortcut, is Back in Android.
        config.global.put(new Binding(ESC, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTMETA}, Action.of(Action.Type.CAPTURE)));
        session = false;
        assertFalse(down(KeyCodes.LEFTMETA));
        assertFalse(down(ESC));
        assertFalse(up(ESC));
        assertFalse(down(GRAVE));
        assertFalse(up(GRAVE));
        assertFalse(up(KeyCodes.LEFTMETA));
        assertFalse(down(KeyCodes.BACK));
        advance(400);
        assertFalse(up(KeyCodes.BACK));
        assertEquals("", log());
        assertTrue(capture);
        session = true;
        capture = false;
        down(KeyCodes.LEFTMETA); down(ESC);
        assertEquals("a:CAPTURE", log());
        assertTrue(capture);
    }

    @Test public void callKeyHoldAndTap() {
        use("p2");
        config.active(Profile.Kind.KEYBOARD).put(new Binding(KeyCodes.SEND, Binding.Kind.HOLD, null,
                Action.of(Action.Type.TYPE_TEXT_DIALOG)));
        down(KeyCodes.SEND); up(KeyCodes.SEND);
        assertEquals("r:231", log());
        down(KeyCodes.SEND);
        advance(400);
        up(KeyCodes.SEND);
        assertEquals("a:TYPE_TEXT_DIALOG", log());
    }

    @Test public void appSwitchDoublePress() {
        use("p2");
        config.active(Profile.Kind.KEYBOARD).put(new Binding(KeyCodes.APPSELECT, Binding.Kind.DOUBLE, null,
                Action.of(Action.Type.SPEAK_PROFILE)));
        down(KeyCodes.APPSELECT); up(KeyCodes.APPSELECT);
        advance(100);
        down(KeyCodes.APPSELECT); up(KeyCodes.APPSELECT);
        assertEquals("a:SPEAK_PROFILE", log());
        down(KeyCodes.APPSELECT); up(KeyCodes.APPSELECT);
        advance(300);
        assertEquals("r:580", log());
    }

    @Test public void gestureKeysAreTapped() {
        engine.runGesture(Action.keys(Action.Hold.TAP, KeyCodes.LEFTSHIFT, TAB));
        assertEquals("+42 +15 -15 -42", log());
    }

    @Test public void toggleHoldsUntilUsedAgain() {
        engine.runGesture(Action.keys(Action.Hold.TOGGLE, KeyCodes.LEFTSHIFT));
        assertEquals("+42", log());
        down(A); up(A);
        assertEquals("+30 -30", log());
        engine.runGesture(Action.keys(Action.Hold.TOGGLE, KeyCodes.LEFTSHIFT));
        assertEquals("-42", log());
    }

    @Test public void releaseAllLetsGoAndDropsLaterReleases() {
        down(A); down(B);
        engine.releaseAll();
        String s = log();
        assertTrue(s, s.contains("-30") && s.contains("-48"));
        assertTrue(up(A));
        assertTrue(up(B));
        assertEquals("", log());
    }

    @Test public void bindingWithHeldKeyLiftsIt() {
        profileMode();
        Profile p = config.active(Profile.Kind.KEYBOARD);
        p.put(new Binding(C, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTSHIFT}, Action.text("x")));
        down(KeyCodes.LEFTSHIFT);
        down(C); up(C);
        up(KeyCodes.LEFTSHIFT);
        assertEquals("+42 -42 t:x +42 -42", log());
    }

    private void use(String profileId) {
        config.direct = false;
        config.activeKeyboard = profileId;
    }

    @Test public void stockProfilesHaveUniqueIdsAndBindingsUseKnownTypes() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Profile p : StockProfiles.all()) {
            assertTrue(p.id, ids.add(p.id));
            for (Binding b : p.bindings) {
                if (b.isGesture()) assertTrue(b.gesture, Gestures.INSTANCE.getAll().contains(b.gesture));
                if (b.action.type == Action.Type.KEYS) assertTrue(b.action.keys.length > 0);
            }
        }
    }

    @Test public void newStockIsAddedWithoutReplacingUserProfiles() {
        InputConfig old = new InputConfig();
        old.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        old.global.put(new Binding(KeyCodes.BACK, Binding.Kind.DOUBLE, null, Action.of(Action.Type.NONE)));
        Profile mine = new Profile("p1", "Mine", Profile.Kind.KEYBOARD);
        old.profiles.add(mine);
        old.stockVersion = 1;
        old.addNewStockForTest();
        assertEquals("Mine", old.profile("p1").name);
        assertTrue(old.profile(StockProfiles.KEYBOARD_PHONE) != null);
        assertTrue(old.profile("stock-web") != null);
        Binding back = null;
        for (Binding b : old.global.bindings) if (b.key == KeyCodes.BACK && b.kind == Binding.Kind.DOUBLE) back = b;
        assertEquals(Action.Type.NONE, back.action.type);
        assertEquals(InputConfig.STOCK_VERSION, old.stockVersion);
    }

    @Test public void keyboardPhoneReplacesAnUnchangedCompactKeyboard() {
        InputConfig old = new InputConfig();
        old.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        old.global.put(new Binding(KeyCodes.BACK, Binding.Kind.DOUBLE, null, Action.of(Action.Type.NEXT_PROFILE)));
        old.profiles.add(StockProfiles.compact());
        old.profiles.add(StockProfiles.fullKeyboard());
        old.activeKeyboard = "p1";
        old.stockVersion = 6;
        old.addNewStockForTest();
        assertTrue(old.profile("p1") == null);
        assertEquals(StockProfiles.KEYBOARD_PHONE, old.profiles.get(0).id);
        assertEquals(StockProfiles.KEYBOARD_PHONE, old.active(Profile.Kind.KEYBOARD).id);
        for (Binding b : old.global.bindings) assertFalse(b.key == KeyCodes.BACK && b.kind == Binding.Kind.DOUBLE);
    }

    @Test public void keyboardPhoneIsAddedFirstNextToAChangedCompactKeyboard() {
        InputConfig old = new InputConfig();
        old.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        old.profiles.add(StockProfiles.navigationGestures());
        Profile compact = StockProfiles.compact();
        compact.put(new Binding(KeyCodes.SPACE, Binding.Kind.PRESS, null, Action.keys(Action.Hold.TAP, TAB)));
        old.profiles.add(compact);
        old.activeKeyboard = "p1";
        old.stockVersion = 6;
        old.addNewStockForTest();
        assertEquals("Compact Keyboard", old.profile("p1").name);
        assertEquals(StockProfiles.KEYBOARD_PHONE, old.profiles(Profile.Kind.KEYBOARD).get(0).id);
        assertEquals(StockProfiles.KEYBOARD_PHONE, old.activeKeyboard);
    }

    @Test public void metaGraveIsAddedNextToMetaEscape() {
        InputConfig old = new InputConfig();
        old.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        old.global.put(new Binding(ESC, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTMETA}, Action.of(Action.Type.CAPTURE)));
        old.profiles.add(new Profile("p1", "Mine", Profile.Kind.KEYBOARD));
        old.stockVersion = 4;
        old.addNewStockForTest();
        List<Integer> keys = new ArrayList<>();
        for (Binding b : old.captureShortcuts()) keys.add(b.key);
        assertEquals(Arrays.asList(ESC, GRAVE, GRAVE), keys);
    }

    @Test public void unchangedConsoleProfileGetsFenrirLayout() throws Exception {
        InputConfig old = new InputConfig();
        old.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        old.profiles.add(Profile.fromJson(StockProfiles.speakup().toJson()));
        old.stockVersion = 5;
        old.addNewStockForTest();
        assertEquals("Fenrir (console)", old.profile("stock-speakup").name);

        InputConfig changed = new InputConfig();
        changed.global = new Profile(InputConfig.GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        Profile mine = Profile.fromJson(StockProfiles.speakup().toJson());
        mine.put(new Binding(StockProfiles.Z, Binding.Kind.PRESS, null, Action.of(Action.Type.NONE)));
        changed.profiles.add(mine);
        changed.stockVersion = 5;
        changed.addNewStockForTest();
        assertEquals("Speakup (console)", changed.profile("stock-speakup").name);
    }

    @Test public void recordedCaptureShortcutReplacesTheOthers() {
        config.setCaptureShortcut(KeyCodes.F12, new int[]{KeyCodes.LEFTCTRL});
        down(KeyCodes.LEFTCTRL);
        assertEquals(1, config.captureShortcuts().size());
        assertTrue(down(KeyCodes.F12));
        assertTrue(log().contains("a:CAPTURE"));
        up(KeyCodes.F12);
        up(KeyCodes.LEFTCTRL);
        log();
        // Back held still switches capture.
        boolean back = false;
        for (Binding b : config.global.bindings) back |= b.key == KeyCodes.BACK && b.action.type == Action.Type.CAPTURE;
        assertTrue(back);
        config.resetCaptureShortcut();
        assertEquals(2, config.captureShortcuts().size());
    }

    @Test public void unusedIteratorGuard() {
        Iterator<Object[]> it = tasks.iterator();
        assertFalse(it.hasNext());
    }
}
