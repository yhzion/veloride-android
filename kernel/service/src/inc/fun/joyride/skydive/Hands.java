package inc.fun.joyride.skydive;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.GestureResultCallback;
import android.accessibilityservice.AccessibilityService.ScreenshotResult;
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Base64;
import android.util.Log;
import android.view.Display;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Describes whatever is on the screen and acts on it. It uses only what Android offers for every
 * app; no app, screen or view id is known by name. {@link #ask} blocks: never call it on the main thread.
 */
final class Hands implements AutoCloseable {
    private static final String TAG = "Veloride";
    // The system refuses screenshots less than 333 ms apart.
    private static final long SHOT_GAP_MS = 340;
    private static final int MAX_ELEMENTS = 120;
    private static final int THUMB_WIDTH = 54;
    private static final int THUMB_HEIGHT = 120;
    /** What these words name cannot be taken back or reaches other people: left to the user's own finger. */
    private static final Pattern OWN_HAND = Pattern.compile(
            "삭제|제거|초기화|재설정|비우기|버리기|저장 ?안 ?함|저장하지 않|보내기|전송|전화 ?걸기|통화|결제|구매|주문|송금|이체|신청|로그아웃|탈퇴|공유|게시|업로드|동의|수락|허용"
                    + "|\\b(delete|remove|erase|reset|discard|don.t save|send|call|pay|buy|purchase|order|transfer|uninstall|log ?out|sign ?out|share|post|publish|upload|agree|accept|allow)\\b"
                    + "|[₩$€¥]\\s?\\d|\\d\\s?원",
            Pattern.CASE_INSENSITIVE);
    private static final String LEFT = "left to the user's own hand: ";

    /** Goes on by itself once pressed; a second press would start it for something else. */
    private static final Pattern ONCE = Pattern.compile("설치|install", Pattern.CASE_INSENSITIVE);
    /** How long a message stays. */
    private static final long MESSAGE_MS = 6500;
    /** How long a request waits while its user has this app open. */
    private static final long ASIDE_MS = 30_000;

    private final SkydiveWindows ax;
    private final Object changed = new Object();
    private final ExecutorService shots = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private SkydiveOverlays overlays; // main thread only
    private boolean pressedOnce;
    private long lastEvent;
    private long lastMotion;
    private long lastShot;
    private int windowChanges;
    private int serial;
    private Look seen;
    private int[] thumb;
    private volatile boolean stopped = true;
    /** Counts what was said and begun since, so that the end of one message closes nothing newer. Main thread only. */
    private int told;
    private JSONObject ms;

    private static class Refused extends Exception {
        private static final long serialVersionUID = 1;
        Refused(String why) { super(why); }
    }

    private static final class Moved extends Refused {
        private static final long serialVersionUID = 1;
        Moved() { super("element moved; nothing done"); }
    }

    private static final class Element {
        final AccessibilityNodeInfo node;
        final Rect box;
        final String role;
        final Set<String> words = new LinkedHashSet<>();
        String state = "";

        Element(AccessibilityNodeInfo node, Rect box, String role) {
            this.node = node;
            this.box = box;
            this.role = role;
        }

        String label() { return String.join(" · ", words); }
    }

    /** Words that belong to nothing that can be pressed, as far as Android tells. */
    private record Loose(Rect box, String words) {}

    private static final class Look {
        int serial;
        int window;
        String app;
        Rect area;
        final List<Element> elements = new ArrayList<>();
        final Set<String> texts = new LinkedHashSet<>();
        final List<Loose> loose = new ArrayList<>();
    }

    Hands(SkydiveWindows ax) { this.ax = ax; }

    void happened(AccessibilityEvent event) {
        synchronized (changed) {
            lastEvent = SystemClock.elapsedRealtime();
            // A clock that ticks changes its text only; the screen around it stands still.
            int kinds = event.getContentChangeTypes();
            if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    ? event.getEventType() != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    : kinds == 0 || (kinds & (AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED
                            | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE)) != 0) lastMotion = lastEvent;
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) windowChanges++;
            changed.notifyAll();
        }
    }

    /** Nothing is touched any more from now on, also not by a batch that is under way. */
    void halt() {
        stopped = true;
        synchronized (changed) { changed.notifyAll(); }
    }

    /** The end of the session: the cursor goes too. */
    void stop() {
        halt();
        main.post(this::closeOverlays);
    }

    /**
     * The end of the session in {@code message}: nothing is touched any more, the cursor goes, and the words stay
     * for five seconds where a message was. Main thread only.
     */
    void over(String message) {
        halt();
        SkydiveOverlays own = overlays;
        overlays = null;
        boolean pill = false;
        try { pill = own != null && own.showEndPill(message); }
        catch (RuntimeException e) { Log.w(TAG, "could not show the end message", e); }
        if (!pill) Toast.makeText(ax, message, Toast.LENGTH_SHORT).show();
    }

    @Override public void close() {
        stop();
        shots.shutdown();
    }

    synchronized JSONObject ask(JSONObject in) {
        ms = new JSONObject();
        long start = SystemClock.elapsedRealtime();
        JSONObject out = new JSONObject();
        try {
            try {
                switch (in.getString("op")) {
                    case "apps" -> out.put("apps", new JSONArray(launchable().keySet()));
                    case "launchers" -> {
                        JSONObject choices = new JSONObject();
                        for (var entry : launchable().entrySet()) {
                            ResolveInfo app = entry.getValue();
                            choices.put(entry.getKey(), app == null ? "" : component(app).flattenToString());
                        }
                        out.put("launchers", choices);
                    }
                    case "launch" -> out.put("package", open(in.getString("name"), in.getString("component")));
                    case "look" -> look(out, in);
                    case "act" -> {
                        act(out, in);
                        if (out.getInt("did") > 0 && own()) out.put("self", true); else look(out, in);
                    }
                    case "path" -> {
                        path(out, in);
                        if (out.getInt("did") > 0 && own()) out.put("self", true); else look(out, in);
                    }
                    case "start" -> {
                        begin();
                        leave();
                        if (in.optBoolean("look", true)) look(out, in);
                    }
                    case "greet" -> {
                        greet();
                        leave();
                    }
                    case "ready" -> main.post(() -> { if (overlays != null) overlays.ready(); });
                    case "say" -> say(in.getString("text"), in.optBoolean("stay"));
                    case "end" -> { if (!in.optBoolean("stay")) main.post(this::closeOverlays); }
                    default -> throw new Refused("unknown op");
                }
            } catch (Refused | JSONException e) {
                out = new JSONObject().put("error", e.getMessage());
            } catch (Exception e) {
                Log.w(TAG, "failed", e);
                out = new JSONObject().put("error", e.toString());
            }
            ms.put("device_total", SystemClock.elapsedRealtime() - start);
            return out.put("ms", ms);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new request: Joyride's cursor appears, or stays where it is, and what an earlier one said is gone before the first picture. */
    private void begin() {
        pressedOnce = false;
        stopped = false;
        thumb = null;
        CompletableFuture<Boolean> ready = new CompletableFuture<>();
        main.post(() -> {
            if (overlays == null) overlays = new SkydiveOverlays(ax, MESSAGE_MS);
            told++;
            ready.complete(overlays.begin());
        });
        // A message that was up is still in the picture until the next frames are drawn.
        if (ready.join()) SystemClock.sleep(50);
    }

    /** A voice session opens: Joyride's cursor comes up with "Connecting..." and waits for a "ready" op. */
    private void greet() {
        pressedOnce = false;
        stopped = false;
        thumb = null;
        CompletableFuture<Void> shown = new CompletableFuture<>();
        main.post(() -> {
            told++;
            if (overlays == null) overlays = new SkydiveOverlays(ax, MESSAGE_MS); else overlays.connect();
            shown.complete(null);
        });
        shown.join();
    }

    private void say(String text, boolean stay) {
        main.post(() -> {
            if (overlays == null) return;
            SkydiveOverlays own = overlays;
            own.announce(text);
            int mine = ++told;
            if (stay) return;
            main.postDelayed(() -> {
                if (overlays == own && told == mine) closeOverlays();
            }, MESSAGE_MS + 200);
        });
    }

    private void closeOverlays() {
        if (overlays != null) overlays.close();
        overlays = null;
    }

    private void point(float x, float y, boolean press, long travel) {
        main.post(() -> { if (overlays != null) overlays.point(x, y, press, travel); });
    }

    private void spent(String step, long since) throws JSONException {
        ms.put(step, ms.optLong(step) + SystemClock.elapsedRealtime() - since);
    }

    // Seeing

    /** The front window of any app but this one; permission, install and other system prompts stay with the user. */
    private AccessibilityNodeInfo front() throws Refused {
        if (ax.getSystemService(KeyguardManager.class).isKeyguardLocked()) throw new Refused("phone is locked");
        long began = SystemClock.elapsedRealtime();
        while (true) {
            if (stepAside()) began = SystemClock.elapsedRealtime();
            AccessibilityNodeInfo root = ax.getRootInActiveWindow(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
            AccessibilityWindowInfo window = root == null ? null : root.getWindow();
            String app = root == null ? "" : String.valueOf(root.getPackageName());
            boolean own = app.equals(ax.getPackageName());
            if (window != null && !own && SkydiveWindowsKt.navigationAllowed(window.getType(), app, root)) return root;
            // While a screen is being built, its window or its content is missing for a moment.
            long waited = SystemClock.elapsedRealtime() - began;
            if (window == null && waited > 1500) throw new Refused("nothing readable in front");
            if (window != null && !own && waited > 500) throw new Refused("left to the user's own hand: a system prompt is in front");
            SystemClock.sleep(30);
        }
    }

    /** This app is in front. Straight after a step it was the step that opened it: he asked for it, and nothing is pressed here. */
    private boolean own() {
        AccessibilityNodeInfo root = ax.getRootInActiveWindow(0);
        return root != null && ax.getPackageName().contentEquals(root.getPackageName());
    }

    /** The user opened this app, perhaps to stop the request: nothing is done until he leaves it. True if it had to wait. */
    private boolean stepAside() throws Refused {
        long began = SystemClock.elapsedRealtime();
        for (boolean waited = false; ; waited = true) {
            if (stopped) throw new Refused("stopped by the user");
            if (!own()) return waited;
            if (SystemClock.elapsedRealtime() - began > ASIDE_MS) throw new Refused("this assistant's own screen is in front");
            SystemClock.sleep(50);
        }
    }

    /** Leaves this app, where a request was typed. */
    private void leave() throws Refused {
        if (!own()) return;
        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        long until = SystemClock.elapsedRealtime() + 2000;
        while (ax.getRootInActiveWindow(0) == null || own()) {
            if (SystemClock.elapsedRealtime() > until) throw new Refused("the home screen did not come up");
            SystemClock.sleep(30);
        }
    }

    private void look(JSONObject out, JSONObject in) throws Exception {
        for (int attempt = 0; ; attempt++) {
            int before = windowChanges;
            front();
            CompletableFuture<Picture> picture = picture(in.optBoolean("detail") ? .5f : .3f);
            long t = SystemClock.elapsedRealtime();
            Look now = read();
            spent("tree", t);
            t = SystemClock.elapsedRealtime();
            Picture shot = picture.get(3, TimeUnit.SECONDS);
            spent("picture_after_tree", t);
            if (before != windowChanges && attempt < 2) continue;
            front();
            seen = now;
            out.put("look", now.serial).put("app", appLabel(now.app)).put("package", now.app).put("image", shot.jpeg)
                    .put("repainted", thumb != null && differs(thumb, shot.thumb));
            thumb = shot.thumb;
            JSONArray elements = new JSONArray();
            for (Element e : now.elements) {
                elements.put(new JSONObject().put("role", e.role).put("label", cut(e.label(), 90)).put("head", e.words.isEmpty() ? "" : e.words.iterator().next()).put("state", e.state)
                        .put("x", per(e.box.centerX(), now.area.left, now.area.width()))
                        .put("y", per(e.box.centerY(), now.area.top, now.area.height())));
            }
            JSONArray texts = new JSONArray();
            for (String s : now.texts) texts.put(cut(s, 200));
            out.put("elements", elements).put("texts", texts);
            return;
        }
    }

    private record Picture(String jpeg, int[] thumb) {}

    /** Whether more changed than the app's own cursor covers: a map or a camera changes no element. */
    static boolean differs(int[] a, int[] b) {
        int changed = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs(luma(a[i]) - luma(b[i])) >= 24) changed++;
        return changed > a.length * 3 / 100;
    }

    private static int luma(int c) { return ((c >> 16 & 255) * 77 + (c >> 8 & 255) * 150 + (c & 255) * 29) >> 8; }

    private Look read() throws Refused {
        ax.clearCache();
        AccessibilityNodeInfo root = front();
        Look now = new Look();
        now.serial = ++serial;
        now.window = root.getWindowId();
        now.app = String.valueOf(root.getPackageName());
        now.area = area();
        walk(root, null, now);
        return now;
    }

    private static int per(int at, int from, int size) { return Math.max(0, Math.min(1000, (at - from) * 1000 / size)); }

    private static String cut(String s, int most) { return s.length() <= most ? s : s.substring(0, most) + "…"; }

    /** The display below the status bar, where the progress line is drawn. */
    private Rect area() {
        WindowMetrics all = ax.getSystemService(WindowManager.class).getMaximumWindowMetrics();
        Rect r = new Rect(all.getBounds());
        r.top += all.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
        return r;
    }

    private void walk(AccessibilityNodeInfo n, Element owner, Look look) {
        if (!n.isVisibleToUser()) return;
        Rect box = new Rect();
        n.getBoundsInScreen(box);
        Element here = owner;
        boolean ticks = n.isCheckable() && !n.isClickable() && owner != null;
        if (ticks) owner.state = n.isChecked() ? "on" : "off";
        else if ((n.isClickable() || n.isLongClickable() || n.isCheckable() || n.isEditable() || n.getRangeInfo() != null)
                && box.intersect(look.area) && look.elements.size() < MAX_ELEMENTS) {
            here = new Element(n, box, role(n));
            if (n.isCheckable()) here.state = n.isChecked() ? "on" : "off";
            if (n.isSelected()) here.state = (here.state + " selected").trim();
            if (!n.isEnabled()) here.state = (here.state + " disabled").trim();
            look.elements.add(here);
        } else if (n.isScrollable()) {
            here = null;
        }
        String words = words(n);
        if (!words.isEmpty()) {
            if (here != null) here.words.add(words);
            else {
                look.texts.add(words);
                look.loose.add(new Loose(box, words));
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            if (child != null) walk(child, here, look);
        }
    }

    /** The words of an element as {@link #walk} collects them. */
    private static void say(AccessibilityNodeInfo n, Element e) {
        String words = words(n);
        if (!words.isEmpty()) e.words.add(words);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            if (child != null && child.isVisibleToUser() && !child.isClickable() && !child.isLongClickable() && !child.isEditable()
                    && child.getRangeInfo() == null && !(child.isCheckable() && child.isClickable())) say(child, e);
        }
    }

    private static String words(AccessibilityNodeInfo n) {
        if (n.isPassword()) return "(password)";
        for (CharSequence s : new CharSequence[] {n.getText(), n.getContentDescription(), n.getHintText(), n.getStateDescription()}) {
            if (s != null && !s.toString().isBlank()) return s.toString().strip().replaceAll("\\s+", " ");
        }
        return "";
    }

    private static String role(AccessibilityNodeInfo n) {
        String c = String.valueOf(n.getClassName());
        if (n.isEditable()) return "input";
        if (n.getRangeInfo() != null) return "slider";
        if (n.isCheckable()) return "switch";
        return c.endsWith("Button") ? "button" : c.contains("Image") ? "icon" : "item";
    }

    private CompletableFuture<Picture> picture(float scale) throws Exception {
        long t = SystemClock.elapsedRealtime();
        long gap = lastShot + SHOT_GAP_MS - t;
        if (gap > 0) Thread.sleep(gap);
        spent("shot_gap", t);
        lastShot = SystemClock.elapsedRealtime();
        Rect area = area();
        CompletableFuture<Picture> done = new CompletableFuture<>();
        shoot(area, scale, 0, done);
        return done;
    }

    private void shoot(Rect area, float scale, int again, CompletableFuture<Picture> done) {
        ax.takeScreenshot(Display.DEFAULT_DISPLAY, shots, new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult r) {
                try (HardwareBuffer buffer = r.getHardwareBuffer()) {
                    Bitmap full = Bitmap.wrapHardwareBuffer(buffer, r.getColorSpace()).copy(Bitmap.Config.ARGB_8888, false);
                    Bitmap part = Bitmap.createBitmap(full, area.left, area.top, area.width(), area.height());
                    ByteArrayOutputStream jpeg = new ByteArrayOutputStream(1 << 17);
                    Bitmap.createScaledBitmap(part, Math.round(area.width() * scale), Math.round(area.height() * scale), true).compress(Bitmap.CompressFormat.JPEG, 75, jpeg);
                    int[] small = new int[THUMB_WIDTH * THUMB_HEIGHT];
                    Bitmap.createScaledBitmap(part, THUMB_WIDTH, THUMB_HEIGHT, true).getPixels(small, 0, THUMB_WIDTH, 0, 0, THUMB_WIDTH, THUMB_HEIGHT);
                    done.complete(new Picture(Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP), small));
                } catch (RuntimeException e) {
                    done.completeExceptionally(e);
                }
            }
            @Override public void onFailure(int code) {
                if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && again < 5) {
                    SystemClock.sleep(40);
                    shoot(area, scale, again + 1, done);
                } else {
                    done.completeExceptionally(new Refused("screenshot error " + code));
                }
            }
        });
    }

    // Acting

    /** Does the steps in order without looking in between; the first one that is refused ends the batch. */
    private void act(JSONObject out, JSONObject in) throws Exception {
        Look on = seen;
        if (on == null || in.getInt("look") != on.serial) throw new Refused("not the screen that was looked at");
        JSONArray steps = in.getJSONArray("steps");
        long t = SystemClock.elapsedRealtime();
        int did = 0;
        try {
            for (; did < steps.length(); did++) {
                AccessibilityNodeInfo root = ax.getRootInActiveWindow(0);
                if (root == null || root.getWindowId() != on.window) throw new Refused("screen changed; nothing done");
                step(on, steps.getJSONObject(did));
            }
        } catch (Refused e) {
            out.put("refused", e.getMessage());
        }
        out.put("did", did);
        spent("act", t);
        if (did == 0) return;
        long since = SystemClock.elapsedRealtime();
        settle(t, since + 900);
        spent("settle", since);
    }

    /** Repeats a way that worked before, finding every target anew on the live screen by its words and state. */
    private void path(JSONObject out, JSONObject in) throws Exception {
        JSONArray steps = in.getJSONArray("steps");
        long began = SystemClock.elapsedRealtime();
        long acted = began;
        int did = 0;
        try {
            for (; did < steps.length(); did++) {
                JSONObject step = steps.getJSONObject(did);
                JSONObject next = did + 1 < steps.length() ? steps.getJSONObject(did + 1) : null;
                Look on = step.has("label") ? await(step, next, acted, did > 0) : read();
                if (step.has("label") ? !step.has("id") : step.getString("do").equals("scroll") && next != null && find(on, next) > 0) continue;
                acted = SystemClock.elapsedRealtime();
                for (int again = 0; ; again++) {
                    try {
                        step(on, step);
                        break;
                    } catch (Moved e) {
                        // The list is still gliding: look for the target once more.
                        if (again == 10) throw e;
                        SystemClock.sleep(40);
                        on = await(step, null, acted, false);
                    }
                }
            }
        } catch (Refused e) {
            out.put("refused", e.getMessage());
        }
        out.put("did", did);
        spent("path", began);
        long since = SystemClock.elapsedRealtime();
        settle(acted, since + 900);
        spent("settle", since);
    }

    /** The screen on which the step can be done, or, without giving it an id, on which it is already behind us. */
    private Look await(JSONObject step, JSONObject next, long acted, boolean moving) throws Exception {
        long began = SystemClock.elapsedRealtime();
        if (moving) {
            synchronized (changed) {
                while (lastEvent < acted && SystemClock.elapsedRealtime() < acted + 400) changed.wait(50);
            }
        }
        while (true) {
            Look on = read();
            int id = find(on, step);
            if (id > 0) {
                step.put("id", id);
                return on;
            }
            if (next != null && find(on, next) > 0) return on;
            if (id < 0) throw new Refused("in another state than before: " + step.getString("label"));
            long now = SystemClock.elapsedRealtime();
            if (stopped || now > began + 2500 || now > began + 600 && now > lastMotion + 300) throw new Refused("not on this screen: " + step.getString("label"));
            synchronized (changed) { changed.wait(40); }
        }
    }

    /** The number of the one element with these words, 0 if there is none or more than one, -1 if its state differs. */
    private static int find(Look on, JSONObject step) {
        int found = 0;
        for (int i = 0; i < on.elements.size(); i++) {
            Element e = on.elements.get(i);
            if (e.words.isEmpty() || !e.words.iterator().next().equals(step.optString("label")) || !e.role.equals(step.optString("role"))) continue;
            if (found != 0) return 0;
            found = i + 1;
        }
        return found > 0 && !on.elements.get(found - 1).state.equals(step.optString("state")) ? -1 : found;
    }

    private void step(Look on, JSONObject step) throws Exception {
        stepAside();
        switch (step.getString("do")) {
            case "tap" -> tap(on, step, false);
            case "hold" -> tap(on, step, true);
            case "drag" -> {
                int[] from = point(on, step, "x", "y");
                int[] to = point(on, step, "x2", "y2");
                // What is slid to send or to pay stands on the way or around it.
                for (int i = 0; i <= 24; i++) spare(on, from[0] + (to[0] - from[0]) * i / 24, from[1] + (to[1] - from[1]) * i / 24);
                gesture(stroke(from[0], from[1], to[0], to[1], 450));
            }
            case "scroll" -> scroll(on, step);
            case "zoom" -> zoom(point(on, step, "x", "y"), step.getString("way").equals("in"));
            case "type" -> type(on, step);
            case "enter" -> {
                AccessibilityNodeInfo input = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (input == null || !input.performAction(AccessibilityAction.ACTION_IME_ENTER.getId())) throw new Refused("no text field to confirm");
            }
            case "back" -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            case "home" -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
            case "open" -> open(step.getString("name"), null);
            case "wait" -> SystemClock.sleep(500);
            default -> throw new Refused("unknown action");
        }
    }

    /** Returns when the screen has been quiet for a moment, has not reacted at all, or time is up. */
    private void settle(long acted, long until) throws InterruptedException {
        synchronized (changed) {
            while (true) {
                long now = SystemClock.elapsedRealtime();
                long rest = lastMotion >= acted ? lastMotion + 120 - now : acted + (lastEvent >= acted ? 200 : 400) - now;
                if (rest <= 0 || now >= until) return;
                changed.wait(Math.min(rest, until - now));
            }
        }
    }

    private static int[] point(Look on, JSONObject in, String x, String y) throws Refused, JSONException {
        int px = in.getInt(x);
        int py = in.getInt(y);
        if (px < 0 || px > 1000 || py < 0 || py > 1000) throw new Refused("point outside the screen");
        return new int[] {Math.min(on.area.right - 1, on.area.left + px * on.area.width() / 1000),
                Math.min(on.area.bottom - 1, on.area.top + py * on.area.height() / 1000)};
    }

    private static Element element(Look on, JSONObject in) throws Refused, JSONException {
        int id = in.getInt("id");
        if (id < 1 || id > on.elements.size()) throw new Refused("no element " + id);
        Element e = on.elements.get(id - 1);
        Rect box = new Rect();
        if (!e.node.refresh()) throw new Moved();
        e.node.getBoundsInScreen(box);
        // The screen may still settle while the model thinks: what counts is that the element says the same as before.
        String before = e.label();
        for (int calm = 0; calm < 2; ) {
            Rect now = new Rect();
            if (!e.node.refresh()) throw new Moved();
            e.node.getBoundsInScreen(now);
            calm = now.equals(box) ? calm + 1 : 0;
            box.set(now);
            if (calm < 2) SystemClock.sleep(16);
        }
        Element again = new Element(e.node, box, e.role);
        say(e.node, again);
        if (!box.intersect(on.area) || !again.label().equals(before)) throw new Moved();
        e.box.set(box);
        return e;
    }

    /** The smallest element at a point of the screen. */
    private static Element at(Look on, int x, int y) {
        Element found = null;
        for (Element e : on.elements) if (e.box.contains(x, y) && (found == null || found.box.contains(e.box))) found = e;
        return found;
    }

    /** Refuses a point whose words say that it is for the user's own finger, also where Android reports no button. */
    private static void spare(Look on, int x, int y) throws Refused {
        Element e = at(on, x, y);
        if (e != null && OWN_HAND.matcher(e.label()).find()) throw new Refused(LEFT + cut(e.label(), 40));
        // Words that cover a good part of the screen describe a page, not a button.
        for (Loose l : on.loose)
            if (l.box.contains(x, y) && l.box.height() < on.area.height() / 6 && OWN_HAND.matcher(l.words).find()) throw new Refused(LEFT + cut(l.words, 40));
    }

    private void tap(Look on, JSONObject in, boolean hold) throws Exception {
        Element e = null;
        int[] at;
        if (in.has("id")) {
            e = element(on, in);
            at = new int[] {e.box.centerX(), e.box.centerY()};
        } else {
            at = point(on, in, "x", "y");
            e = at(on, at[0], at[1]);
            spare(on, at[0], at[1]);
        }
        if (e != null && OWN_HAND.matcher(e.label()).find()) throw new Refused(LEFT + cut(e.label(), 40));
        if (e != null && ONCE.matcher(e.label()).find()) {
            if (pressedOnce) throw new Refused("already pressed for this request; it is under way: " + cut(e.label(), 40));
            pressedOnce = true;
        }
        point(at[0], at[1], true, 100);
        int action = hold ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        if (in.has("id") && (hold ? e.node.isLongClickable() : e.node.isClickable()) && e.node.performAction(action)) return;
        gesture(stroke(at[0], at[1], at[0], at[1], hold ? 700 : 40));
    }

    private static boolean sensitive(int type) {
        return switch (type & (InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION)) {
            case 0x81, 0x91, 0xe1, 0x12 -> true; // password, visible password, web password, numeric password
            default -> false;
        };
    }

    private void type(Look on, JSONObject in) throws Exception {
        Element e = element(on, in);
        if (!e.node.isEditable() || e.node.isPassword() || sensitive(e.node.getInputType())) throw new Refused("not a text field for this");
        e.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, in.getString("text"));
        if (!e.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) throw new Refused("text not accepted");
    }

    /** Moves the largest list by a good half of its height, so that no row passes unseen between two looks. */
    private void scroll(Look on, JSONObject in) throws Exception {
        String way = in.getString("way");
        boolean upright = way.equals("down") || way.equals("up");
        boolean onward = way.equals("down") || way.equals("right");
        if (!upright && !onward && !way.equals("left")) throw new Refused("unknown direction");
        Rect list = new Rect();
        AccessibilityNodeInfo root = front();
        // A list knows its end, and the frame around it may have reached its own before; a map or a game only takes the finger.
        if (list(root, on.area, upright, onward ? AccessibilityAction.ACTION_SCROLL_FORWARD : AccessibilityAction.ACTION_SCROLL_BACKWARD, list) == null) {
            if (list(root, on.area, upright, null, list) != null)
                throw new Refused("this is the end of the list; what is sought is further " + (upright ? onward ? "up" : "down" : onward ? "left" : "right") + " or elsewhere");
            list.set(on.area);
        }
        int reach = (upright ? list.height() : list.width()) * 3 / 10 * (onward ? 1 : -1);
        int x = list.centerX();
        int y = list.centerY();
        gesture(upright ? stroke(x, y + reach, x, y - reach, 280) : stroke(x + reach, y, x - reach, y, 280));
    }

    /** The largest visible node that scrolls along this axis and, if given, can still do {@code go}; its bounds in {@code box}. */
    private static AccessibilityNodeInfo list(AccessibilityNodeInfo n, Rect area, boolean upright, AccessibilityAction go, Rect box) {
        AccessibilityNodeInfo best = null;
        if (!n.isVisibleToUser()) return null;
        if (n.isScrollable()) {
            Rect own = new Rect();
            n.getBoundsInScreen(own);
            // Pagers and lists look the same but for their actions and their shape.
            List<AccessibilityAction> can = n.getActionList();
            boolean across = can.contains(AccessibilityAction.ACTION_SCROLL_LEFT) || can.contains(AccessibilityAction.ACTION_SCROLL_RIGHT)
                    || can.contains(AccessibilityAction.ACTION_PAGE_LEFT) || can.contains(AccessibilityAction.ACTION_PAGE_RIGHT);
            boolean along = can.contains(AccessibilityAction.ACTION_SCROLL_UP) || can.contains(AccessibilityAction.ACTION_SCROLL_DOWN);
            if ((go == null || can.contains(go)) && (upright ? along || !across : across || !along)
                    && own.intersect(area) && own.width() * own.height() > box.width() * box.height()) {
                box.set(own);
                best = n;
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            AccessibilityNodeInfo inner = child == null ? null : list(child, area, upright, go, box);
            if (inner != null) best = inner;
        }
        return best;
    }

    private void zoom(int[] at, boolean in) throws Exception {
        int near = 70;
        int far = Math.min(330, Math.min(at[0], ax.getResources().getDisplayMetrics().widthPixels - at[0]) - 40);
        if (far <= near) throw new Refused("no room to zoom there");
        int from = in ? near : far;
        int to = in ? far : near;
        gesture(stroke(at[0] - from, at[1], at[0] - to, at[1], 350), stroke(at[0] + from, at[1], at[0] + to, at[1], 350));
    }

    private static GestureDescription.StrokeDescription stroke(float x, float y, float x2, float y2, long length) {
        Path path = new Path();
        path.moveTo(x, y);
        if (x != x2 || y != y2) path.lineTo(x2, y2);
        return new GestureDescription.StrokeDescription(path, 0, length);
    }

    private void gesture(GestureDescription.StrokeDescription... strokes) throws Exception {
        PathMeasure way = new PathMeasure(strokes[0].getPath(), false);
        if (strokes.length == 1 && way.getLength() > 0) {
            float[] at = new float[2];
            way.getPosTan(0, at, null);
            point(at[0], at[1], true, 100);
            way.getPosTan(way.getLength(), at, null);
            point(at[0], at[1], false, strokes[0].getDuration());
        }
        GestureDescription.Builder all = new GestureDescription.Builder();
        for (GestureDescription.StrokeDescription s : strokes) all.addStroke(s);
        CompletableFuture<Boolean> sent = new CompletableFuture<>();
        boolean accepted = ax.dispatchGesture(all.build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) { sent.complete(true); }
            @Override public void onCancelled(GestureDescription g) { sent.complete(false); }
        }, null);
        if (!accepted || !sent.get(2, TimeUnit.SECONDS)) throw new Refused("touch was interrupted; not repeated");
    }

    private static ComponentName component(ResolveInfo app) {
        return new ComponentName(app.activityInfo.packageName, app.activityInfo.name);
    }

    private TreeMap<String, ResolveInfo> launchable() {
        PackageManager pm = ax.getPackageManager();
        TreeMap<String, ResolveInfo> apps = new TreeMap<>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String label = r.loadLabel(pm).toString().strip();
            // Preserve a collision instead of letting the order returned by Android choose the app.
            apps.put(label, apps.containsKey(label) ? null : r);
        }
        return apps;
    }

    private String open(String name, String expected) throws Exception {
        ResolveInfo r = launchable().get(name);
        if (r == null) throw new Refused("no unique app called: " + name);
        ComponentName target = component(r);
        Intent intent = Intent.makeMainActivity(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (expected != null) {
            if (!expected.equals(target.flattenToString())) throw new Refused("launcher changed");
            if (target.getPackageName().equals(String.valueOf(front().getPackageName()))) return target.getPackageName();
        } else {
            // A sequence of screen actions needs the same starting point. Merely opening an app preserves its task.
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        if (stopped) throw new Refused("stopped by the user");
        ax.startActivity(intent);
        long until = SystemClock.elapsedRealtime() + 4000;
        while (SystemClock.elapsedRealtime() < until) {
            if (stopped) throw new Refused("stopped by the user");
            AccessibilityNodeInfo root = ax.getRootInActiveWindow(0);
            if (root != null && root.getWindow() != null && target.getPackageName().contentEquals(root.getPackageName()))
                return root.getPackageName().toString();
            synchronized (changed) { changed.wait(50); }
        }
        throw new Refused("the app did not come to the front");
    }

    private String appLabel(String name) {
        try {
            return ax.getPackageManager().getApplicationLabel(ax.getPackageManager().getApplicationInfo(name, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return name;
        }
    }
}
