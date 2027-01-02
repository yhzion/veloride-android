package inc.fun.joyride.skydive;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.GestureResultCallback;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.InputMethod;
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
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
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
    /** Small controls are read and pointed at far better in a large picture. Beyond 4096 cells of 28 by 28 it was no better; a server shrinks what its model does not take in. */
    private static final double MOST_PIXELS = 4096 * 28 * 28;
    /** How much smaller the picture is that tells whether something still stands where it was seen. */
    private static final int COARSE = 4;
    /** What these words name cannot be taken back or reaches other people: left to the user's own finger. */
    private static final String OWNER_VERBS = "delete|remove|erase|reset|discard|send|call|pay|buy|purchase|order|transfer|uninstall|share|post|publish|upload|agree|accept|allow|subscribe|submit|donate|checkout|logout|signout";
    private static final String BETWEEN = "[\\s\\p{Z}·•\\p{Cf}]+";
    private static final String LETTER_VERBS = java.util.Arrays.stream(OWNER_VERBS.split("[|]"))
            .map(word -> String.join(BETWEEN, word.split(""))).collect(Collectors.joining("|"));
    private static final Pattern OWN_HAND = Pattern.compile(
            "삭제|제거|초기화|재설정|비우기|버리기|저장 ?안 ?함|저장하지 않|보내|발송|전송|전화 ?걸기|통화|결제|구매|주문|송금|이체|신청|로그아웃|탈퇴|공유|게시|업로드|동의|수락|허용"
                    + "|지불|예약 ?(?:하기|해|완료|신청)|(?:바로|지금|즉시|다시) ?(?:사기|납부|지급|입금|출금)|^사기$|(?:밀어서|슬라이드하여|끌어서) ?(?:확인|완료|승인|확정)"
                    + "|\\b(?:pay ?now|book now|reserve now|(?:slide|swipe|drag) to (?:confirm|approve|accept))\\b"
                    + "|(?:댓글|답글|답장|문의|후기|리뷰) ?(?:등록|남기기|작성 ?완료|올리기)|제출|작성 ?완료|예약 ?확정|(?:구독|입찰|응찰|후원|기부|호출|충전|결제|예매|발권|송금|납부|환불) ?하기|무료 ?체험 ?시작|택시 ?(?:호출|부르기)"
                    + "|\\b(?:" + OWNER_VERBS + "|" + LETTER_VERBS + "|don.t save|log out|sign out|place bid|check out)\\b",
            Pattern.CASE_INSENSITIVE);
    /** The same words where they need not name what a press does: a way to order that lists are filtered by, what is over, what a card tells. */
    private static final Pattern NO_ACT = Pattern.compile(
            "(?:포장|배달|매장|픽업|방문|전화) ?주문(?! ?(?:하기|하고|할|해|합|완료|접수|확정|확인|진행|넣기|서))|최소 ?주문(?: ?금액)?|주문 ?제작|재(?:구매|주문)율|공동 ?구매"
                    + "|(?:주문|구매|결제|지불|통화|송금|이체|전송|신청) ?(?:내역|목록|기록|이력|현황|조회|많은 ?순)|구매 ?(?:후기|평|리뷰)|결제 ?가능|만나서 ?결제"
                    + "|(?:주문|구매) ?(?:가능|시(?![가-힣])|하면|하신)|(?:주문|구매)(?:수|량|자|건수)? ?\\d[\\d.,]* ?(?:[만천](?! ?원) ?\\+?|\\+|건|회|명|이상)"
                    + "|\\d[\\d.,]* ?(?:[만천]\\+?|[만천]?명)(?: ?이상)?이? ?구매(?:했어요|함|중)?(?! ?하)"
                    + "|\\b(?:order|purchase|call|transfer) (?:history|log|list|details?)\\b|\\bsort order\\b",
            Pattern.CASE_INSENSITIVE);
    /** Rejoin separately drawn letters, not the last syllable of one word with the first of the next. */
    private static final Pattern SPLIT_WORD = Pattern.compile("(?<![가-힣A-Za-z])(?:[가-힣A-Za-z][\\s\\p{Z}·•\\p{Cf}]+)+[가-힣A-Za-z](?=(?:하기|하기로|하세요|하고|해|완료|확인|기|세요)?(?![가-힣A-Za-z]))");
    private static final Pattern SEPARATOR = Pattern.compile("[\\s\\p{Z}·•\\p{Cf}]+");
    private static final Pattern POSSIBLE_PURCHASE = Pattern.compile("(?<![가-힣A-Za-z0-9])사[\\s\\p{Z}·•\\p{Cf}]*기(?![가-힣A-Za-z0-9])|결재");
    private static final Pattern PRICE = Pattern.compile("(?:\\b[A-Z]{1,3})?[₩￦$€¥]\\s?\\d[\\d.,]*(?:\\s?(?:USD|KRW)\\b)?|\\d[\\d.,]*\\s?(?:[십백천만억]*\\s?원|(?:USD|KRW)\\b)", Pattern.CASE_INSENSITIVE);
    /** What stands beside a price without giving a name to anything. */
    private static final Pattern PRICED = Pattern.compile("(?<![가-힣])(?:총액?|합계|금액|가격|할인가|정가|최저가|특가|최대|최소|[월년연주일]|부터|까지|버튼|포함|별도|부가세|배송비)(?![가-힣])"
            + "|\\b(?:month(?:ly)?|mo|week(?:ly)?|wk|year(?:ly)?|yr|per|total|from|only|vat|button)\\b", Pattern.CASE_INSENSITIVE);
    /** An action on a price or an order. A condition such as free cancellation is not itself a cancellation. */
    private static final Pattern ACT = Pattern.compile("(?<!무료 )취소(?! 가능)|지우|철회|환불|확정|접수|승인|등록|올리기|요청|시작|계속|납부|입금|출금|채우기|충전(?!기| ?케이블)|매수|매도|호출|부르기|발권|구독(?!자)|입찰|응찰|체험|^대여 ?\\d|에 ?대여|예매|정기 ?후원|(?:하기|받기|할게요|하세요)(?![가-힣])"
            + "|\\b(?:rent|confirm|request|reserve|unlock|renew|deposit|withdraw|tip|redeem|trial|go premium|cancel|refund|clear|upgrade|bid|top ?up|start(?! with)|continue)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern POSSIBLE_ACT = Pattern.compile("구독|발권|입찰|납부|출금|입금|충전|호출|체험|등록|답장|답글|댓글|남기기|올리기|\\b(?:reply|comment|reserve|renew|bid|trial)\\b", Pattern.CASE_INSENSITIVE);
    /** A way to order that a list is filtered by, and nothing else: the owner has left these to Joy. */
    private static final Pattern FILTER = Pattern.compile("(?:포장|배달|매장|픽업|방문) ?주문(?: ?가능)?");
    /** From one price to another: a choice, since nothing costs both. */
    private static final Pattern RANGE = Pattern.compile("\\d ?[십백천만억]*원?\\s?[~∼〜–-]\\s?[₩￦$€¥]?\\d");
    /** Whose finger a press is for: {@link #ASK} where the words alone do not tell, and somebody has to say that it is harmless. */
    static final int JOY = 0, ASK = 1, OWNER = 2;
    /** Beside a field, these give what is typed there to somebody. */
    private static final Pattern SENDS = Pattern.compile("보내|전송|발송|등록|답장|답글|댓글|작성 ?완료|남기기|게시|올리기|제출|공유|신청|주문(?! ?제작)|결제|구매|송금|이체|\\b(?:send|reply|comment|submit|post|publish|share|pay|order|buy|transfer)\\b", Pattern.CASE_INSENSITIVE);
    /** These actions are not ordinary taps. Even a bare confirmation or an ambiguous price stays with the owner. */
    private static final Pattern CONFIRMS = Pattern.compile("확인|확정|승인|완료|제출|보내|지불|납부|체크아웃|\\b(?:confirm(?:ation)?|submit|payment|check ?out|ok|yes|done|approve|authorize)\\b", Pattern.CASE_INSENSITIVE);
    private static final long WAIT_MS = 5000;
    private static final String LEFT = "left to the user's own hand: ";

    /** Goes on by itself once pressed; a second press would start it for something else. */
    private static final Pattern ONCE = Pattern.compile("설치|install", Pattern.CASE_INSENSITIVE);
    /** How long a message stays. */
    private static final long MESSAGE_MS = 6500;
    /** How long a request waits while its user has this app open. */
    private static final long ASIDE_MS = 30_000;

    private final SkydiveWindows ax;
    /** Told when the screen is read and when a password field is met there; never waited for. */
    private final CleanCheck clean;
    private final Object changed = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private SkydiveOverlays overlays; // main thread only
    private boolean pressedOnce;
    /** Words that were found to be harmless although they tell of a price or an order. */
    private final Set<String> cleared = new HashSet<>();
    /** What the keyboard was told about the field that was left for the one that is typed into. */
    private EditorInfo stale;
    private long lastEvent;
    private long lastMotion;
    private volatile int motionChanges;
    private volatile int windowChanges;
    // A nonfocused IME can appear, move or disappear without changing the active window.
    private volatile int windowListChanges;
    private volatile long lastWindowAt;
    private long frameAfterAction;
    /** Only armed at input dispatch, never while planning, validating a target or waiting. */
    private volatile StepToast toast;
    private volatile ScrollTrace scrollTrace;
    private int serial;
    private Look seen;
    /** The picture that the next one is compared with, very small, and how much of it had changed by itself before a press, in thousandths. */
    private int[] thumb;
    private int moving;
    /** Where the cursor points, and where the last press of this step went and when. */
    private volatile int[] cursor;
    private int[] pressed;
    private long pressedAt;
    private Around around;
    /** Where a press was refused because something moved there, and in which window; the one before is that of the step just before. */
    private int[] refusedAt;
    private int[] refusedBefore;
    private volatile boolean stopped = true;
    /** Counts what was said and begun since, so that the end of one message closes nothing newer. Main thread only. */
    private int told;
    private JSONObject ms;
    /** The ticket of the voice order under way; null for every other order. */
    private DispatchGate.Ticket order;
    /** Set only inside a single synchronized text order. Also covers the readback inside an act. */
    private String avoid;
    /** Input of the step under way has gone to the phone. */
    private boolean delivered;
    /** When the first input of this order went to the phone; 0 before. */
    private volatile long inputAt;
    /** What came of an interrupted order is being looked at: once, without waiting, and the hold does not end that. */
    private boolean observing;
    private static final String INTERRUPTED = "interrupted after input was sent";

    private static class Refused extends Exception {
        private static final long serialVersionUID = 1;
        Refused(String why) { super(why); }
    }

    /** A hold or a stop overtook the order: no failure of it. A kind of refusal, so that a contact that is down is released. */
    private static final class Held extends Refused {
        private static final long serialVersionUID = 1;
        Held() { super("held"); }
    }

    /** Refused as long as nobody has said that a press on these words is harmless. */
    private static final class Doubt extends Refused {
        private static final long serialVersionUID = 1;
        final String words;
        Doubt(String words) {
            super(LEFT + cut(words, 40));
            this.words = words;
        }
    }

    private static final class Moved extends Refused {
        private static final long serialVersionUID = 1;
        Moved() { super("element moved; nothing done"); }
    }

    /** The place of a node in its window: the one around it, and its turn when that one is drawn, or 0 if Android does not tell. */
    private record Spot(Spot parent, int depth, int turn) {}

    private static final class Element {
        final AccessibilityNodeInfo node;
        final Rect box;
        final String role;
        /** Which window of the look it is in; 0 is the top. */
        final int layer;
        /** The element around it, if any. */
        final Element around;
        final Spot spot;
        final List<String> words = new ArrayList<>();
        String state = "";
        String wheelValue;
        String context = "";

        Element(AccessibilityNodeInfo node, Rect box, String role, int layer, Element around, Spot spot) {
            this.node = node;
            this.box = box;
            this.role = role;
            this.layer = layer;
            this.around = around;
            this.spot = spot;
        }

        void addWords(String text) {
            if ((text.length() == 1 && Character.isLetter(text.charAt(0))) || !words.contains(text)) words.add(text);
        }

        void picked(AccessibilityNodeInfo child, String value, boolean partOfLabel) {
            if (value.isEmpty() || !(child.isEditable() || String.valueOf(child.getClassName()).endsWith("EditText"))) return;
            wheelValue = value;
            if (!partOfLabel && words.isEmpty()) words.add(value);
            state = (state + " value " + value).trim();
        }

        String label() { return String.join(" · ", words); }

        String head() { return words.isEmpty() ? "" : words.get(0); }

        boolean inside(Element other) {
            for (Element e = around; e != null; e = e.around) if (e == other) return true;
            return false;
        }
    }

    /** Words with no clickable owner. Their position in the tree can still identify their row. */
    private record Loose(Rect box, String words, int layer, Spot spot) {}

    /** The brightness of a picture, {@link #COARSE} times smaller. */
    private record Grey(byte[] luma, int width, int height) {}

    /** The place around a press as it was right before it, with the cursor still at {@code from}. */
    private record Around(Rect box, int[] pixels, Rect area, int[] at, int[] from, long when) {}

    /** A window can be covered by another app, the keyboard or a system window, none of which is a target. */
    private record Layer(AccessibilityNodeInfo root, Region covers, Region exposed) {}

    /** Values copied from all interactive windows, including those outside the target app. */
    record WindowMark(int id, int type, int layer, boolean active, boolean focused, boolean visible, Region covers) {}

    record WindowSnapshot(int version, int front, List<WindowMark> entries) {
        boolean changed(WindowSnapshot paired, int currentVersion) {
            return version != currentVersion || !equals(paired);
        }

        KeyboardState keyboard(boolean incomplete, WindowSnapshot paired, int currentVersion) {
            boolean found = false, ime = false;
            boolean complete = !incomplete && !entries.isEmpty();
            Set<Integer> ids = new HashSet<>();
            int focused = 0;
            for (WindowMark w : entries) {
                // Some system windows report an unknown type (-1). Such a window is not an input method.
                if (w.id < 0 || w.type == 0 || w.type < -1 || w.layer < 0 || !ids.add(w.id) || !w.visible || w.active != (w.id == front)) complete = false;
                if (w.focused && ++focused > 1) complete = false;
                if (w.id == front && w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) found = true;
                if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && w.visible) ime = true;
            }
            return KeyboardState.observed(found, complete, ime, changed(paired, currentVersion));
        }

        boolean canDismiss(KeyboardState seen, boolean incomplete, WindowSnapshot live, int currentVersion) {
            return seen == KeyboardState.SHOWN && live.entries.stream().anyMatch(w -> w.id == front && w.focused)
                    && live.keyboard(incomplete, this, currentVersion) == KeyboardState.SHOWN;
        }
    }

    static final class KeyboardRereads {
        private int count;
        private boolean stable;

        boolean next(KeyboardState seen, WindowSnapshot before, WindowSnapshot after, int currentVersion) {
            if (seen != KeyboardState.UNKNOWN || count >= 3) return false;
            boolean changed = before.changed(after, currentVersion);
            if (!changed && stable) return false;
            count++;
            if (!changed) stable = true;
            return true;
        }
    }

    /** Keep the list even at its end. Only words in this list, not in a list inside it, tell how far it got. */
    private static final class Pane {
        final AccessibilityNodeInfo node;
        final Pane parent;
        final Spot spot;
        final Rect box;
        final Region exposed;
        final Set<String> rows = new LinkedHashSet<>();
        final Set<String> nestedRows = new LinkedHashSet<>();
        final boolean up, down, left, right;
        private boolean vertical, horizontal;

        Pane(AccessibilityNodeInfo node, Pane parent, Rect bounds, Look look, Spot spot) {
            this.spot = spot;
            this.node = node;
            this.parent = parent;
            box = new Rect(bounds);
            if (!box.intersect(parent == null ? look.area : parent.box)) box.setEmpty();
            exposed = new Region(parent == null ? look.layers.get(look.layers.size() - 1).exposed : parent.exposed);
            exposed.op(box, Region.Op.INTERSECT);
            List<AccessibilityAction> can = node.getActionList();
            up = can.contains(AccessibilityAction.ACTION_SCROLL_UP) || can.contains(AccessibilityAction.ACTION_PAGE_UP);
            down = can.contains(AccessibilityAction.ACTION_SCROLL_DOWN) || can.contains(AccessibilityAction.ACTION_PAGE_DOWN);
            left = can.contains(AccessibilityAction.ACTION_SCROLL_LEFT) || can.contains(AccessibilityAction.ACTION_PAGE_LEFT);
            right = can.contains(AccessibilityAction.ACTION_SCROLL_RIGHT) || can.contains(AccessibilityAction.ACTION_PAGE_RIGHT);
            vertical = up || down;
            horizontal = left || right;
            if (!vertical && !horizontal) {
                AccessibilityNodeInfo.CollectionInfo grid = node.getCollectionInfo();
                if (grid != null) {
                    vertical = grid.getColumnCount() == 1 && grid.getRowCount() > 1;
                    horizontal = grid.getRowCount() == 1 && grid.getColumnCount() > 1;
                }
            }
        }

        long size() { return (long) box.width() * box.height(); }

        /** The contents of a page do not establish which way its container moves. */
        boolean known() { return vertical || horizontal; }
        boolean along(boolean upright) { return !known() || (upright ? vertical : horizontal); }

        boolean behind(Pane other) {
            return !inside(other) && !other.inside(this) && over(spot, other.spot) < 0;
        }

        boolean can(boolean upright, boolean onward) {
            if (!node.isEnabled()) return false;
            if (upright && (up || down)) return onward ? down : up;
            if (!upright && (left || right)) return onward ? right : left;
            return node.getActionList().contains(onward ? AccessibilityAction.ACTION_SCROLL_FORWARD : AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        boolean inside(Pane other) {
            for (Pane p = parent; p != null; p = p.parent) if (p == other) return true;
            return false;
        }
    }

    private static final class Look {
        final long at = SystemClock.elapsedRealtime();
        int serial;
        int window;
        int motion;
        int windowVersion;
        WindowSnapshot snapshot;
        KeyboardState keyboard = KeyboardState.UNKNOWN;
        boolean systemPanel;
        boolean notificationPanel;
        boolean truncated;
        String app;
        Rect area;
        SharedScreen capture;
        long frameAfter;
        Grey grey;
        /** What each window of the app covers, from the top down. */
        final List<Layer> layers = new ArrayList<>();
        final List<Pane> panes = new ArrayList<>();
        final List<Integer> windows = new ArrayList<>();
        boolean incomplete;
        boolean partialWindows;
        long deadline;
        final List<Element> elements = new ArrayList<>();
        final Set<String> texts = new LinkedHashSet<>();
        final List<Loose> loose = new ArrayList<>();

        /** The window on top at a point; -1 if none says that it is there. */
        int layerAt(int x, int y) {
            for (int i = 0; i < layers.size(); i++) if (layers.get(i).covers.contains(x, y)) return i;
            return -1;
        }
    }

    Hands(SkydiveWindows ax, CleanCheck clean) {
        this.ax = ax;
        this.clean = clean;
    }

    /** The first toast following this particular input. Accessibility events use uptime, not elapsed real time. */
    static final class StepToast {
        private final String app;
        private final long sent;
        private volatile String text;

        StepToast(String app, long sent) {
            this.app = app;
            this.sent = sent;
        }

        void notice(CharSequence source, CharSequence kind, boolean notification, long at, long now, List<CharSequence> words) {
            if (text != null || notification || source == null || !app.contentEquals(source) || kind == null || !Toast.class.getName().contentEquals(kind)
                    || at < sent || at > now || now - sent > 2000) return;
            for (CharSequence word : words) if (word != null && !word.toString().isBlank()) {
                text = cut(word.toString().strip().replaceAll("\\s+", " "), 200);
                break;
            }
        }

        String take(String front) {
            String once = text;
            text = null;
            return app.equals(front) ? once : null;
        }
    }

    /** A drag attempted on a directionless child can instead move its parent. Credit only a source on that route. */
    private static final class ScrollTrace {
        final Pane target;
        final boolean upright;
        final long start = SystemClock.uptimeMillis();
        volatile Pane moved;

        ScrollTrace(Pane target, boolean upright) {
            this.target = target;
            this.upright = upright;
        }

        void notice(AccessibilityEvent event) {
            if (event.getEventTime() < start || event.getWindowId() != target.node.getWindowId()) return;
            if ((upright ? event.getScrollDeltaY() : event.getScrollDeltaX()) == 0 &&
                    (upright ? event.getScrollDeltaX() : event.getScrollDeltaY()) != 0) return;
            AccessibilityNodeInfo source = event.getSource();
            if (source == null) return;
            for (Pane p = target; p != null; p = p.parent) {
                if (p.along(upright) && p.node.equals(source)) {
                    moved = p;
                    return;
                }
            }
        }
    }

    private void dispatched() { toast = new StepToast(seen.app, SystemClock.uptimeMillis()); }

    private boolean gave() { return order != null && !order.valid(); }

    /** Ends waiting and reading for an order that was overtaken. */
    private void interrupted() throws Held {
        if (!observing && gave()) throw new Held();
    }

    /** The last word before a call that changes something on the phone. Nothing that waits may come between the two. */
    private void grant() throws Held {
        if (avoid != null) {
            ax.clearCache();
            AccessibilityNodeInfo root = ax.getRootInActiveWindow(0);
            if (stopped || root == null || root.getPackageName() == null || avoid.contentEquals(root.getPackageName())) throw new Held();
        }
        if (order != null && !order.grant()) throw new Held();
    }

    /** {@link #grant} for input that counts as done, unlike moving the focus, the caret or out of this app. */
    private void deliver() throws Held {
        grant();
        delivered = true;
        if (inputAt == 0) inputAt = SystemClock.elapsedRealtime();
    }

    /** For what is only shown: dropped if the order was overtaken before the main thread came to it. */
    private void post(Runnable work) {
        DispatchGate.Ticket ticket = order;
        main.post(() -> { if (ticket == null || ticket.grant()) work.run(); });
    }

    /**
     * Runs {@code work} on the main thread and waits for it; what it throws, or a post that is not taken, is thrown
     * here. For a voice order it is granted there, or never runs.
     */
    private void onMain(Runnable work) throws Exception {
        Executor queue = DispatchGate.posting(main::post);
        if (order == null) DispatchGate.runOn(queue, work);
        else if (!order.handOff(queue, work)) throw new Held();
    }

    void happened(AccessibilityEvent event) {
        ScrollTrace trace = scrollTrace;
        if (trace != null && event.getEventType() == AccessibilityEvent.TYPE_VIEW_SCROLLED) trace.notice(event);
        if (event.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            StepToast step = toast;
            if (step != null) step.notice(event.getPackageName(), event.getClassName(), event.getParcelableData() != null,
                    event.getEventTime(), SystemClock.uptimeMillis(), event.getText());
            return; // Neither a toast nor an ordinary notification moved a control.
        }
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
                    event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                int changes = event.getWindowChanges();
                if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                        (changes & (AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED)) != 0) {
                    windowChanges++;
                    lastWindowAt = lastEvent;
                } else if ((changes & (AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_REMOVED
                        | AccessibilityEvent.WINDOWS_CHANGE_BOUNDS | AccessibilityEvent.WINDOWS_CHANGE_LAYER)) != 0) {
                    lastWindowAt = lastEvent;
                }
                windowListChanges++;
            }
            changed.notifyAll();
        }
    }

    /** When a window last came, went or got the focus, in {@link SystemClock#elapsedRealtime()}. */
    long movedAt() { return lastWindowAt; }

    /** Nothing is touched any more from now on, also not by a batch that is under way. */
    void halt() {
        stopped = true;
        synchronized (changed) { changed.notifyAll(); }
    }

    /** Joy shakes his head: he heard something and takes it for nothing that was said to him. */
    void pass() { main.post(() -> { if (overlays != null) overlays.pass(); }); }

    /** Shows {@code words} while a reply is checked; null takes them away again. */
    void checking(String words) {
        if (overlays != null && (words == null || !stopped)) overlays.checking(words);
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
        cursor = null;
        boolean pill = false;
        try { pill = own != null && own.showEndPill(message); }
        catch (RuntimeException e) { Log.w(TAG, "could not show the end message", e); }
        if (!pill) Toast.makeText(ax, message, Toast.LENGTH_SHORT).show();
    }

    @Override public void close() {
        stop();
    }

    synchronized JSONObject ask(JSONObject in) {
        return carryOut(in, null);
    }

    synchronized JSONObject askText(JSONObject in, String client) {
        avoid = client;
        try { return carryOut(in, null); }
        finally { avoid = null; }
    }

    /**
     * A voice order: once {@code ticket} is overtaken nothing more of it reaches the phone. The answer then has
     * {@code held} and {@code did}, the number of steps that went, and what is known of what came of those.
     */
    synchronized JSONObject ask(JSONObject in, DispatchGate.Ticket ticket) {
        return carryOut(in, Objects.requireNonNull(ticket));
    }

    private JSONObject carryOut(JSONObject in, DispatchGate.Ticket ticket) {
        order = ticket;
        delivered = false;
        inputAt = 0;
        observing = false;
        ms = new JSONObject();
        long start = SystemClock.elapsedRealtime();
        JSONObject out = new JSONObject();
        try {
            try {
                interrupted();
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
                        Look before = seen;
                        Pane scrolled = act(out, in);
                        // A conditional wait returned the very observation that met the condition.
                        if (out.has("look")) break;
                        // Nothing went: whoever held it looks again when he may go on.
                        if (out.has("held") && out.getInt("did") == 0) break;
                        observing = out.has("held");
                        if (out.getInt("did") > 0 && own()) out.put("self", true);
                        else try {
                            try {
                                after(before, scrolled, in, out);
                            } catch (Held e) {
                                out.put("held", true);
                                observing = true;
                                if (out.getInt("did") > 0) after(before, scrolled, in, out);
                            }
                        } catch (Exception e) {
                            // What was done stays done, also when nobody saw what came of it.
                            if (out.getInt("did") == 0) throw e;
                            out.put("unseen", String.valueOf(e.getMessage()));
                        }
                    }
                    case "start" -> {
                        capture();
                        begin();
                        if (avoid == null) leave();
                        if (in.optBoolean("look", true)) look(out);
                    }
                    case "greet" -> {
                        capture();
                        greet();
                        leave();
                    }
                    case "ready" -> post(() -> { if (overlays != null) overlays.ready(); });
                    case "say" -> say(in.getString("text"), in.optBoolean("stay"));
                    case "end" -> { if (!in.optBoolean("stay")) post(this::closeOverlays); }
                    default -> throw new Refused("unknown op");
                }
            } catch (Held e) {
                out = new JSONObject().put("held", true).put("did", delivered ? 1 : 0);
                if (delivered) out.put("unseen", INTERRUPTED);
            } catch (Refused | JSONException e) {
                out = new JSONObject().put("error", e.getMessage());
            } catch (Exception e) {
                Log.w(TAG, "failed", e);
                out = new JSONObject().put("error", e.toString());
            }
            ms.put("device_total", SystemClock.elapsedRealtime() - start);
            if (inputAt != 0) ms.put("since_input", SystemClock.elapsedRealtime() - inputAt);
            return out.put("ms", ms);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        } finally {
            order = null;
            toast = null;
            scrollTrace = null;
        }
    }

    /** A fresh look after the steps, and what it tells of what they did. */
    private void after(Look before, Pane scrolled, JSONObject in, JSONObject out) throws Exception {
        look(out);
        ScrollTrace trace = scrollTrace;
        Pane moved = trace == null ? null : trace.moved;
        if (scrolled != null && moved != null) scrolled = moved;
        if (scrolled != null) for (Pane next : seen.panes) if (next.node.equals(scrolled.node)) {
            if (moved != null) {
                scrolled.rows.addAll(scrolled.nestedRows);
                next.rows.addAll(next.nestedRows);
            }
            out.put("scroll", new JSONObject().put("list", next.node.getWindowId() + ":" + next.node.hashCode())
                    .put("before", new JSONArray(scrolled.rows)).put("after", new JSONArray(next.rows)));
            break;
        }
        if (out.getInt("did") == 1) checkResult(before, seen, in.getJSONArray("steps").getJSONObject(0), out);
        if (toast != null && out.getInt("did") > 0 && !out.has("refused")) out.put("toast", toast.take(out.getString("package")));
    }

    /** A new request: Joyride's cursor appears, or stays where it is, and what an earlier one said is gone before the first picture. */
    private void begin() throws Exception {
        pressedOnce = false;
        stopped = false;
        forget();
        boolean[] redraw = new boolean[1];
        boolean quiet = avoid != null;
        onMain(() -> {
            if (overlays != null && overlays.getQuiet() != quiet) closeOverlays();
            if (overlays == null) overlays = new SkydiveOverlays(ax, MESSAGE_MS, quiet);
            told++;
            redraw[0] = overlays.begin();
        });
        // A message that was up is still in the picture until the next frames are drawn.
        if (redraw[0]) SystemClock.sleep(50);
    }

    /** What an earlier request saw and did is compared with nothing of the next one. */
    private void forget() {
        thumb = null;
        moving = 0;
        around = null;
        refusedAt = null;
    }

    /** A voice session opens: Joyride's cursor comes up with "Connecting..." and waits for a "ready" op. */
    private void greet() throws Exception {
        pressedOnce = false;
        stopped = false;
        forget();
        onMain(() -> {
            told++;
            if (overlays != null && overlays.getQuiet()) closeOverlays();
            if (overlays == null) overlays = new SkydiveOverlays(ax, MESSAGE_MS, false); else overlays.connect();
        });
    }

    private void say(String text, boolean stay) throws Exception {
        Runnable announce = () -> {
            if (overlays == null) return;
            SkydiveOverlays own = overlays;
            own.announce(text);
            int mine = ++told;
            if (stay) return;
            main.postDelayed(() -> {
                if (overlays == own && told == mine) closeOverlays();
            }, MESSAGE_MS + 200);
        };
        // A voice reply is waited for, so that one dropped by a hold is not taken for said.
        if (order == null) main.post(announce); else onMain(announce);
    }

    private void closeOverlays() {
        cursor = null;
        if (overlays != null) overlays.close();
        overlays = null;
    }

    private void point(float x, float y, boolean press, long travel) {
        cursor = new int[] {Math.round(x), Math.round(y)};
        post(() -> { if (overlays != null) overlays.point(x, y, press, travel); });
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
            interrupted();
            if (stepAside()) began = SystemClock.elapsedRealtime();
            AccessibilityNodeInfo root = ax.getRootInActiveWindow(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
            AccessibilityWindowInfo window = root == null ? null : root.getWindow();
            String app = root == null ? "" : String.valueOf(root.getPackageName());
            boolean own = app.equals(ax.getPackageName());
            if (app.equals(avoid)) throw new Refused("the calling app is in front");
            if (window != null && !own && SkydiveWindowsKt.navigationAllowed(window.getType(), app, root)) return root;
            // While a screen is being built, its window or its content is missing for a moment.
            long waited = SystemClock.elapsedRealtime() - began;
            if (window == null && waited > 1500) throw new Refused(hidden()
                    ? "left to the user's own hand: a window kept from this assistant is in front" : "nothing readable in front");
            if (window != null && !own && waited > 500) throw new Refused("left to the user's own hand: a system prompt is in front");
            SystemClock.sleep(30);
        }
    }

    /** Android keeps the content of some windows from this service, permission dialogs among them, but not the window. */
    private boolean hidden() {
        for (AccessibilityWindowInfo window : ax.getWindows())
            if (window.isActive() && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && window.getRoot() == null) return true;
        return false;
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
            interrupted();
            if (stopped) throw new Refused("stopped by the user");
            if (!own()) return waited;
            if (observing || SystemClock.elapsedRealtime() - began > ASIDE_MS) throw new Refused("this assistant's own screen is in front");
            SystemClock.sleep(50);
        }
    }

    /** Leaves this app, where a request was typed. */
    private void leave() throws Refused {
        if (!own()) return;
        shared();
        grant();
        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        long until = SystemClock.elapsedRealtime() + 2000;
        while (ax.getRootInActiveWindow(0) == null || own()) {
            interrupted();
            if(SystemClock.elapsedRealtime() > until) throw new Refused("the home screen did not come up");
            SystemClock.sleep(30);
        }
    }

    private void look(JSONObject out) throws Exception {
        look(out, null);
    }

    private void look(JSONObject out, Look observed) throws Exception {
        // While one screen follows another, the words and the picture do not fit together for a moment.
        KeyboardRereads rereads = new KeyboardRereads();
        for (long until = SystemClock.elapsedRealtime() + (observing ? 0 : 4000); ; SystemClock.sleep(50)) {
            SharedScreen capture = shared();
            Look now = observed == null ? read(MAX_ELEMENTS) : observed;
            now.capture = capture;
            now.frameAfter = Math.max(lastWindowAt, frameAfterAction);
            if (avoid != null) onMain(() -> capture.enterHandoffWindow(now.window, now.snapshot.version));
            Picture shot = picture(capture, now.area, now.frameAfter);
            if (observed == null) ax.clearCache();
            AccessibilityNodeInfo live = observed == null ? front() : currentRoot(observed);
            WindowSnapshot after = snapshot(windowListChanges, live.getWindowId(), now.area, listedWindows());
            if (avoid != null && after.entries.stream().anyMatch(w ->
                    w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.id != now.window)) {
                throw new Refused("another application window is visible");
            }
            if (shot == null || live.getWindowId() != now.window || !now.app.equals(String.valueOf(live.getPackageName()))
                    || (avoid != null && now.snapshot.version != windowListChanges)
                    || now.windowVersion != windowChanges || !area().equals(now.area)) {
                if (observed == null && SystemClock.elapsedRealtime() < until) continue;
                throw new Refused(shot == null ? "no matching shared screen frame" : "screen changed while looking");
            }
            int listVersion = windowListChanges;
            now.keyboard = now.snapshot.keyboard(now.incomplete || now.partialWindows || !live.isVisibleToUser(), after, listVersion);
            // A condition must return the very observation that met it. Never replace it with a later one.
            if (observed == null && now.keyboard == KeyboardState.UNKNOWN && SystemClock.elapsedRealtime() < until
                    && rereads.next(now.keyboard, now.snapshot, after, listVersion)) continue;
            now.grey = shot.grey;
            seen = now;
            shared();
            out.put("look", now.serial).put("app", appLabel(now.app)).put("package", now.app).put("image", shot.jpeg)
                    .put("at", now.at).put("window", now.window).put("windows", new JSONArray(now.windows))
                    .put("notificationPanel", now.notificationPanel)
                    .put("repainted", thumb != null && changed(thumb, shot.thumb) > COVERED)
                    .put("restless", thumb != null && moving > COVERED && changed(thumb, shot.thumb) <= moving + Math.max(100, moving / 2));
            // A choice in a list may only get another colour.
            if (thumb != null && around != null && around.area.equals(now.area) && changed(thumb, shot.thumb) <= COVERED) out.put("nearby", nearby(capture, around));
            thumb = shot.thumb;
            moving = 0;
            around = null;
            tell(now, out);
            return;
        }
    }

    private static List<Element> alike(Look look, Element e) {
        boolean narrow = e.box.width() * 2 < look.area.width();
        // Of all the "add" in a column one may be called "remove": whose that is matters just as much.
        return look.elements.stream().filter(o -> o != e && o.layer == e.layer
                && (o.head().equals(e.head()) || narrow && o.role.equals(e.role) && inColumn(o.box, e.box))).collect(Collectors.toList());
    }

    /** What tells elements with the same name, or with none, from each other. */
    private static Map<Element, String> besides(Look look) {
        Map<Element, String> all = new IdentityHashMap<>();
        Map<Element, List<Element>> groups = new IdentityHashMap<>();
        for (Element e : look.elements) {
            List<Element> alike = alike(look, e);
            if (alike.isEmpty() && !e.head().isEmpty()) continue;
            String words = beside(look, e, alike);
            // Keep even a duplicated context on an unnamed control: choosing one of those by number is unsafe.
            if (e.head().isEmpty()) e.context = words; else groups.put(e, alike);
            all.put(e, cut(words, 50));
        }
        // The same beside two of them tells nothing.
        Set<Element> vain = Collections.newSetFromMap(new IdentityHashMap<>());
        groups.forEach((e, alike) -> { if (alike.stream().anyMatch(o -> e.head().equals(o.head()) && all.get(e).equals(all.get(o)))) vain.add(e); });
        all.keySet().removeAll(vain);
        return all;
    }

    /** Use the nearest card or row we can identify, not a caption that may belong to the picture above. */
    private static String beside(Look look, Element e, List<Element> alike) {
        for (Element card = e.around; card != null; card = card.around) {
            Element on = card;
            if (alike.stream().anyMatch(o -> o.head().equals(e.head()) && o.inside(on))) break;
            if (!card.words.isEmpty()) return card.label();
        }
        boolean columns = alike.stream().anyMatch(o -> inRow(o.box, e.box));
        List<Loose> row = new ArrayList<>();
        for (Loose l : look.loose) {
            // Words that cover a good part of the screen describe a page.
            if (l.layer != e.layer || l.box.height() > look.area.height() / 6) continue;
            if (!inRow(l.box, e.box)) continue;
            // With several buttons across, the nearest one can be in the next column. Require a shared parent of their own.
            if (columns && (l.spot.parent != e.spot.parent || alike.stream().anyMatch(o -> inRow(o.box, e.box) && o.spot.parent == e.spot.parent))) continue;
            row.add(l);
        }
        row.sort(Comparator.comparingInt(l -> gap(l.box, e.box)));
        return row.stream().limit(2).sorted(Comparator.comparingInt((Loose l) -> l.box.top).thenComparingInt(l -> l.box.left)).map(Loose::words).collect(Collectors.joining(", "));
    }

    /** One under the other, and about as wide. */
    private static boolean inColumn(Rect a, Rect b) {
        return !inRow(a, b) && Math.abs(a.left - b.left) * 4 <= b.width() && Math.abs(a.right - b.right) * 4 <= b.width();
    }

    private static boolean inRow(Rect a, Rect b) { return (Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top)) * 2 >= Math.min(a.height(), b.height()); }

    /** How far apart they are from left to right; less than 0 if one is above the other. */
    private static int gap(Rect a, Rect b) { return Math.max(a.left - b.right, b.left - a.right); }

    private static JSONObject tell(Look look, JSONObject out) throws JSONException {
        JSONArray elements = new JSONArray();
        Map<Element, String> besides = besides(look);
        for (Element e : look.elements) {
            JSONObject element = new JSONObject().put("beside", besides.getOrDefault(e, "")).put("doubt", whose(e.label()) == ASK ? e.label() : "").put("role", e.role).put("label", cut(e.label(), 90)).put("head", e.head()).put("state", e.state)
                    .put("x", per(e.box.centerX(), look.area.left, look.area.width()))
                    .put("y", per(e.box.centerY(), look.area.top, look.area.height()));
            if (uriInput(e.node.isEditable(), e.node.isPassword(), e.node.getInputType())) element.put("uri", true);
            elements.put(element);
        }
        JSONArray texts = new JSONArray();
        for (String s : look.texts) texts.put(cut(s, 200));
        return out.put("elements", elements).put("texts", texts).put("truncated", look.truncated)
                .put("keyboard", look.keyboard.name()).put("incomplete", look.incomplete)
                .put("scrollable", look.panes.stream().anyMatch(p -> !p.exposed.isEmpty()));
    }

    private record Picture(String jpeg, int[] thumb, Grey grey) {}

    private static int[] pixels(Bitmap full, Rect box, Rect area) {
        int[] pixels = new int[box.width() * box.height()];
        full.getPixels(pixels, 0, box.width(), box.left - area.left, box.top - area.top, box.width(), box.height());
        return pixels;
    }

    /** Whether something looks different around a press, beside the cursor that came there and the one that was there. */
    private boolean nearby(SharedScreen capture, Around a) {
        // The ring that shows a press is gone after 310 ms.
        SystemClock.sleep(Math.max(0, a.when + 330 - SystemClock.elapsedRealtime()));
        Bitmap full = capture.picture(a.area.width(), a.area.height(), 0);
        if (full == null) return false;
        int[] now = pixels(full, a.box, a.area);
        full.recycle();
        Rect here = drawn(a.at, a.area);
        // Before its first way the cursor stands where SkydivePointer.parking() puts it.
        Rect there = drawn(a.from == null ? new int[] {a.area.left + a.area.width() * 38 / 100 - dp(18), a.area.top + a.area.height() / 3 - dp(13)} : a.from, a.area);
        int changed = 0;
        for (int i = 0; i < now.length; i++) {
            int x = a.box.left + i % a.box.width();
            int y = a.box.top + i / a.box.width();
            if (now[i] != a.pixels[i] && !here.contains(x, y) && !there.contains(x, y) && far(now[i], a.pixels[i])) changed++;
        }
        return changed >= dp(6) * dp(6);
    }

    private static boolean far(int a, int b) {
        for (int shift = 0; shift < 24; shift += 8) if (Math.abs((a >> shift & 255) - (b >> shift & 255)) >= 24) return true;
        return false;
    }

    /** What the cursor covers when it points there; at the right and lower edge it is turned around. */
    private Rect drawn(int[] at, Rect area) {
        int left = at[0] + dp(41) > area.right ? at[0] - dp(48) : at[0] - dp(8);
        int top = at[1] + dp(41) > area.bottom ? at[1] - dp(48) : at[1] - dp(8);
        return new Rect(left, top, left + dp(56), top + dp(56));
    }

    /** More than the app's own cursor covers, in thousandths of the picture: a map or a camera changes no element. */
    private static final int COVERED = 30;

    /** How many thousandths of a picture look different. */
    static int changed(int[] a, int[] b) {
        int changed = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs(luma(a[i]) - luma(b[i])) >= 24) changed++;
        return changed * 1000 / a.length;
    }

    private static int luma(int c) { return ((c >> 16 & 255) * 77 + (c >> 8 & 255) * 150 + (c & 255) * 29) >> 8; }

    /**
     * Whether something else is around this point of two pictures of {@code width}. Only what stands out from the
     * background tells: most of a list is empty. Where nothing does, the row further left and right is looked at.
     */
    static boolean moved(byte[] a, byte[] b, int width, int x, int y, int reach) {
        int top = Math.max(0, y - reach);
        int bottom = Math.min(a.length / width - 1, y + reach);
        for (int wide = reach; ; wide *= 2) {
            int left = Math.max(0, x - wide);
            int right = Math.min(width - 1, x + wide);
            int groundA = ground(a, width, left, right, top, bottom);
            int groundB = ground(b, width, left, right, top, bottom);
            int drawn = 0;
            int changed = 0;
            for (int row = top; row <= bottom; row++) for (int i = row * width + left; i <= row * width + right; i++) {
                int p = a[i] & 255;
                int q = b[i] & 255;
                boolean other = Math.abs(p - q) >= 24;
                if (other) changed++;
                if (other || Math.abs(p - groundA) >= 24 || Math.abs(q - groundB) >= 24) drawn++;
            }
            if (drawn * 20 >= (2 * reach + 1) * (2 * reach + 1) || left == 0 && right == width - 1) return changed * 2 > drawn && changed >= 8;
        }
    }

    /** The brightness in the middle of all there is in this part of a picture. */
    private static int ground(byte[] luma, int width, int left, int right, int top, int bottom) {
        int[] count = new int[256];
        for (int row = top; row <= bottom; row++) for (int i = row * width + left; i <= row * width + right; i++) count[luma[i] & 255]++;
        int half = (right - left + 1) * (bottom - top + 1) / 2;
        int at = 0;
        for (int sum = count[0]; sum <= half && at < 255; ) sum += count[++at];
        return at;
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

    private List<AccessibilityWindowInfo> listedWindows() {
        try {
            List<AccessibilityWindowInfo> list = ax.getWindows();
            if (list != null && list.stream().noneMatch(w -> w == null)) return list;
        } catch (IllegalStateException | SecurityException unavailable) {
            // A failed query cannot establish absence of an input method.
        }
        return List.of();
    }

    private static WindowSnapshot snapshot(int version, int front, Rect area, List<AccessibilityWindowInfo> windows) {
        List<WindowMark> entries = new ArrayList<>(windows.size());
        for (AccessibilityWindowInfo w : windows) {
            Region covers = new Region();
            w.getRegionInScreen(covers);
            boolean visible = new Region(covers).op(area, Region.Op.INTERSECT);
            entries.add(new WindowMark(w.getId(), w.getType(), w.getLayer(), w.isActive(), w.isFocused(), visible, covers));
        }
        return new WindowSnapshot(version, front, entries);
    }

    /**
     * The windows of the app in front, from the top down. A sheet, a menu or a pop-up is often one of its own, and does
     * not have to take the focus. Android leaves out what a dialog makes unreachable.
     */
    private List<Layer> layers(AccessibilityNodeInfo front, Look now, int version) {
        List<Layer> all = new ArrayList<>();
        Region above = new Region();
        boolean found = false;
        List<AccessibilityWindowInfo> windows = listedWindows();
        now.snapshot = snapshot(version, now.window, now.area, windows);
        for (int i = 0; i < windows.size(); i++) {
            AccessibilityWindowInfo w = windows.get(i);
            Region covers = now.snapshot.entries.get(i).covers;
            AccessibilityNodeInfo layer = null;
            if (w.getId() == front.getWindowId()) {
                layer = front;
                found = true;
            } else if (!now.systemPanel && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                AccessibilityNodeInfo root = w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
                if (root == null || root.getWindowId() != w.getId()) now.partialWindows = true;
                else if (now.app.equals(String.valueOf(root.getPackageName()))) layer = root;
            }
            if (layer != null) {
                Region exposed = new Region(covers);
                exposed.op(now.area, Region.Op.INTERSECT);
                exposed.op(above, Region.Op.DIFFERENCE);
                all.add(new Layer(layer, covers, exposed));
            }
            above.op(covers, Region.Op.UNION);
        }
        // The active window may not be in this snapshot yet. Read it, but do not drag through unknown windows.
        if (!found) {
            now.partialWindows = true;
            for (Layer layer : all) layer.exposed.setEmpty();
            all.add(0, new Layer(front, new Region(now.area), new Region()));
        }
        return all;
    }

    /** What is on the screen: up to {@code most} elements of each window. What another window of the app covers is left out. */
    private Look read(int most) throws Refused {
        return read(most, null, 0);
    }

    private Look read(int most, Look expected, long deadline) throws Refused {
        int version = windowListChanges;
        if (expected == null) ax.clearCache();
        AccessibilityNodeInfo root = expected == null ? front() : currentRoot(expected);
        Look now = new Look();
        now.deadline = deadline;
        now.serial = ++serial;
        now.motion = motionChanges;
        now.window = root.getWindowId();
        now.app = String.valueOf(root.getPackageName());
        if (now.app.equals(avoid)) throw new Refused("the calling app is in front");
        now.windowVersion = windowChanges;
        now.systemPanel = "com.android.systemui".equals(now.app);
        now.notificationPanel = now.systemPanel && SkydiveWindowsKt.notificationPanel(root);
        now.area = area();
        Region above = new Region();
        clean.reading(true);
        try {
            for (Layer layer : layers(root, now, version)) {
                now.windows.add(layer.root.getWindowId());
                if (layer.root.getWindow() == null || !layer.root.isVisibleToUser()) now.incomplete = true;
                now.layers.add(layer);
                walk(layer.root, null, null, null, null, now, above, (int) Math.min(Integer.MAX_VALUE, (long) now.elements.size() + most));
                above.op(layer.covers, Region.Op.UNION);
            }
        } finally {
            clean.reading(false);
        }
        now.keyboard = now.snapshot.keyboard(now.incomplete || now.partialWindows, now.snapshot, windowListChanges);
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
        AccessibilityNodeInfo.RangeInfo range = n.getRangeInfo();
        if (range != null && !n.isPassword() && !sensitive(n.getInputType()))
            state += " range " + range.getMin() + ".." + range.getMax() + ", value " + range.getCurrent();
        if (n.isEditable() && !n.isPassword() && !sensitive(n.getInputType())) {
            String raw = fieldText(n);
            if (!raw.isEmpty() && (!raw.equals(words(n)) || raw.length() > 50)) state += " ends with " + JSONObject.quote(raw.substring(Math.max(0, raw.length() - 80)));
        }
        return state.trim();
    }

    private void walk(AccessibilityNodeInfo n, Element owner, Element around, Spot parent, Pane pane, Look look, Region above, int most) throws Refused {
        interrupted();
        if (look.deadline != 0) {
            if (stopped) throw new Refused("stopped by the user");
            if (SystemClock.elapsedRealtime() >= look.deadline) throw new Refused("condition timed out");
        }
        if (!n.isVisibleToUser()) return;
        if (password(n)) clean.password();
        Spot spot = new Spot(parent, parent == null ? 0 : parent.depth + 1, n.getDrawingOrder());
        Rect box = new Rect();
        n.getBoundsInScreen(box);
        if (n.isScrollable()) {
            pane = new Pane(n, pane, box, look, spot);
            look.panes.add(pane);
        }
        Element here = owner;
        boolean covered = !above.isEmpty() && !new Region(box).op(above, Region.Op.DIFFERENCE);
        if (n.isCheckable() && !n.isClickable() && owner != null) owner.state = n.isChecked() ? "on" : "off";
        else if (n.isClickable() || n.isLongClickable() || n.isCheckable() || n.isEditable() || n.getRangeInfo() != null || picker(n)) {
            here = null;
            // A web page also reports what is scrolled away, with no height left.
            if (!covered && box.intersect(look.area) && !box.isEmpty()) {
                if (look.elements.size() >= most) look.truncated = true;
                else {
                    here = new Element(n, box, role(n), look.layers.size() - 1, around, spot);
                    here.state = state(n);
                    look.elements.add(here);
                    around = here;
                }
            }
        } else if (n.isScrollable()) {
            here = null;
        }
        String words = words(n);
        if (owner != null && owner.role.equals("wheel")) owner.picked(n, words, here == owner);
        if (!words.isEmpty()) {
            if (pane != null && n != pane.node && !box.isEmpty() && !pane.exposed.quickReject(box)
                    && (pane.exposed.isRect() || new Region(box).op(pane.exposed, Region.Op.INTERSECT))
                    && (n.getText() != null || n.getContentDescription() != null)) {
                pane.rows.add(words);
                for (Pane p = pane.parent; p != null; p = p.parent) p.nestedRows.add(words);
            }
            if (here != null) here.addWords(words);
            else if (!covered) {
                look.texts.add(words);
                look.loose.add(new Loose(box, words, look.layers.size() - 1, spot));
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            if (child != null) walk(child, here, around, spot, pane, look, above, most);
            else look.incomplete = true;
        }
    }

    /** The words of an element as {@link #walk} collects them. */
    private static void say(AccessibilityNodeInfo n, Element e) {
        String words = words(n);
        if (!words.isEmpty()) e.addWords(words);
        if (n == e.node) e.state = state(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            if (child == null || !child.isVisibleToUser()) continue;
            boolean part = !child.isClickable() && !child.isLongClickable() && !child.isEditable()
                    && child.getRangeInfo() == null && !child.isScrollable();
            if (e.role.equals("wheel")) e.picked(child, words(child), part);
            if (part) {
                if (child.isCheckable()) e.state = child.isChecked() ? "on" : "off";
                say(child, e);
            }
        }
    }

    static boolean password(AccessibilityNodeInfo n) {
        return n.isPassword() || sensitive(n.getInputType());
    }

    private static String words(AccessibilityNodeInfo n) {
        if (password(n)) return "(password)";
        for (CharSequence s : new CharSequence[] {n.getText(), n.getContentDescription(), n.getHintText(), n.getStateDescription()}) {
            if (s != null && !s.toString().isBlank()) return s.toString().strip().replaceAll("\\s+", " ");
        }
        return "";
    }

    private static boolean picker(AccessibilityNodeInfo n) {
        if (n.getRangeInfo() != null) return false;
        String kind = String.valueOf(n.getClassName());
        if (!kind.endsWith("Picker") && !kind.endsWith("WheelView")) return false;
        return n.isScrollable() || n.getActionList().contains(AccessibilityAction.ACTION_SCROLL_FORWARD)
                || n.getActionList().contains(AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    private static String role(AccessibilityNodeInfo n) {
        String c = String.valueOf(n.getClassName());
        if (n.isEditable()) return "input";
        if (n.getRangeInfo() != null) return "slider";
        if (picker(n)) return "wheel";
        if (n.isCheckable()) return "switch";
        return c.endsWith("Button") ? "button" : c.contains("Image") ? "icon" : "item";
    }

    private SharedScreen capture() throws Refused {
        SharedScreen capture = Ride.INSTANCE.getSharedScreen();
        if (capture == null || !capture.isOpen()) throw new Refused("screen sharing ended");
        return capture;
    }

    private SharedScreen shared() throws Refused {
        interrupted();
        if (stopped) throw new Refused("stopped by the user");
        return capture();
    }

    /** Null if none of this size has come since {@code notBefore}. */
    private Picture picture(SharedScreen capture, Rect area, long notBefore) throws Exception {
        long t = SystemClock.elapsedRealtime();
        Bitmap full = capture.picture(area.width(), area.height(), notBefore);
        if (full == null) return null;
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
    private Pane act(JSONObject out, JSONObject in) throws Exception {
        Look on = seen;
        if (on == null || in.getInt("look") != on.serial) throw new Refused("not the screen that was looked at");
        if (on.capture != shared()) throw new Refused("screen sharing changed");
        JSONArray steps = in.getJSONArray("steps");
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            String action = step.getString("do");
            if (action.equals("wait") && step.has("condition")) {
                if (steps.length() != 1) throw new Refused("wait for one condition alone");
                await(on, step, out);
                return null;
            }
            if (precise(action) && (steps.length() != 1 || on.systemPanel || step.has("x")))
                throw new Refused("use one named action in the app");
        }
        JSONArray harmless = in.optJSONArray("cleared");
        cleared.clear();
        for (int i = 0; harmless != null && i < harmless.length(); i++) cleared.add(harmless.getString(i));
        long t = SystemClock.elapsedRealtime();
        long begun = t;
        long finished = t;
        int did = 0;
        Pane scrolled = null;
        refusedBefore = refusedAt;
        refusedAt = null;
        // A map, a video or a clock goes on without being pressed: what a press did is told from here on, not from the look before.
        Bitmap latest = on.capture.picture(on.area.width(), on.area.height(), 0);
        moving = 0;
        around = null;
        pressed = null;
        int[] from = cursor;
        try {
            if (latest != null) {
                int[] now = small(latest, THUMB_WIDTH, THUMB_HEIGHT);
                if (thumb != null) moving = changed(thumb, now);
                thumb = now;
            }
            if (lastEvent > on.at) {
                boolean strict = steps.length() > 0 && dismissBack(steps.getJSONObject(0));
                out.put("ready", tell(read(MAX_ELEMENTS, strict ? on : null, 0), new JSONObject()));
            }
            for (; did < steps.length(); did++) {
                delivered = false;
                toast = null; // A batch reports only the last step, never an earlier press.
                JSONObject action = steps.getJSONObject(did);
                AccessibilityNodeInfo root = dismissBack(action) ? currentRoot(on) : front();
                if (on.capture != shared()) throw new Refused("screen sharing changed");
                if (root.getWindowId() != on.window || !area().equals(on.area)) throw new Refused("screen changed before the step");
                if (on.systemPanel && (action.has("x") || "enter".equals(action.getString("do")) || "type".equals(action.getString("do"))))
                    throw new Refused("use a named control on the system panel");
                // A scroll names the list, not whichever row happens to be under the point. Recheck that list in scroll().
                if (action.has("x") && !"zoom".equals(action.getString("do")) && !"scroll".equals(action.getString("do"))) still(on, action);
                begun = SystemClock.elapsedRealtime();
                if ("scroll".equals(action.getString("do"))) scrolled = scroll(on, action);
                else step(on, action);
                finished = SystemClock.elapsedRealtime();
                if (!"wait".equals(action.getString("do")) && !(on.notificationPanel && "notifications".equals(action.getString("do"))))
                    frameAfterAction = finished;
            }
        } catch (Held e) {
            out.put("held", true);
            // Part of a step may be out: it counts as done, so that it is not done again, and nobody saw it through.
            if (delivered) {
                out.put("unseen", INTERRUPTED);
                toast = null;
                did++;
                frameAfterAction = finished = SystemClock.elapsedRealtime();
            } else pressed = null;
        } catch (Refused e) {
            out.put("refused", e.getMessage());
            if (e instanceof Doubt d) out.put("doubt", d.words);
        } catch (TimeoutException e) {
            if (gave()) out.put("held", true);
            if (precise(steps.getJSONObject(did).getString("do"))) out.put("unseen", "touch completion was not confirmed");
            // The finger is on its way, only the word of it is late: told as a failure, it would be done a second time.
            toast = null;
            did++;
            frameAfterAction = finished = SystemClock.elapsedRealtime();
        } catch (JSONException | RuntimeException e) {
            // A refusal names the first unsent step. An input already sent counts even without a readback.
            if (did == 0 && !delivered) throw e;
            Log.w(TAG, "failed", e);
            if (delivered) {
                out.put("unseen", INTERRUPTED);
                toast = null;
                did++;
                frameAfterAction = finished = SystemClock.elapsedRealtime();
            } else out.put("refused", e.toString());
        } finally {
            if (latest != null) {
                // Where all is moving anyway, a change says nothing; nor does it say which of several steps it came from.
                Rect box = pressed == null || steps.length() > 1 || moving > COVERED ? new Rect()
                        : new Rect(pressed[0] - dp(160), pressed[1] - dp(96), pressed[0] + dp(160), pressed[1] + dp(96));
                if (!box.isEmpty() && box.intersect(on.area)) around = new Around(box, pixels(latest, box, on.area), on.area, pressed, from, pressedAt);
                latest.recycle();
            }
        }
        out.put("did", did);
        spent("act", t);
        if (did == 0) return null;
        long since = SystemClock.elapsedRealtime();
        settle(begun, finished, since + 1200);
        spent("settle", since);
        return scrolled;
    }

    /**
     * Refuses a point where something else is by now, such as another row of a list that went on. Movement elsewhere, a
     * map that turns or a clock, is no reason. Nor is it when two looks in a row led to the same point: what is meant stays there.
     */
    private void still(Look on, JSONObject in) throws Exception {
        int[] at = point(on, in, "x", "y");
        int reach = dp(24);
        Look now = read(Integer.MAX_VALUE);
        if (now.window != on.window) throw new Moved();
        spare(now, at[0], at[1]);
        if (on.motion == motionChanges) return;
        if (again(on, at[0], at[1])) return;
        Element meant = at(on, at[0], at[1]);
        Element there = at(now, at[0], at[1]);
        if (meant == null || there != null && there.node.equals(meant.node) && ticked(meant.label(), there.label(), now.at - on.at)) {
            Bitmap latest = on.capture.picture(on.area.width(), on.area.height(), 0);
            Grey grey = latest == null ? null : grey(latest);
            if (latest != null) latest.recycle();
            if (grey != null && grey.width == on.grey.width && grey.height == on.grey.height
                    && !moved(on.grey.luma, grey.luma, grey.width, (at[0] - on.area.left) / COARSE, (at[1] - on.area.top) / COARSE, reach / COARSE)) return;
        }
        refusedAt = new int[] {at[0], at[1], on.window};
        throw new Refused("what was there has moved; nothing done");
    }

    /** Whether a press here was refused in the step just before. */
    private boolean again(Look on, int x, int y) {
        int[] last = refusedBefore;
        return last != null && last[2] == on.window && Math.abs(last[0] - x) < dp(24) && Math.abs(last[1] - y) < dp(24);
    }

    private static boolean dismissBack(JSONObject step) {
        return "back".equals(step.optString("do")) && step.optBoolean("dismissKeyboard");
    }

    private void step(Look on, JSONObject step) throws Exception {
        shared();
        switch (step.getString("do")) {
            case "tap" -> tap(on, step, false);
            case "hold" -> tap(on, step, true);
            case "append", "delete" -> editEnd(on, step);
            case "double", "hold-drag" -> namedGesture(on, step);
            case "slider", "wheel" -> adjust(on, step);
            case "drag" -> {
                int[] from = point(on, step, "x", "y");
                int[] to = point(on, step, "x2", "y2");
                checkDrag(on, from, to);
                gesture(stroke(from[0], from[1], to[0], to[1], 450));
            }
            case "zoom" -> zoom(point(on, step, "x", "y"), step.getString("way").equals("in"));
            case "type" -> type(on, step);
            case "enter" -> {
                AccessibilityNodeInfo input = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (input != null && (input.getWindowId() != on.window || sends(input))) throw new Refused(LEFT + "enter, which sends what is typed here");
                if (input != null && (!input.refresh() || !input.isFocused() || !input.isEditable())) throw new Moved();
                shared();
                if (input == null) throw new Refused("no text field to confirm");
                deliver();
                dispatched();
                if (!input.performAction(AccessibilityAction.ACTION_IME_ENTER.getId())) throw new Refused("no text field to confirm");
            }
            case "back", "home" -> {
                int action = "back".equals(step.getString("do")) ? AccessibilityService.GLOBAL_ACTION_BACK : AccessibilityService.GLOBAL_ACTION_HOME;
                if (dismissBack(step)) {
                    // Back would navigate away if the IME closed while the order was in flight.
                    Look now = live(on);
                    AccessibilityNodeInfo root = currentRoot(on);
                    WindowSnapshot live = snapshot(windowListChanges, root.getWindowId(), on.area, listedWindows());
                    if (shared() != on.capture || on.windowVersion != windowChanges
                            || !now.snapshot.canDismiss(on.keyboard, now.incomplete || now.partialWindows || !root.isVisibleToUser(), live, windowListChanges))
                        throw new Refused("keyboard is no longer confirmed shown");
                }
                deliver();
                dispatched();
                if (!ax.performGlobalAction(action)) throw new Refused("Android did not accept the navigation action");
            }
            case "notifications" -> {
                if (on.notificationPanel) return;
                deliver();
                dispatched();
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
            case "wait" -> {
                long until = SystemClock.elapsedRealtime() + 500;
                synchronized (changed) {
                    // A hold does not wake this wait, so it looks for one now and then.
                    for (long left; !stopped && !gave() && (left = until - SystemClock.elapsedRealtime()) > 0; ) changed.wait(Math.min(left, 20));
                }
                shared();
            }
            default -> throw new Refused("unknown action");
        }
    }

    /**
     * Returns when the screen has been quiet for a moment, has not reacted at all, or time is up. The last step took from
     * {@code begun} to {@code finished}, and the screen may have reacted to it before its end.
     */
    private void settle(long begun, long finished, long until) throws InterruptedException {
        synchronized (changed) {
            while (true) {
                long now = SystemClock.elapsedRealtime();
                long rest = (lastMotion >= begun ? lastMotion + 120 : finished + (lastEvent >= begun ? 200 : 400)) - now;
                if (stopped || rest <= 0 || now >= until) return;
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

    private Element element(Look on, JSONObject in) throws Refused, JSONException {
        int id = in.getInt("id");
        if (id < 1 || id > on.elements.size()) throw new Refused("no element " + id);
        Element e = on.elements.get(id - 1);
        Rect box = new Rect();
        if (!e.node.refresh()) throw new Moved();
        e.node.getBoundsInScreen(box);
        long until = SystemClock.elapsedRealtime() + 700;
        String before = e.label();
        for (int calm = 0; calm < 2; ) {
            interrupted();
            if(SystemClock.elapsedRealtime() >= until) throw new Moved();
            Rect now = new Rect();
            if (!e.node.refresh()) throw new Moved();
            e.node.getBoundsInScreen(now);
            calm = now.equals(box) ? calm + 1 : 0;
            box.set(now);
            if (calm < 2) SystemClock.sleep(16);
        }
        Element again = new Element(e.node, box, e.role, e.layer, e.around, e.spot);
        say(e.node, again);
        if (!e.node.isVisibleToUser() || !box.intersect(on.area) || !e.state.equals(again.state)) throw new Moved();
        if (!ticked(before, again.label(), SystemClock.elapsedRealtime() - on.at)) {
            // A compass has another name at every look, but stays where it is. Among others of its kind the figures are the name.
            boolean only = true;
            for (Element other : on.elements) only &= other == e || !renumbered(before, other.label());
            if (!only || !again(on, box.centerX(), box.centerY()) || !renumbered(before, again.label())) {
                refusedAt = new int[] {box.centerX(), box.centerY(), on.window};
                throw new Moved();
            }
        }
        e.box.set(box);
        return e;
    }

    private static boolean precise(String action) {
        return switch (action) {
            case "append", "delete", "double", "hold-drag", "slider", "wheel" -> true;
            default -> false;
        };
    }

    /** No retry through a missing window, an intervening prompt, or this assistant's own screen. */
    private AccessibilityNodeInfo currentRoot(Look on) throws Refused {
        if (shared() != on.capture || ax.getSystemService(KeyguardManager.class).isKeyguardLocked()) throw new Moved();
        ax.clearCache();
        AccessibilityNodeInfo root = ax.getRootInActiveWindow(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
        AccessibilityWindowInfo window = root == null ? null : root.getWindow();
        if (window == null || root.getWindowId() != on.window || !on.app.equals(String.valueOf(root.getPackageName()))
                || !SkydiveWindowsKt.navigationAllowed(window.getType(), on.app, root) || !area().equals(on.area)) throw new Moved();
        return root;
    }

    private Look live(Look on) throws Refused {
        return live(on, 0);
    }

    private Look live(Look on, long deadline) throws Refused {
        Look now = read(Integer.MAX_VALUE, on, deadline);
        if (on.incomplete || now.incomplete || !now.windows.equals(on.windows) || now.windowVersion != windowChanges || shared() != on.capture) throw new Moved();
        return now;
    }

    private static boolean shows(Look view, String text) {
        if (view.texts.contains(text)) return true;
        for (Element e : view.elements) if (e.words.contains(text)) return true;
        return false;
    }

    /** The deadline is checked after reading, even when the last read found what was wanted. */
    enum Waiting { MORE, MET, EXPIRED, STOPPED, INVALID }
    static Waiting waiting(String condition, boolean initially, boolean present, long elapsed, boolean stopped) {
        if (stopped) return Waiting.STOPPED;
        if (elapsed >= WAIT_MS) return Waiting.EXPIRED;
        return switch (condition) {
            case "appear" -> present ? Waiting.MET : Waiting.MORE;
            case "gone" -> !initially ? Waiting.INVALID : present ? Waiting.MORE : Waiting.MET;
            default -> Waiting.INVALID;
        };
    }

    private void await(Look on, JSONObject step, JSONObject out) throws Exception {
        long began = SystemClock.elapsedRealtime();
        String condition = step.getString("condition");
        String text = step.getString("text");
        if (text.isBlank() || on.incomplete) throw new Refused("no readable wait target");
        boolean initially = shows(on, text);
        boolean missing = false;
        while (true) {
            Look now = live(on, began + WAIT_MS);
            if (now.windowVersion != on.windowVersion || now.elements.isEmpty() && now.texts.isEmpty())
                throw new Refused("window changed or became unreadable while waiting");
            long elapsed = SystemClock.elapsedRealtime() - began;
            boolean present = shows(now, text);
            // An intermediate layout can temporarily omit a label. Demand another readable observation for absence.
            Waiting state = waiting(condition, initially, present, elapsed, stopped);
            if (state == Waiting.MET && !present && !missing) state = Waiting.MORE;
            missing = !present;
            switch (state) {
                case STOPPED -> throw new Refused("stopped by the user");
                case EXPIRED -> throw new Refused("condition timed out");
                case INVALID -> throw new Refused("no such visible condition to wait for");
                case MET -> {
                    // No settling delay or second, potentially different observation after meeting the condition.
                    around = null;
                    moving = 0;
                    look(out, now);
                    if (shared() != on.capture) throw new Refused("screen sharing changed");
                    if (SystemClock.elapsedRealtime() - began >= WAIT_MS) throw new Refused("condition timed out");
                    out.put("did", 1).put("checked", "done, condition observed on the same screen");
                    spent("act", began);
                    return;
                }
                case MORE -> {
                    synchronized (changed) {
                        if (!stopped) changed.wait(Math.min(100, WAIT_MS - elapsed));
                    }
                    if (SystemClock.elapsedRealtime() - began >= WAIT_MS) throw new Refused("condition timed out");
                }
            }
        }
    }

    static boolean protectedAction(String words) {
        String caption = caption(words);
        if (captionOwner(caption) != JOY || reserved(caption)) return true;
        String whole = wholeCaption(caption);
        return !whole.equals(caption) && (CONFIRMS.matcher(whole).matches() || SENDS.matcher(whole).matches() || ONCE.matcher(whole).matches());
    }

    private static boolean reserved(String caption) {
        return SENDS.matcher(caption).find() || CONFIRMS.matcher(caption).find() || ONCE.matcher(caption).find();
    }

    private static void reserve(CharSequence words) throws Refused {
        if (words != null && words.length() != 0 && protectedAction(words.toString()))
            throw new Refused(LEFT + "protected control");
    }

    /** A safe-looking child or a value must not hide its parent's name, hint or custom action label. No 'cleared' override. */
    private static void safe(Element target) throws Refused {
        for (Element e = target; e != null; e = e.around) {
            AccessibilityNodeInfo n = e.node;
            if (!n.isEnabled() || n.isPassword() || sensitive(n.getInputType())) throw new Refused("disabled or private control");
            reserve(e.label());
            reserve(n.getContentDescription());
            reserve(n.getHintText());
            reserve(n.getStateDescription());
            for (AccessibilityAction a : n.getActionList()) reserve(a.getLabel());
        }
    }

    private static Element named(Look on, int id) throws Refused {
        if (id < 1 || id > on.elements.size()) throw new Moved();
        Element e = on.elements.get(id - 1);
        if (e.head().isBlank()) throw new Refused("a listed name is required");
        safe(e);
        return e;
    }

    private static Element sameNode(Look now, Element before) throws Refused {
        for (Element e : now.elements) if (e.node.equals(before.node)) {
            if (!e.node.isEnabled() || e.node.isPassword() || sensitive(e.node.getInputType())) throw new Refused("disabled or private control");
            if (!e.role.equals(before.role) || !android.text.TextUtils.equals(e.node.getClassName(), before.node.getClassName())) throw new Moved();
            return e;
        }
        throw new Moved();
    }

    /** Unlike an ordinary tap there is no allowance for ticking numbers or a second try at the same place. */
    private static Element unchanged(Look on, Look now, Element was, boolean focusing) throws Refused {
        Element e = sameNode(now, was);
        safe(e);
        AccessibilityNodeInfo label = e.node.getLabeledBy();
        if (label != null) {
            reserve(label.getText());
            reserve(label.getContentDescription());
        }
        boolean shifted = !e.box.equals(was.box);
        if (shifted && (!focusing || !e.node.isEditable() || !e.node.isFocused() || e.box.left != was.box.left || e.box.right != was.box.right)
                || !e.state.equals(was.state) || !e.words.equals(was.words)
                || e.node.getInputType() != was.node.getInputType()
                || e.node.isShowingHintText() != was.node.isShowingHintText()
                || !android.text.TextUtils.equals(e.node.getText(), was.node.getText())
                || !android.text.TextUtils.equals(e.node.getContentDescription(), was.node.getContentDescription())
                || !android.text.TextUtils.equals(e.node.getHintText(), was.node.getHintText())
                || !android.text.TextUtils.equals(e.node.getStateDescription(), was.node.getStateDescription())) throw new Moved();
        if (shifted || e.box.width() * 2 < now.area.width() || on.elements.stream().anyMatch(o -> o != was && o.head().equals(was.head()))
                || now.elements.stream().anyMatch(o -> o != e && o.head().equals(e.head()))) {
            String beside = besides(now).get(e);
            reserve(beside);
            if (!java.util.Objects.equals(besides(on).get(was), beside)) throw new Moved();
        }
        return e;
    }

    /** Check the whole contact envelope, including thin labels between the two ends and controls around them. */
    private void safeArea(Look view, Rect area, boolean touch) throws Refused {
        for (Element e : view.elements) if (Rect.intersects(area, e.box)) {
            safe(e);
            if (touch && e.head().isEmpty() && !e.node.isEditable()) spareSubmission(view, e.box, e.layer);
        }
        for (Loose l : view.loose) if (Rect.intersects(area, l.box)) reserve(l.words);
    }

    private Element control(Look on, Element was, boolean focusing) throws Refused {
        Look now = live(on);
        Element e = unchanged(on, now, was, focusing);
        safeArea(now, e.box, !e.node.isEditable());
        // A slide-to-confirm label can be beside the track rather than inside the slider's accessibility node.
        if (e.role.equals("slider") || e.role.equals("wheel")) {
            for (Loose l : now.loose) if (l.layer == e.layer && inRow(l.box, e.box)) reserve(l.words);
        }
        if (now.layerAt(e.box.centerX(), e.box.centerY()) != e.layer || now.windowVersion != windowChanges || shared() != on.capture) throw new Moved();
        return e;
    }

    private void contact(Look on, Element start, Element end) throws Refused {
        Look now = live(on);
        Element from = unchanged(on, now, start, false);
        Element to = end == start ? from : unchanged(on, now, end, false);
        Rect area = new Rect(from.box);
        area.union(to.box);
        safeArea(on, area, true);
        safeArea(now, area, true);
        if (from.layer != to.layer || on.windowVersion != now.windowVersion) throw new Moved();
        Region over = new Region();
        boolean found = false;
        for (AccessibilityWindowInfo window : ax.getWindows()) {
            if (window.getId() == from.node.getWindowId()) { found = true; break; }
            window.getRegionInScreen(over);
            if (!over.quickReject(area)) throw new Moved();
        }
        if (!found) throw new Moved();
        for (Element e : from == to ? List.of(from) : List.of(from, to)) {
            int[] at = exposed(now, e);
            if (at == null || at[0] != e.box.centerX() || at[1] != e.box.centerY()) throw new Moved();
        }
        if (now.windowVersion != windowChanges || shared() != on.capture) throw new Moved();
    }

    private void namedGesture(Look on, JSONObject in) throws Exception {
        Element start = named(on, in.getInt("id"));
        boolean twice = in.getString("do").equals("double");
        Element end = twice ? start : named(on, in.getInt("id2"));
        int x = start.box.centerX(), y = start.box.centerY();
        if (!twice && x == end.box.centerX() && y == end.box.centerY()) throw new Refused("no distance to drag");
        contact(on, start, end);
        point(x, y, true, 100);
        if (twice) {
            long first = SystemClock.uptimeMillis();
            gesture(stroke(x, y, x, y, 45));
            // The first UP may have replaced the target. Never schedule both taps in one dispatch.
            SystemClock.sleep(55);
            contact(on, start, end);
            if (SystemClock.uptimeMillis() - first >= ViewConfiguration.getDoubleTapTimeout()) throw new Refused("too late for a double tap");
            point(x, y, true, 0);
            gesture(stroke(x, y, x, y, 45));
            pressed = new int[] {x, y};
            pressedAt = SystemClock.elapsedRealtime();
        } else {
            Path down = new Path();
            down.moveTo(x, y);
            GestureDescription.StrokeDescription held = new GestureDescription.StrokeDescription(down, 0, ViewConfiguration.getLongPressTimeout() + 180L, true);
            long heldUntil = SystemClock.uptimeMillis() + held.getDuration();
            gesture(held);
            // A stationary continuing stroke may report completion at DOWN, before the long press has fired.
            SystemClock.sleep(Math.max(0, heldUntil - SystemClock.uptimeMillis()));
            Path path = new Path();
            path.moveTo(x, y);
            path.lineTo(end.box.centerX(), end.box.centerY());
            try {
                contact(on, start, end);
                shared();
                deliver();
            } catch (Refused blocked) {
                // End only the original contact. Cancellation must not depend on an open session or a new target.
                lift(blocked, held.continueStroke(down, 0, 32, false));
                throw blocked;
            }
            point(end.box.centerX(), end.box.centerY(), false, 450);
            dispatched();
            send(held.continueStroke(path, 0, 450, false));
        }
    }

    static float progress(float min, float max, double percent, boolean integral) {
        if (!Float.isFinite(min) || !Float.isFinite(max) || !(max > min) || !(percent >= 0 && percent <= 100)) return Float.NaN;
        double value = min + ((double) max - min) * percent / 100;
        return integral ? (float) Math.round(value) : (float) value;
    }

    private static float setting(AccessibilityNodeInfo n, double percent) throws Refused {
        AccessibilityNodeInfo.RangeInfo range = n.getRangeInfo();
        if (range == null) throw new Refused("not a slider");
        float value = progress(range.getMin(), range.getMax(), percent, range.getType() == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT);
        if (!Float.isFinite(value) || !(range.getCurrent() >= range.getMin() && range.getCurrent() <= range.getMax())) throw new Refused("invalid slider range or percentage");
        return value;
    }

    private void adjust(Look on, JSONObject in) throws Exception {
        Element was = named(on, in.getInt("id"));
        safeArea(on, was.box, true);
        Element e = control(on, was, false);
        AccessibilityAction action;
        Bundle args = new Bundle();
        if (in.getString("do").equals("slider")) {
            if (!e.role.equals("slider")) throw new Refused("not a slider");
            action = AccessibilityAction.ACTION_SET_PROGRESS;
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, setting(e.node, in.getDouble("percent")));
        } else {
            if (!e.role.equals("wheel") || e.wheelValue == null) throw new Refused("not a readable wheel");
            action = switch (in.getString("way")) {
                case "forward" -> AccessibilityAction.ACTION_SCROLL_FORWARD;
                case "backward" -> AccessibilityAction.ACTION_SCROLL_BACKWARD;
                default -> throw new Refused("unknown wheel direction");
            };
        }
        if (!e.node.getActionList().contains(action)) throw new Refused("control did not accept the change");
        deliver();
        dispatched();
        if (!e.node.performAction(action.getId(), args)) throw new Refused("control did not accept the change");
        if (e.role.equals("wheel")) {
            // A picker may animate before publishing the selected value. Observe, never turn again to find out.
            long until = SystemClock.elapsedRealtime() + 1000;
            do {
                SystemClock.sleep(50);
                // The turn is given: a hold leaves reading it back to the one look that follows.
                if (gave()) break;
                String value = sameNode(live(on), was).wheelValue;
                if (value != null && !value.equals(was.wheelValue)) break;
            } while (SystemClock.elapsedRealtime() < until);
        }
    }

    private static String fieldText(AccessibilityNodeInfo n) {
        return n.isShowingHintText() || n.getText() == null ? "" : n.getText().toString();
    }

    static String edited(String action, String before, String current, String text) {
        if (text.isEmpty() || !before.equals(current)) return null;
        if (action.equals("append")) return before + text;
        if (!action.equals("delete") || !before.endsWith(text)) return null;
        return before.substring(0, before.length() - text.length());
    }

    /** Keep the caret collapsed: selecting a suffix can open a toolbar of unrelated actions, including Share. */
    private void editEnd(Look on, JSONObject in) throws Exception {
        Element was = named(on, in.getInt("id"));
        if (!was.node.isEditable()) throw new Refused("not a text field");
        safeArea(on, was.box, false);
        String action = in.getString("do"), text = in.getString("text"), before = fieldText(was.node);
        if (action.equals("append") && !was.node.isMultiLine() && (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0))
            throw new Refused("a single-line editor cannot accept this text verbatim");
        Element e = control(on, was, false);
        String expected = edited(action, before, fieldText(e.node), text);
        if (expected == null) throw new Refused("empty edit or exact suffix not present");
        int limit = e.node.getMaxTextLength();
        if (limit >= 0 && expected.length() > limit) throw new Refused("the exact addition would not fit");
        InputMethod method = ax.getInputMethod();
        if (method == null) throw new Refused("input connection unavailable");
        boolean focus = !e.node.isFocused();
        if (focus) grant();
        stale = focus ? method.getCurrentInputEditorInfo() : null;
        long began = SystemClock.elapsedRealtime();
        if (focus) {
            if (!e.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) throw new Moved();
            // Focus brings up a keyboard and may restart the input connection while the window is moving.
            settle(began, SystemClock.elapsedRealtime(), began + 800);
        }
        int end = before.length();
        int relevant = InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        long until = SystemClock.elapsedRealtime() + 1500;
        InputMethod.AccessibilityInputConnection connection;
        EditorInfo selected = null;
        Rect focusedBox = null;
        while (true) {
            shared();
            if (SystemClock.elapsedRealtime() >= until) throw new Refused("editor did not confirm the end of the unchanged text");
            EditorInfo field = method.getCurrentInputEditorInfo();
            if (field == null || field == stale || !method.getCurrentInputStarted()) {
                SystemClock.sleep(25);
                continue;
            }
            if (!on.app.equals(field.packageName) || sensitive(field.inputType) || ((field.inputType ^ was.node.getInputType()) & relevant) != 0) throw new Moved();
            reserve(field.actionLabel);
            e = control(on, was, focus);
            if (!e.node.isFocused() || !e.node.equals(ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))) throw new Moved();
            // Only our own focus can move the field. Wait for two matching observations at its new place.
            if (focus && !e.box.equals(focusedBox)) {
                focusedBox = e.box;
                SystemClock.sleep(40);
                continue;
            }
            connection = method.getCurrentInputConnection();
            if (connection == null || method.getCurrentInputEditorInfo() != field) {
                SystemClock.sleep(25);
                continue;
            }
            // setSelection is asynchronous. Move once per connection, then observe both ends before writing anything.
            if (selected != field) {
                grant();
                connection.setSelection(end, end);
                selected = field;
            }
            SurroundingText read = connection.getSurroundingText(end + 1, 1, 0);
            if (read != null && read.getSelectionStart() == end && read.getSelectionEnd() == end
                    && e.node.getTextSelectionStart() == end && e.node.getTextSelectionEnd() == end
                    && method.getCurrentInputEditorInfo() == field) {
                if (read.getOffset() != 0 || !before.contentEquals(read.getText())) throw new Moved();
                break;
            }
            SystemClock.sleep(25);
        }
        shared();
        deliver();
        dispatched();
        if (action.equals("append")) connection.commitText(text, 1, null);
        else connection.deleteSurroundingText(text.length(), 0);
    }

    /** A successful Android return code, an unrelated animation or an identical normalized label is not a read-back. */
    private static void checkResult(Look before, Look after, JSONObject step, JSONObject out) throws Exception {
        String action = step.getString("do");
        if (!precise(action) || action.equals("double") || action.equals("hold-drag")) return;
        if (after.incomplete || before.window != after.window || !before.app.equals(after.app)) throw new Moved();
        Element was = named(before, step.getInt("id"));
        Element now = sameNode(after, was);
        boolean checked = switch (action) {
            case "slider" -> {
                AccessibilityNodeInfo.RangeInfo old = was.node.getRangeInfo(), read = now.node.getRangeInfo();
                yield old.getMin() == read.getMin() && old.getMax() == read.getMax() && old.getType() == read.getType()
                        && read.getCurrent() == setting(was.node, step.getDouble("percent"));
            }
            case "wheel" -> now.wheelValue != null && !now.wheelValue.equals(was.wheelValue);
            default -> fieldText(now.node).equals(edited(action, fieldText(was.node), fieldText(was.node), step.getString("text")));
        };
        if (!checked) throw new Refused("could not verify the exact change");
        out.put("checked", "done, " + action + " read back on the intended control");
    }

    /** A recycled row may keep its node, bounds and empty label while the words beside it change. */
    private void checkContext(Look now, Element e, boolean byName) throws Refused {
        if (now.window != seen.window || !now.app.equals(seen.app)) throw new Moved();
        Element current = sameNode(now, e);
        if (!current.head().isEmpty() || !current.state.equals(e.state) || !current.box.equals(e.box)) throw new Moved();
        if (!current.node.isEditable()) {
            spareSubmission(seen, e.box, e.layer);
            spareSubmission(now, current.box, current.layer);
        }
        String words = beside(now, current, alike(now, current));
        if (!sameContext(e.context, words, now.at - seen.at)) throw new Moved();
        spare(e.context);
        spare(words);
        if (!byName) return;
        String shown = cut(words, 50);
        for (Element other : now.elements) {
            if (other == current || !other.role.equals(e.role) || !other.head().isEmpty()) continue;
            String alternative = cut(beside(now, other, alike(now, other)), 50);
            if (shown.equals(alternative) || cut(e.context, 50).equals(alternative))
                throw new Refused("more than one unnamed control here; nothing done");
        }
    }

    /** 1:23, 1:02:03, 5초, 35%, 3분: what goes on by itself. */
    private static final Pattern TICKS = Pattern.compile("(\\d+(?::\\d\\d)+(?:[.,]\\d+)?)|(\\d+)(?=\\s?(?:초|%|s\\b|sec))|(\\d+)(?=\\s?(?:분|m\\b|min))");

    static String untimed(String words) { return TICKS.matcher(words).replaceAll("0"); }

    /**
     * Whether this is still the same label {@code ms} later. A player's time or the seconds of an advertisement go on by
     * as much as the time that passed; any other number names something else, like another bus.
     */
    static boolean ticked(String before, String after, long ms) {
        return advances(before, after, Math.min(5000, ms));
    }

    static boolean advances(String before, String after, long ms) {
        if (before.equals(after)) return true;
        if (!untimed(before).equals(untimed(after))) return false;
        long most = ms / 1000 + 2;
        Matcher a = TICKS.matcher(before);
        Matcher b = TICKS.matcher(after);
        while (a.find()) {
            if (!b.find() || (a.group(1) == null) != (b.group(1) == null)
                    || Math.abs(count(a.group()) - count(b.group())) > (a.group(3) != null ? ms / 60000 + 1 : most)) return false;
        }
        return !b.find();
    }

    /** A neighbouring percentage or a row number can identify the target, not a clock. */
    static boolean sameContext(String before, String after, long ms) {
        if (before.equals(after)) return true;
        if (ms < 0 || !advances(before, after, ms)) return false;
        Matcher a = TICKS.matcher(before), b = TICKS.matcher(after);
        while (a.find()) {
            if (!b.find() || (a.group(1) == null) != (b.group(1) == null)) return false;
            if (a.group().equals(b.group())) continue;
            if (a.group(2) != null && before.substring(a.end()).stripLeading().startsWith("%")) return false;
        }
        return !b.find();
    }

    /** Whether only the figures in these words are others. */
    static boolean renumbered(String before, String after) {
        return before.chars().anyMatch(Character::isLetter) && before.replaceAll("\\d+", "0").equals(after.replaceAll("\\d+", "0"));
    }

    private static double count(String time) {
        double all = 0;
        for (String part : time.split(":")) all = all * 60 + Double.parseDouble(part.replace(',', '.'));
        return all;
    }

    /** The smallest element at a point of the screen, in the window that is on top there. */
    private static Element at(Look on, int x, int y) {
        int layer = on.layerAt(x, y);
        Element found = null;
        for (Element e : on.elements)
            if ((layer < 0 || e.layer == layer) && e.box.contains(x, y) && (found == null || found.box.contains(e.box))) found = e;
        return found;
    }

    /** Words that keep Joy from pressing here and belong to no element; null if there are none. */
    private String kept(Look on, int x, int y) {
        int layer = on.layerAt(x, y);
        // Words that cover a good part of the screen describe a page, not a button.
        for (Loose l : on.loose) {
            if (layer >= 0 && l.layer != layer || !l.box.contains(x, y) || l.box.height() >= on.area.height() / 6) continue;
            int who = whose(l.words);
            if (who == OWNER || who == ASK && !cleared.contains(l.words)) return l.words;
        }
        return null;
    }

    private static String letters(String label) {
        Matcher parts = SPLIT_WORD.matcher(label);
        if (!parts.find()) return label;
        StringBuffer joined = new StringBuffer();
        do {
            parts.appendReplacement(joined, SEPARATOR.matcher(parts.group()).replaceAll(""));
        } while (parts.find());
        return parts.appendTail(joined).toString();
    }

    /** Whose finger a press on something with these words is for. */
    static int whose(String label) {
        return captionOwner(caption(label));
    }

    private static String caption(String label) {
        return label.replace("\u00ad", "").replace("\u2060", "").replace("\u200d", "").replace("\ufeff", "");
    }

    private static String wholeCaption(String caption) {
        return caption.replace(" · ", "").replace("\u200b", "");
    }

    private static int captionOwner(String caption) {
        if (FILTER.matcher(caption).matches()) return JOY;
        // Try a whole split command as well, without joining parts of a longer title.
        String text = caption.replace(" · ", " ");
        String whole = wholeCaption(caption);
        if (!whole.equals(caption) && OWN_HAND.matcher(whole).matches()) return OWNER;
        String joined = letters(caption);
        if (!joined.equals(caption)) {
            return Math.max(classify(joined.replace(" · ", " ")), classify(text));
        }
        return classify(text);
    }

    private static int classify(String text) {
        String left = NO_ACT.matcher(text).replaceAll(" ");
        if (OWN_HAND.matcher(left).find()) return OWNER;
        boolean price = PRICE.matcher(left).find();
        if (!price && left.equals(text)) return POSSIBLE_ACT.matcher(text).find() || POSSIBLE_PURCHASE.matcher(text).find() ? ASK : JOY;
        if (POSSIBLE_PURCHASE.matcher(left).find()) return OWNER;
        if (price && PRICE.matcher(left.strip()).matches() && (text.startsWith("최소주문") || text.startsWith("최소 주문"))) return ASK;
        if (ACT.matcher(left).find()) return OWNER;
        // A card tells what it is besides what it costs. What names nothing but a price is a button that takes it.
        if (price && !RANGE.matcher(left).find() && PRICED.matcher(PRICE.matcher(left).replaceAll(" ")).replaceAll(" ").codePoints().noneMatch(Character::isLetter)) return OWNER;
        return ASK;
    }

    /** Refuses what is for the user's own finger, and what may be as long as nobody has said that it is harmless. */
    private void spare(String words) throws Refused {
        int whose = whose(words);
        if (whose == OWNER) throw new Refused(LEFT + cut(words, 40));
        if (whose == ASK && !cleared.contains(words)) throw new Doubt(words);
    }

    /** The same for a point, also where Android reports no button. */
    private void spare(Look on, int x, int y) throws Refused {
        Element e = at(on, x, y);
        if (e != null) {
            spare(e.label());
            if (e.head().isEmpty() && !e.node.isEditable()) {
                spareSubmission(on, e.box, e.layer);
                sparePoint(on, x, y);
            }
        } else sparePoint(on, x, y);
        String words = kept(on, x, y);
        if (words != null) spare(words);
    }

    private Look current(Look on) throws Refused {
        Look now = read(Integer.MAX_VALUE);
        if (now.window != on.window || !now.area.equals(on.area)) throw new Moved();
        return now;
    }

    /** A drag can submit at either end or anywhere along its path. Check even thin controls between the endpoints. */
    private void checkDrag(Look on, int[] from, int[] to) throws Refused {
        Look now = current(on);
        for (Look view : List.of(on, now)) {
            spare(view, from[0], from[1]);
            spare(view, to[0], to[1]);
            for (Element e : view.elements) if (crosses(e.box, from, to)) {
                spare(e.label());
                if (e.head().isEmpty() && !e.node.isEditable()) spareSubmission(view, e.box, e.layer);
            }
            for (Loose l : view.loose) if (l.box.height() < view.area.height() / 6 && crosses(l.box, from, to)) spare(l.words);
        }
    }

    private static boolean crosses(Rect box, int[] a, int[] b) {
        if (box.contains(a[0], a[1]) || box.contains(b[0], b[1])) return true;
        int left = Math.max(box.left, Math.min(a[0], b[0]));
        int right = Math.min(box.right, Math.max(a[0], b[0]));
        if (left > right) return false;
        if (a[0] == b[0]) return Math.max(a[1], b[1]) >= box.top && Math.min(a[1], b[1]) <= box.bottom;
        double slope = (double) (b[1] - a[1]) / (b[0] - a[0]);
        double y1 = a[1] + (left - a[0]) * slope;
        double y2 = a[1] + (right - a[0]) * slope;
        return Math.max(y1, y2) >= box.top && Math.min(y1, y2) <= box.bottom;
    }

    /** Where a finger reaches this element and nothing else: its middle, or else the largest part that is free. Null if there is none. */
    private int[] exposed(Look now, Element e) {
        Region free = new Region(e.box);
        Region above = new Region();
        for (AccessibilityWindowInfo w : ax.getWindows()) {
            if (w.getId() == e.node.getWindowId()) break;
            w.getRegionInScreen(above);
            free.op(above, Region.Op.DIFFERENCE);
        }
        for (Element other : now.elements) {
            if (other == e || other.layer != e.layer || e.inside(other) || !other.inside(e) && over(e, other) > 0) continue;
            // It may stand on this one, like a button on a map, or lie under it: see unsure().
            if (behind(now, other, e) && whose(other.label()) == JOY) continue;
            free.op(other.box, Region.Op.DIFFERENCE);
        }
        int[] at = {e.box.centerX(), e.box.centerY()};
        if (!free.contains(at[0], at[1])) {
            Rect best = largest(free);
            if (Math.min(best.width(), best.height()) < dp(8)) return null;
            at = new int[] {best.centerX(), best.centerY()};
        }
        return kept(now, at[0], at[1]) == null ? at : null;
    }

    private static Rect largest(Region region) {
        Rect best = new Rect();
        Rect part = new Rect();
        for (RegionIterator parts = new RegionIterator(region); parts.next(part); )
            if ((long) part.width() * part.height() > (long) best.width() * best.height()) best.set(part);
        return best;
    }

    /** More than 0 if {@code a} is drawn over {@code b}, less if under it, 0 if Android does not tell, as for a web page. */
    private static int over(Element a, Element b) {
        return over(a.spot, b.spot);
    }

    private static int over(Spot p, Spot q) {
        while (p.depth > q.depth) p = p.parent;
        while (q.depth > p.depth) q = q.parent;
        while (p.parent != q.parent) {
            p = p.parent;
            q = q.parent;
        }
        return p.turn == 0 || q.turn == 0 ? 0 : p.turn - q.turn;
    }

    /** Whether {@code other} is all around {@code e} and comes before it, which proves nothing where Android does not tell what is on top. */
    private static boolean behind(Look now, Element other, Element e) {
        return over(e, other) == 0 && other.box.contains(e.box) && now.elements.indexOf(other) < now.elements.indexOf(e);
    }

    /**
     * Whether a finger might press something else there. Something lies around it that may also lie over it; or it is small
     * and right next to another one, since apps report such places larger than they are, so that its middle may be the neighbour's.
     */
    private boolean unsure(Look now, Element e) {
        int least = dp(48);
        for (Element other : now.elements) {
            if (other == e || other.layer != e.layer || e.inside(other) || other.inside(e)) continue;
            if (behind(now, other, e)) return true;
            boolean beside = other.box.top < e.box.bottom && e.box.top < other.box.bottom
                    && (Math.abs(other.box.left - e.box.right) <= 1 || Math.abs(e.box.left - other.box.right) <= 1);
            boolean stacked = other.box.left < e.box.right && e.box.left < other.box.right
                    && (Math.abs(other.box.top - e.box.bottom) <= 1 || Math.abs(e.box.top - other.box.bottom) <= 1);
            if (beside && e.box.width() < least || stacked && e.box.height() < least) return true;
        }
        return false;
    }

    private int dp(int size) { return Math.round(size * ax.getResources().getDisplayMetrics().density); }

    /**
     * Presses like a finger. Android also takes a click for an element, but says yes to it when the app only listens for
     * touches, as maps do, and then nothing happens. The click is left for what no finger reaches for sure, and for the
     * second try ({@code again}) after a touch that did nothing. It never comes in addition.
     */
    private void tap(Look on, JSONObject in, boolean hold) throws Exception {
        Element e;
        int[] at;
        boolean touch = !on.systemPanel;
        if (in.has("id")) {
            e = element(on, in);
            spare(e.label());
            Look now = current(on);
            Element there = now.elements.stream().filter(n -> n.node.equals(e.node)).findFirst().orElseThrow(Moved::new);
            spare(there.label());
            if (!e.box.equals(there.box) || !there.state.equals(e.state)) throw new Moved();
            if (!ticked(e.label(), there.label(), now.at - on.at) && !(again(on, there.box.centerX(), there.box.centerY()) && renumbered(e.label(), there.label()))) throw new Moved();
            if (e.head().isEmpty()) checkContext(now, e, true);
            else {
                String row = besides(on).get(e);
                if (row != null && !row.isEmpty() && !row.equals(besides(now).get(there))) throw new Moved();
            }
            at = null;
            if (touch) {
                at = exposed(now, there);
                if (at != null && (hold ? there.node.isLongClickable() : there.node.isClickable()) && unsure(now, there) != in.optBoolean("again")) at = null;
            }
            touch = at != null;
            if (at == null) at = new int[] {e.box.centerX(), e.box.centerY()};
            if (e.head().isEmpty() && !e.node.isEditable()) {
                // An anonymous row can wrap the draft and a drawn, unreported send arrow.
                sparePoint(on, at[0], at[1]);
                sparePoint(now, at[0], at[1]);
            }
        } else {
            at = point(on, in, "x", "y");
            spare(on, at[0], at[1]);
            Look now = current(on);
            spare(now, at[0], at[1]);
            e = at(now, at[0], at[1]);
            Element previous = at(on, at[0], at[1]);
            if (e != null && e.head().isEmpty() || previous != null && previous.head().isEmpty()) {
                if (previous == null || e == null || !previous.node.equals(e.node)) throw new Moved();
                for (Element other : now.elements) {
                    if (other == e || other.layer != e.layer || !other.box.contains(at[0], at[1]) || e.inside(other)) continue;
                    if (whose(other.label()) == JOY) {
                        if (over(e, other) > 0) continue;
                        // When order is unknown, address the smaller node itself, never inject through the overlap.
                        if (!other.box.equals(e.box) && behind(now, other, e)) {
                            touch = false;
                            continue;
                        }
                    }
                    throw new Refused("overlapping controls here; nothing done");
                }
                checkContext(now, previous, false);
            }
            // Where Android knows of no button, it is one by what the model reads on it.
            String called = in.optString("called");
            if (called.isBlank() && (e == null || e.label().isEmpty())) throw new Refused("name what is drawn at this point before pressing it");
            spare(called);
        }
        if (e != null) spare(e.label());
        String name = e != null ? e.label() : in.optString("called");
        boolean once = ONCE.matcher(caption(name)).find();
        // Unless nothing at all came of the first press.
        if (once && pressedOnce && !in.optBoolean("again")) throw new Refused("already pressed for this request; it is under way: " + cut(name, 40));
        point(at[0], at[1], true, 100);
        shared();
        if (front().getWindowId() != on.window) throw new Moved();
        boolean before = pressedOnce;
        pressedOnce |= once;
        pressed = at;
        pressedAt = SystemClock.elapsedRealtime();
        try {
            if (touch) {
                gesture(stroke(at[0], at[1], at[0], at[1], hold ? Math.max(700, ViewConfiguration.getLongPressTimeout() + 200) : 45));
                return;
            }
            int action = hold ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
            if (!e.node.isEnabled() || !(hold ? e.node.isLongClickable() : e.node.isClickable())) throw new Refused("it did not accept the press");
            deliver();
            dispatched();
            if (!e.node.performAction(action)) {
                // Android stops waiting for the app after 5 s, but the app still gets the click.
                if (SystemClock.elapsedRealtime() - pressedAt > 4000) throw new TimeoutException("no answer to the click");
                throw new Refused(on.systemPanel ? "the named system control did not accept the press" : "it did not accept the press");
            }
        } catch (Refused none) {
            // A hold made no press, and lifts no protection of an earlier one.
            if (once) pressedOnce = none instanceof Held && before;
            throw none;
        }
    }

    private boolean besideField(Rect field, Rect button) {
        return !button.contains(field) && button.top < field.bottom + dp(48) && button.bottom > field.top
                && button.left <= field.right + dp(72) && button.right >= field.left - dp(72);
    }

    private void sparePoint(Look view, int x, int y) throws Refused {
        spareSubmission(view, new Rect(x, y, x + 1, y + 1), view.layerAt(x, y));
    }

    private void spareSubmission(Look view, Rect button, int layer) throws Refused {
        for (Element field : view.elements) if (field.layer == layer && field.node.isEditable() && besideField(field.box, button))
            throw new Refused(LEFT + "unnamed control beside a text field");
    }

    static boolean uriInput(boolean editable, boolean password, int type) {
        return editable && !password && (type & (InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION))
                == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    }

    /** Whether the enter key of this field gives what is typed to somebody, as in a chat. */
    private boolean sends(AccessibilityNodeInfo input) throws Refused {
        int type = input.getInputType();
        if (!input.isEditable() || input.isPassword() || sensitive(type)) return true;
        InputMethod method = ax.getInputMethod();
        EditorInfo field = method == null ? null : method.getCurrentInputEditorInfo();
        long until = SystemClock.elapsedRealtime() + 500;
        // The keyboard can add suggestion flags. Class, variation and line mode must still match the focused field.
        int relevant = InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        while (method != null && (field == null || field == stale || ((field.inputType ^ type) & relevant) != 0
                || !String.valueOf(input.getPackageName()).equals(field.packageName)
                || field.hintText != null && input.getHintText() != null && !field.hintText.toString().contentEquals(input.getHintText()))) {
            interrupted();
            if(SystemClock.elapsedRealtime() >= until) return true;
            SystemClock.sleep(30);
            field = method.getCurrentInputEditorInfo();
        }
        if (field == null || field.actionLabel != null && (SENDS.matcher(caption(field.actionLabel.toString())).find() || whose(field.actionLabel.toString()) != JOY)) return true;
        int key = field.imeOptions & EditorInfo.IME_MASK_ACTION;
        if (key == EditorInfo.IME_ACTION_SEND) return true;
        if (uriInput(input.isEditable(), input.isPassword(), type) && key == EditorInfo.IME_ACTION_GO) return false;
        // In a field of several lines it is a new line or, in a chat, the message; nothing tells which.
        if (input.isMultiLine()) return true;
        // Others do not say so either, and Android itself then calls it "next" or "done". There the button that does it stands beside the field or right under it.
        Look now = read(Integer.MAX_VALUE);
        // From the same look as what is around it: the keyboard may just be pushing everything up.
        Rect box = now.elements.stream().filter(e -> e.node.equals(input)).map(e -> e.box).findFirst().orElse(null);
        if (box == null) return true;
        Rect near = new Rect(0, box.top, Integer.MAX_VALUE, box.bottom + dp(48));
        for (Element e : now.elements) {
            if (e.node.equals(input) || e.node.isEditable() || !Rect.intersects(near, e.box)) continue;
            if (SENDS.matcher(caption(e.label())).find() || whose(e.label()) == OWNER) return true;
            if (e.label().isEmpty() && besideField(box, e.box)) return true;
        }
        for (Loose l : now.loose) if (Rect.intersects(near, l.box) && SENDS.matcher(caption(l.words)).find()) return true;
        return false;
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
        if (e.head().isEmpty()) checkContext(read(Integer.MAX_VALUE), e, true);
        // A picker shows its own value. Text only set on its field is read back by accessibility and changes nothing there:
        // the number has to be opened as a touch opens it, typed and confirmed. An open picker's field no longer stands
        // directly in it, and is told by its name among the app's views.
        AccessibilityNodeInfo around = e.node.getParent();
        String named = e.node.getViewIdResourceName();
        boolean picker = around != null && String.valueOf(around.getClassName()).endsWith("NumberPicker")
                || named != null && named.endsWith(":id/numberpicker_input");
        if (picker && !(e.node.isFocused() && e.node.getActionList().contains(AccessibilityAction.ACTION_IME_ENTER))) {
            try {
                tap(on, new JSONObject().put("id", in.getInt("id")), false);
            } catch (TimeoutException late) {
                // Only the field itself tells whether the touch opened it.
            }
            long until = SystemClock.elapsedRealtime() + 1500;
            while (!e.node.refresh() || !e.node.isFocused() || !e.node.getActionList().contains(AccessibilityAction.ACTION_IME_ENTER)) {
                interrupted();
                if (SystemClock.elapsedRealtime() >= until) throw new Refused("the picker did not open for typing");
                SystemClock.sleep(50);
            }
        }
        shared();
        InputMethod method = ax.getInputMethod();
        grant();
        stale = e.node.isFocused() || method == null ? null : method.getCurrentInputEditorInfo();
        e.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        // Confirming the number is an enter: kept from whatever that sends, as the enter step is.
        if (picker && (e.node.getWindowId() != on.window || sends(e.node))) throw new Refused(LEFT + "a number that is sent from here");
        Bundle text = new Bundle();
        shared();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, in.getString("text"));
        deliver();
        dispatched();
        if (!e.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) throw new Refused("text not accepted");
        if (picker) {
            deliver();
            if (!e.node.performAction(AccessibilityAction.ACTION_IME_ENTER.getId())) throw new Refused("the picker did not take the number");
            // Some pickers take the value only when the field is left.
            e.node.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS);
        }
    }

    /** Resolve the surface at the point before considering direction. Never choose a sibling by its scroll actions. */
    private static Pane at(Look look, int[] point, boolean upright, boolean onward) throws Refused {
        Pane inner = null;
        for (Pane p : look.panes) {
            if (!p.exposed.contains(point[0], point[1])) continue;
            if (inner == null || p.inside(inner) || inner.behind(p)) inner = p;
            else if (!inner.inside(p) && !p.behind(inner)) throw new Refused("cannot tell which list is on top here");
        }
        // Directionless pages can report BACKWARD only while their parent still moves forward on the other axis.
        // A known inner list at its end must never hand the request to its parent.
        for (Pane p = inner; p != null; p = p.parent) {
            if (!p.along(upright)) continue;
            if (p.known() || p.can(upright, onward)) return p;
        }
        if (inner != null && !inner.known()) throw new Refused("cannot confirm the list direction at this point");
        return null;
    }

    /** A child scrolling across our axis can pass the drag to its parent. Never assume that of a sibling. */
    private Rect room(Look look, Pane pane, boolean upright) {
        int window = pane == null ? look.window : pane.node.getWindowId();
        Region free = new Region();
        if (pane != null) free.set(pane.exposed);
        else for (Layer layer : look.layers) if (layer.root.getWindowId() == window) free.set(layer.exposed);
        for (Pane other : look.panes) {
            if (other == pane || other.node.getWindowId() != window || pane != null && pane.inside(other)) continue;
            if (pane != null && (other.behind(pane) || other.inside(pane) && (!other.along(upright) || !other.known()))) continue;
            free.op(other.box, Region.Op.DIFFERENCE);
        }
        Rect best = new Rect();
        Rect part = new Rect();
        for (RegionIterator parts = new RegionIterator(free); parts.next(part); ) {
            // Even a very low row can be scrolled when nothing covers it.
            if ((pane == null || !part.equals(pane.box)) && ((upright ? part.height() : part.width()) < dp(96)
                    || (upright ? part.width() : part.height()) < dp(24))) continue;
            if ((long) part.width() * part.height() > (long) best.width() * best.height()) best.set(part);
        }
        return best;
    }

    private Pane scroll(Look on, JSONObject in) throws Exception {
        String way = in.getString("way");
        boolean upright = way.equals("down") || way.equals("up");
        boolean onward = way.equals("down") || way.equals("right");
        if (!upright && !onward && !way.equals("left")) throw new Refused("unknown direction");
        int[] point = in.has("x") || in.has("y") ? point(on, in, "x", "y") : null;
        Look now = read(MAX_ELEMENTS);
        if (on.window != now.window || !on.area.equals(now.area) || !on.app.equals(now.app)) throw new Moved();
        Pane target = null;
        Rect list = null;
        boolean end = false;
        if (point != null) {
            Pane meant = at(on, point, upright, onward);
            target = at(now, point, upright, onward);
            if (meant == null || target == null) throw new Refused("no exposed list in that direction at this point");
            if (!target.node.equals(meant.node)) throw new Moved();
            end = !target.can(upright, onward);
            if (!end) list = room(now, target, upright);
        } else {
            // Compare siblings by size. An unknown pager with a known list inside must not claim the header.
            boolean covered = false;
            boolean uncertain = false;
            for (Pane p : now.panes) {
                if (target != null && p.node.getWindowId() != target.node.getWindowId()) break;
                if (!p.along(upright) || p.size() == 0 || p.exposed.isEmpty()) continue;
                if (target != null && p.size() <= target.size()) continue;
                if (!p.known() && now.panes.stream().anyMatch(child -> child.inside(p) && child.known()
                        && child.along(upright) && !child.exposed.isEmpty())) continue;
                if (!p.can(upright, onward)) {
                    if (p.known()) end = true; else uncertain = true;
                    continue;
                }
                Rect part = room(now, p, upright);
                if (part.isEmpty()) { covered = true; continue; }
                target = p;
                list = part;
            }
            // A map or game may take only a finger. Never fall back to that for a named, covered or exhausted list.
            if (target == null && uncertain) throw new Refused("cannot confirm which list can scroll in this direction");
            if (target == null && !end && !covered && !now.systemPanel) list = room(now, null, upright);
        }
        if (now.systemPanel) {
            shared();
            AccessibilityAction go = onward ? AccessibilityAction.ACTION_SCROLL_FORWARD : AccessibilityAction.ACTION_SCROLL_BACKWARD;
            if (point != null || target == null || !target.node.getActionList().contains(go)) throw new Refused("the system panel could not be scrolled");
            deliver();
            dispatched();
            if (!target.node.performAction(go.getId()))
                throw new Refused("the system panel could not be scrolled");
        } else {
            if (list == null && end) throw new Refused("this is the end of the list; what is sought is further " + (upright ? onward ? "up" : "down" : onward ? "left" : "right") + " or elsewhere");
            if (list == null || list.isEmpty()) throw new Refused("something lies on top of the list");
            if (target != null) scrollTrace = new ScrollTrace(target, upright);
            slide(list, upright, onward);
        }
        for (Pane current = target; current != null; current = current.parent) {
            for (Pane p : on.panes) if (p.node.equals(current.node)) {
                current.rows.addAll(p.rows);
                current.nestedRows.addAll(p.nestedRows);
                break;
            }
        }
        return target;
    }

    /** A good half page, leaving overlap. Slow to a stop before UP: Android can drop every MOVE of a stationary path. */
    private void slide(Rect list, boolean upright, boolean onward) throws Exception {
        int reach = (upright ? list.height() : list.width()) * 3 / 10;
        if (2 * reach <= ViewConfiguration.get(ax).getScaledTouchSlop()) throw new Refused("no room to scroll the list");
        int dx = upright ? 0 : onward ? -1 : 1;
        int dy = upright ? onward ? -1 : 1 : 0;
        int x = list.centerX(), y = list.centerY();
        int slowX = x + dx * (reach - 2), slowY = y + dy * (reach - 2);
        Path path = new Path();
        path.moveTo(x - dx * reach, y - dy * reach);
        path.lineTo(slowX, slowY);
        GestureDescription.StrokeDescription move = new GestureDescription.StrokeDescription(path, 0, 280, true);
        gesture(move); // Only a completed stroke can be continued; never retry a cancellation or timeout.
        Path tail = new Path();
        tail.moveTo(slowX, slowY);
        try {
            shared();
            deliver();
        } catch (Refused stop) {
            // The drag is already down. Release that contact in place, never start a new one or move it further.
            lift(stop, move.continueStroke(tail, 0, 80, false));
            throw stop;
        }
        tail.lineTo(x + dx * reach, y + dy * reach);
        // Two more pixels, far enough apart in time to shed the previous velocity and hold the last point before UP.
        send(move.continueStroke(tail, 0, 260, false));
        // The last stationary part produces no drawing in a static app. Finish the cursor's trip at the real endpoint.
        point(x + dx * reach, y + dy * reach, false, 80);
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
        shared();
        deliver();
        dispatched();
        send(strokes);
    }

    /** Lifts a contact that is down. Trouble with that does not replace a hold, or the part that went would not count. */
    private void lift(Refused why, GestureDescription.StrokeDescription still) throws Exception {
        try {
            send(still);
        } catch (Refused | TimeoutException | RuntimeException lost) {
            if (!(why instanceof Held)) throw lost;
            why.addSuppressed(lost);
        }
    }

    private void send(GestureDescription.StrokeDescription... strokes) throws Exception {
        GestureDescription.Builder all = new GestureDescription.Builder();
        for (GestureDescription.StrokeDescription s : strokes) all.addStroke(s);
        CompletableFuture<Boolean> sent = new CompletableFuture<>();
        boolean accepted = ax.dispatchGesture(all.build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) { sent.complete(true); }
            @Override public void onCancelled(GestureDescription g) { sent.complete(false); }
        }, null);
        long timeout = Math.max(2000, strokes[0].getDuration() + 1000);
        if (!accepted || !sent.get(timeout, TimeUnit.MILLISECONDS)) throw new Refused("touch was interrupted; not repeated");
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
        if (target.getPackageName().equals(avoid)) throw new Refused("not an available launcher");
        Intent intent = Intent.makeMainActivity(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (expected != null) {
            if (!expected.equals(target.flattenToString())) throw new Refused("launcher changed");
            if (target.getPackageName().equals(String.valueOf(front().getPackageName()))) return target.getPackageName();
        } else {
            // A sequence of screen actions needs the same starting point. Merely opening an app preserves its task.
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        interrupted();
        if (stopped) throw new Refused("stopped by the user");
        shared();
        deliver();
        if (expected == null) dispatched();
        ax.startActivity(intent);
        long until = SystemClock.elapsedRealtime() + 4000;
        while (SystemClock.elapsedRealtime() < until) {
            interrupted();
            if(stopped) throw new Refused("stopped by the user");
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
