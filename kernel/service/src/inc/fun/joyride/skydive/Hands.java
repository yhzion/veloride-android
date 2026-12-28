package inc.fun.joyride.skydive;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.GestureResultCallback;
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
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Base64;
import android.util.Log;
import android.view.ViewConfiguration;
import android.view.WindowManager;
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
    private static final int MAX_ELEMENTS = 120;
    private static final int THUMB_WIDTH = 54;
    private static final int THUMB_HEIGHT = 120;
    /** Small controls are read and pointed at far better in a large picture; more than 4096 cells of 28 by 28 a model does not take in. */
    private static final double MOST_PIXELS = 4096 * 28 * 28;
    /** How much smaller the picture is that tells whether something still stands where it was seen. */
    private static final int COARSE = 4;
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
    private final Handler main = new Handler(Looper.getMainLooper());
    private SkydiveOverlays overlays; // main thread only
    private boolean pressedOnce;
    private long lastEvent;
    private long lastMotion;
    private volatile int motionChanges;
    private volatile int windowChanges;
    private volatile long lastWindowAt;
    private long frameAfterAction;
    private int serial;
    private Look seen;
    private int[] thumb;
    /** Where a point was refused last because something moved there. */
    private int[] refusedAt;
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
        /** Which window of the look it is in; 0 is the top. */
        final int layer;
        final Set<String> words = new LinkedHashSet<>();
        String state = "";

        Element(AccessibilityNodeInfo node, Rect box, String role, int layer) {
            this.node = node;
            this.box = box;
            this.role = role;
            this.layer = layer;
        }

        String label() { return String.join(" · ", words); }
    }

    /** Words that belong to nothing that can be pressed, as far as Android tells. */
    private record Loose(Rect box, String words, int layer) {}

    /** The brightness of a picture, {@link #COARSE} times smaller. */
    private record Grey(byte[] luma, int width, int height) {}

    private static final class Look {
        int serial;
        int window;
        int motion;
        int windowVersion;
        boolean systemPanel;
        boolean notificationPanel;
        String app;
        Rect area;
        SharedScreen capture;
        long frameAfter;
        Grey grey;
        /** What each window of the app covers, from the top down. */
        final List<Region> layers = new ArrayList<>();
        final List<Element> elements = new ArrayList<>();
        final Set<String> texts = new LinkedHashSet<>();
        final List<Loose> loose = new ArrayList<>();

        int layerAt(int x, int y) {
            for (int i = 0; i < layers.size(); i++) if (layers.get(i).contains(x, y)) return i;
            return layers.size() - 1;
        }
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
                            | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE)) != 0) {
                lastMotion = lastEvent;
                motionChanges++;
            }
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                    event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
                        (event.getWindowChanges() & (AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED)) != 0) {
                lastWindowAt = lastEvent;
                windowChanges++;
            }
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
                    case "look" -> look(out);
                    case "act" -> {
                        act(out, in);
                        if (out.getInt("did") > 0 && own()) out.put("self", true);
                        else try { look(out); }
                        catch (Refused e) {
                            // What was done stays done, also when nobody saw what came of it.
                            if (out.getInt("did") == 0) throw e;
                            out.put("unseen", e.getMessage());
                        }
                    }
                    case "start" -> {
                        capture();
                        begin();
                        leave();
                        if (in.optBoolean("look", true)) look(out);
                    }
                    case "greet" -> {
                        capture();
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
        shared();
        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        long until = SystemClock.elapsedRealtime() + 2000;
        while (ax.getRootInActiveWindow(0) == null || own()) {
            if (SystemClock.elapsedRealtime() > until) throw new Refused("the home screen did not come up");
            SystemClock.sleep(30);
        }
    }

    private void look(JSONObject out) throws Exception {
        for (int attempt = 0; ; attempt++) {
            SharedScreen capture = shared();
            Look now = read();
            now.capture = capture;
            now.frameAfter = Math.max(lastWindowAt, frameAfterAction);
            Picture shot = picture(capture, now.area, now.frameAfter);
            AccessibilityNodeInfo live = front();
            if (live.getWindowId() != now.window || now.windowVersion != windowChanges || !area().equals(now.area)) {
                if (attempt < 2) continue;
                throw new Refused("screen changed while looking");
            }
            now.grey = shot.grey;
            seen = now;
            shared();
            out.put("look", now.serial).put("app", appLabel(now.app)).put("package", now.app).put("image", shot.jpeg)
                    .put("notificationPanel", now.notificationPanel)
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

    private record Picture(String jpeg, int[] thumb, Grey grey) {}

    /** Whether more changed than the app's own cursor covers: a map or a camera changes no element. */
    static boolean differs(int[] a, int[] b) {
        int changed = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs(luma(a[i]) - luma(b[i])) >= 24) changed++;
        return changed > a.length * 3 / 100;
    }

    private static int luma(int c) { return ((c >> 16 & 255) * 77 + (c >> 8 & 255) * 150 + (c & 255) * 29) >> 8; }

    /** Whether something else is around this point of two pictures of {@code width}: a good part of what was there looks different. */
    static boolean moved(byte[] a, byte[] b, int width, int x, int y, int reach) {
        int all = 0;
        int changed = 0;
        for (int row = Math.max(0, y - reach); row <= y + reach && (row + 1) * width <= a.length; row++)
            for (int column = Math.max(0, x - reach); column <= Math.min(width - 1, x + reach); column++) {
                int i = row * width + column;
                all++;
                if (Math.abs((a[i] & 255) - (b[i] & 255)) >= 24) changed++;
            }
        return changed > all * 3 / 10;
    }

    private static Grey grey(Bitmap full) {
        int width = Math.max(1, full.getWidth() / COARSE);
        int height = Math.max(1, full.getHeight() / COARSE);
        int[] pixels = small(full, width, height);
        byte[] luma = new byte[pixels.length];
        for (int i = 0; i < pixels.length; i++) luma[i] = (byte) luma(pixels[i]);
        return new Grey(luma, width, height);
    }

    private static int[] small(Bitmap full, int width, int height) {
        int[] pixels = new int[width * height];
        Bitmap small = Bitmap.createScaledBitmap(full, width, height, true);
        small.getPixels(pixels, 0, width, 0, 0, width, height);
        if (small != full) small.recycle();
        return pixels;
    }

    /**
     * The windows of the app in front, from the top down. A sheet, a menu or a pop-up is often one of its own, and does
     * not have to take the focus. Android leaves out what a dialog makes unreachable.
     */
    private List<AccessibilityNodeInfo> layers(AccessibilityNodeInfo front) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        boolean found = false;
        for (AccessibilityWindowInfo w : ax.getWindows()) {
            if (w.getId() == front.getWindowId()) {
                all.add(front);
                found = true;
            } else if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                AccessibilityNodeInfo root = w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
                if (root != null && String.valueOf(front.getPackageName()).contentEquals(String.valueOf(root.getPackageName()))) all.add(root);
            }
        }
        if (!found) all.add(0, front);
        return all;
    }

    private Look read() throws Refused {
        ax.clearCache();
        AccessibilityNodeInfo root = front();
        Look now = new Look();
        now.serial = ++serial;
        now.motion = motionChanges;
        now.window = root.getWindowId();
        now.app = String.valueOf(root.getPackageName());
        now.windowVersion = windowChanges;
        now.systemPanel = "com.android.systemui".equals(now.app);
        now.notificationPanel = now.systemPanel && SkydiveWindowsKt.notificationPanel(root);
        now.area = area();
        for (AccessibilityNodeInfo layer : now.systemPanel ? List.of(root) : layers(root)) {
            Region covers = new Region();
            AccessibilityWindowInfo window = layer.getWindow();
            if (window == null) covers.set(now.area); else window.getRegionInScreen(covers);
            now.layers.add(covers);
            walk(layer, null, now);
        }
        return now;
    }

    private static int per(int at, int from, int size) { return Math.max(0, Math.min(1000, (at - from) * 1000 / size)); }

    private static String cut(String s, int most) { return s.length() <= most ? s : s.substring(0, most) + "…"; }

    private Rect area() {
        return new Rect(ax.getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds());
    }

    private static String state(AccessibilityNodeInfo n) {
        String state = n.isCheckable() ? n.isChecked() ? "on" : "off" : "";
        if (n.isSelected()) state += " selected";
        if (!n.isEnabled()) state += " disabled";
        return state.trim();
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
            here = new Element(n, box, role(n), look.layers.size() - 1);
            here.state = state(n);
            look.elements.add(here);
        } else if (n.isScrollable()) {
            here = null;
        }
        String words = words(n);
        if (!words.isEmpty()) {
            if (here != null) here.words.add(words);
            else {
                look.texts.add(words);
                look.loose.add(new Loose(box, words, look.layers.size() - 1));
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
        if (n == e.node) e.state = state(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            if (child != null && child.isVisibleToUser() && !child.isClickable() && !child.isLongClickable() && !child.isEditable()
                    && child.getRangeInfo() == null && !child.isScrollable()) {
                if (child.isCheckable()) e.state = child.isChecked() ? "on" : "off";
                say(child, e);
            }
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

    private SharedScreen capture() throws Refused {
        SharedScreen capture = Ride.INSTANCE.getSharedScreen();
        if (capture == null || !capture.isOpen()) throw new Refused("screen sharing ended");
        return capture;
    }

    private SharedScreen shared() throws Refused {
        if (stopped) throw new Refused("stopped by the user");
        return capture();
    }

    private Picture picture(SharedScreen capture, Rect area, long notBefore) throws Exception {
        long t = SystemClock.elapsedRealtime();
        Bitmap full = capture.picture(area.width(), area.height(), notBefore);
        if (full == null) throw new Refused("no matching shared screen frame");
        Bitmap scaled = full;
        try {
            double scale = Math.min(1, Math.sqrt(MOST_PIXELS / ((double) area.width() * area.height())));
            scaled = Bitmap.createScaledBitmap(full, Math.max(1, (int) (area.width() * scale)), Math.max(1, (int) (area.height() * scale)), true);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(1 << 18);
            scaled.compress(Bitmap.CompressFormat.JPEG, 75, jpeg);
            Picture shot = new Picture(Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP), small(full, THUMB_WIDTH, THUMB_HEIGHT), grey(full));
            if (capture != shared()) throw new Refused("screen sharing changed");
            spent("shared_frame", t);
            return shot;
        } finally {
            if (scaled != full) scaled.recycle();
            full.recycle();
        }
    }

    // Acting

    /** Does the steps in order without looking in between; the first one that is refused ends the batch. */
    private void act(JSONObject out, JSONObject in) throws Exception {
        Look on = seen;
        if (on == null || in.getInt("look") != on.serial) throw new Refused("not the screen that was looked at");
        if (on.capture != shared()) throw new Refused("screen sharing changed");
        JSONArray steps = in.getJSONArray("steps");
        long t = SystemClock.elapsedRealtime();
        long begun = t;
        int did = 0;
        // A map or a video goes on without being pressed: then a new picture is no sign that a press did anything.
        Bitmap latest = on.capture.picture(on.area.width(), on.area.height(), 0);
        if (latest != null) {
            out.put("restless", thumb != null && differs(thumb, small(latest, THUMB_WIDTH, THUMB_HEIGHT)));
            latest.recycle();
        }
        try {
            for (; did < steps.length(); did++) {
                AccessibilityNodeInfo root = front();
                if (on.capture != shared()) throw new Refused("screen sharing changed");
                if (root.getWindowId() != on.window || !area().equals(on.area)) throw new Refused("screen changed before the step");
                JSONObject action = steps.getJSONObject(did);
                if (on.systemPanel && (action.has("x") || "enter".equals(action.getString("do")) || "type".equals(action.getString("do"))))
                    throw new Refused("use a named control on the system panel");
                if (action.has("x") && !"zoom".equals(action.getString("do"))) still(on, action);
                begun = SystemClock.elapsedRealtime();
                step(on, action);
                long finished = SystemClock.elapsedRealtime();
                if (!"wait".equals(action.getString("do")) && !(on.notificationPanel && "notifications".equals(action.getString("do"))))
                    frameAfterAction = finished;
            }
        } catch (Refused e) {
            out.put("refused", e.getMessage());
        }
        out.put("did", did);
        spent("act", t);
        if (did == 0) return;
        long since = SystemClock.elapsedRealtime();
        settle(begun, since + 1200);
        spent("settle", since);
    }

    /**
     * Refuses a point where something else is by now, such as another row of a list that went on. Movement elsewhere, a
     * map that turns or a clock, is no reason. Nor is it when two looks led to the same point: what is meant stays there.
     */
    private void still(Look on, JSONObject in) throws Exception {
        int[] at = point(on, in, "x", "y");
        int reach = Math.round(24 * ax.getResources().getDisplayMetrics().density);
        boolean again = refusedAt != null && Math.abs(refusedAt[0] - at[0]) < reach && Math.abs(refusedAt[1] - at[1]) < reach;
        refusedAt = null;
        if (again || on.motion == motionChanges) return;
        Bitmap latest = on.capture.picture(on.area.width(), on.area.height(), 0);
        if (latest == null) return;
        Grey now = grey(latest);
        latest.recycle();
        if (now.width != on.grey.width || now.height != on.grey.height
                || !moved(on.grey.luma, now.luma, now.width, (at[0] - on.area.left) / COARSE, (at[1] - on.area.top) / COARSE, reach / COARSE)) return;
        refusedAt = at;
        throw new Refused("what was there has moved; nothing done");
    }

    private void step(Look on, JSONObject step) throws Exception {
        shared();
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
            case "notifications" -> {
                if (on.notificationPanel) return;
                if (!ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
                    throw new Refused("Android could not open the notification panel");
                long until = SystemClock.elapsedRealtime() + 1400;
                while (SystemClock.elapsedRealtime() < until) {
                    shared();
                    AccessibilityNodeInfo root = ax.getRootInActiveWindow(0);
                    if (root != null && "com.android.systemui".contentEquals(root.getPackageName()) &&
                            SkydiveWindowsKt.notificationPanel(root)) return;
                    SystemClock.sleep(30);
                }
                throw new Refused("the notification panel did not become readable");
            }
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
        long until = SystemClock.elapsedRealtime() + 700;
        String before = steady(e.label());
        for (int calm = 0; calm < 2; ) {
            if (SystemClock.elapsedRealtime() >= until) throw new Moved();
            Rect now = new Rect();
            if (!e.node.refresh()) throw new Moved();
            e.node.getBoundsInScreen(now);
            calm = now.equals(box) ? calm + 1 : 0;
            box.set(now);
            if (calm < 2) SystemClock.sleep(16);
        }
        Element again = new Element(e.node, box, e.role, e.layer);
        say(e.node, again);
        if (!e.node.isVisibleToUser() || !box.intersect(on.area) || !steady(again.label()).equals(before) || !e.state.equals(again.state)) throw new Moved();
        e.box.set(box);
        return e;
    }

    /** The words without what counts up or down in them: a player's time and the seconds of an advertisement make no other button. */
    private static String steady(String label) { return label.replaceAll("\\d+", "0"); }

    /** The smallest element at a point of the screen, in the window that is on top there. */
    private static Element at(Look on, int x, int y) {
        int layer = on.layerAt(x, y);
        Element found = null;
        for (Element e : on.elements)
            if (e.layer == layer && e.box.contains(x, y) && (found == null || found.box.contains(e.box))) found = e;
        return found;
    }

    /** Refuses a point whose words say that it is for the user's own finger, also where Android reports no button. */
    private static void spare(Look on, int x, int y) throws Refused {
        Element e = at(on, x, y);
        if (e != null && OWN_HAND.matcher(e.label()).find()) throw new Refused(LEFT + cut(e.label(), 40));
        int layer = on.layerAt(x, y);
        // Words that cover a good part of the screen describe a page, not a button.
        for (Loose l : on.loose)
            if (l.layer == layer && l.box.contains(x, y) && l.box.height() < on.area.height() / 6 && OWN_HAND.matcher(l.words).find())
                throw new Refused(LEFT + cut(l.words, 40));
    }

    /** Where a finger reaches this element and nothing above it: its middle, or else the largest part that is free. Null if there is none. */
    private int[] exposed(Look on, Element e) {
        Region free = new Region(e.box);
        Region above = new Region();
        for (AccessibilityWindowInfo w : ax.getWindows()) {
            if (w.getId() == e.node.getWindowId()) break;
            w.getRegionInScreen(above);
            free.op(above, Region.Op.DIFFERENCE);
        }
        // What comes later is drawn later: the buttons in a row, or one that floats over it.
        for (Element other : on.elements.subList(on.elements.indexOf(e) + 1, on.elements.size()))
            if (other.layer == e.layer) free.op(other.box, Region.Op.DIFFERENCE);
        if (free.contains(e.box.centerX(), e.box.centerY())) return new int[] {e.box.centerX(), e.box.centerY()};
        Rect best = new Rect();
        Rect part = new Rect();
        for (RegionIterator parts = new RegionIterator(free); parts.next(part); )
            if ((long) part.width() * part.height() > (long) best.width() * best.height()) best.set(part);
        int least = Math.round(8 * ax.getResources().getDisplayMetrics().density);
        return Math.min(best.width(), best.height()) < least ? null : new int[] {best.centerX(), best.centerY()};
    }

    /**
     * Presses like a finger. Android also takes a click for an element, but says yes to it when the app only listens for
     * touches, as maps do, and then nothing happens. That click is left for what no finger reaches, and never comes in addition.
     */
    private void tap(Look on, JSONObject in, boolean hold) throws Exception {
        Element e;
        int[] at;
        boolean touch = !on.systemPanel;
        if (in.has("id")) {
            e = element(on, in);
            at = touch ? exposed(on, e) : null;
            touch = at != null;
            if (at == null) at = new int[] {e.box.centerX(), e.box.centerY()};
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
        shared();
        if (front().getWindowId() != on.window) throw new Moved();
        if (touch) {
            gesture(stroke(at[0], at[1], at[0], at[1], hold ? Math.max(700, ViewConfiguration.getLongPressTimeout() + 200) : 45));
            return;
        }
        int action = hold ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        if (!e.node.isEnabled() || !(hold ? e.node.isLongClickable() : e.node.isClickable()) || !e.node.performAction(action))
            throw new Refused(on.systemPanel ? "the named system control did not accept the press" : "something covers it, and it did not accept the press");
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
        shared();
        e.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle text = new Bundle();
        shared();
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
        // A sheet on top that scrolls is what he looks at, also when it is at its end.
        if (!on.systemPanel) for (AccessibilityNodeInfo layer : layers(root))
            if (list(layer, on.area, upright, null, new Rect()) != null) {
                root = layer;
                break;
            }
        // A list knows its end, and the frame around it may have reached its own before; a map or a game only takes the finger.
        if (on.systemPanel) {
            shared();
            AccessibilityAction action = onward ? AccessibilityAction.ACTION_SCROLL_FORWARD : AccessibilityAction.ACTION_SCROLL_BACKWARD;
            AccessibilityNodeInfo target = list(root, on.area, upright, action, list);
            if (target == null || !target.performAction(action.getId())) throw new Refused("the system panel could not be scrolled");
            return;
        }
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
        shared();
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
        shared();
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
