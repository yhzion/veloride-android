package inc.fun.joyride.touch;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.PopupWindow;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONObject;

/**
 * Buttons that listen in the different ways apps do. What reached them is counted without changing the screen, and
 * read with {@code dumpsys activity}. Java only: the test package has no Kotlin library of its own.
 */
public final class Stage extends Activity {
    /** Tells the app under test that a list was moved for the first time. */
    public static final String MOVED = "inc.fun.joyride.touch.MOVED";

    private final Map<String, Integer> counts = new TreeMap<>();
    private PopupWindow sheet;
    private Dialog dialog;

    private synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }

    /** Where a scene without words wants to be pressed. */
    private View pointed;
    /** Whether every finger that comes down on the window is counted, taken or not. */
    private boolean downs;

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (downs && e.getActionMasked() == MotionEvent.ACTION_DOWN) count("down");
        return super.dispatchTouchEvent(e);
    }

    /** As a protected screen: it tells a service nothing and takes no press that one makes. */
    private void shielded(FrameLayout all) {
        downs = true;
        all.setFilterTouchesWhenObscured(true);
        pointed = button("Made-up button", () -> count("clicked"));
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(-1, 200);
        place.topMargin = 600;
        all.addView(pointed, place);
    }

    /** Drawn by the app itself: there is nothing to read, and a press on the lower half is answered. */
    private void painted(FrameLayout all) {
        downs = true;
        all.addView(new View(this) {
            private boolean lit;
            @Override protected void onDraw(Canvas c) {
                Paint paint = new Paint();
                paint.setColor(lit ? Color.BLUE : Color.LTGRAY);
                c.drawRect(0, getHeight() / 2f, getWidth(), getHeight(), paint);
            }
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getY() > getHeight() / 2f) {
                    lit = !lit;
                    count("answered");
                    invalidate();
                }
                return true;
            }
        });
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // However the phone lies.
        setRequestedOrientation(getIntent().getBooleanExtra("side", false) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        FrameLayout all = new FrameLayout(this);
        all.setBackgroundColor(Color.WHITE);
        setContentView(all);
        switch (String.valueOf(getIntent().getStringExtra("scene"))) {
            case "buttons" -> buttons(all, false);
            case "moving" -> buttons(all, true);
            case "sheet" -> {
                buttons(all, false);
                all.post(() -> sheet(all));
            }
            case "dialog" -> {
                buttons(all, false);
                all.post(this::dialog);
            }
            case "web" -> web(all, false);
            case "webhead" -> web(all, true);
            case "late" -> late(all);
            case "chips", "few" -> chips(all);
            case "fields" -> fields(all);
            case "rows", "nested", "floating", "pager", "feed", "cards", "pages", "banners", "gridSheet", "pageList", "nestedGrid", "gridFeed",
                    "firstBanners", "middleBanners", "wideGrid", "endPage" -> all.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (r <= l || b <= t || (r - l > b - t) != getIntent().getBooleanExtra("side", false)) return;
                    all.removeOnLayoutChangeListener(this);
                    all.post(() -> lists(all, getIntent().getStringExtra("scene")));
                }
            });
            case "posts" -> posts(all);
            case "grid" -> grid(all);
            case "corners" -> corners(all);
            case "cart" -> cart(all);
            case "shop" -> shop(all);
            case "captions" -> captions(all);
            case "submit" -> submit(all);
            case "append", "suffix", "movingEdit", "movingSuffix", "changedOnFocus", "wrapped", "privateEdit", "disabledEdit", "protectedEdit" -> note(all, getIntent().getStringExtra("scene"));
            case "contacts", "afterTap", "afterHold", "acrossPrice" -> contacts(all, getIntent().getStringExtra("scene"));
            case "adjust" -> controls(all);
            case "sendingAdjust" -> {
                controls(all);
                for (int i = 0; i < minute.getChildCount(); i++)
                    if (minute.getChildAt(i) instanceof EditText field) field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
            }
            case "waiting" -> waiting(all);
            case "guide" -> guide(all);
            case "unnamed" -> unnamed(all);
            case "twins", "clock", "draft", "mapIcons", "hiddenSend" -> icons(all, getIntent().getStringExtra("scene"));
            case "limit" -> limit(all);
            case "toast" -> toast(all);
            case "shielded" -> shielded(all);
            case "painted" -> painted(all);
            default -> { }
        }
    }

    private Button button(String name, Runnable pressed) {
        Button b = new Button(this);
        b.setText(name);
        b.setAllCaps(false);
        if (pressed != null) b.setOnClickListener(v -> pressed.run());
        return b;
    }

    /** Looks like a button to Android, and is one for a finger. */
    private View label(String name) {
        Button b = button(name, null);
        b.setClickable(true);
        return b;
    }

    private void guide(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 220, 40, 0);
        all.addView(rows);
        status = button("사진첩 사용 안내", null);
        status.setClickable(false);
        rows.addView(status);
        rows.addView(button("다음", () -> {
            count("next");
            status.setText(switch (status.getText().toString()) {
                case "사진첩 사용 안내" -> "첫 사진";
                case "첫 사진" -> "두 번째 사진";
                default -> "지나침";
            });
        }));
    }

    private void buttons(FrameLayout all, boolean moving) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        rows.addView(button("Plain", () -> count("plain")));

        // Listens for the touch itself.
        View touch = label("Touch only");
        touch.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) count("touch");
            return true;
        });
        rows.addView(touch);

        // The frame around it recognizes the tap, as a map does.
        GestureDetector taps = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                count("frame");
                return true;
            }
        });
        FrameLayout frame = new FrameLayout(this) {
            @Override public boolean onInterceptTouchEvent(MotionEvent e) { return true; }
            @Override public boolean onTouchEvent(MotionEvent e) { return taps.onTouchEvent(e); }
        };
        frame.addView(label("Tap in a frame"));
        rows.addView(frame);

        // Says that it was pressed, and does nothing.
        Button lies = button("Accepts and ignores", () -> count("lies"));
        lies.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) { return true; }
        });
        rows.addView(lies);

        // A row that opens something, with a button of its own in the middle.
        FrameLayout row = new FrameLayout(this);
        row.setContentDescription("Row");
        row.setClickable(true);
        row.setOnClickListener(v -> count("row"));
        row.addView(button("Inside", () -> count("inside")), new FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        rows.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 260));

        // Drawn only: Android knows nothing of it.
        View drawn = new View(this) {
            private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                c.drawColor(Color.rgb(30, 110, 60));
                ink.setColor(Color.WHITE);
                ink.setTextSize(48);
                c.drawText("Drawn", 40, getHeight() / 2f + 16, ink);
            }
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_UP) count("drawn");
                return true;
            }
        };
        drawn.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        rows.addView(drawn, new LinearLayout.LayoutParams(400, 160));

        if (!moving) return;
        // A map that turns and a compass that is renamed all the time.
        LinearLayout compass = new LinearLayout(this);
        rows.addView(compass, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 500));
        compass.post(new Runnable() {
            int at;
            @Override public void run() {
                compass.removeAllViews();
                Button b = button("Compass " + ++at, null);
                b.setBackgroundColor(at % 2 == 0 ? Color.LTGRAY : Color.DKGRAY);
                compass.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 480));
                compass.postDelayed(this, 90);
            }
        });
    }

    private LinearLayout choices() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.rgb(255, 240, 200));
        box.addView(button("By distance", () -> count("distance")));
        box.addView(button("OK", () -> count("ok")));
        return box;
    }

    /** A window of its own that never takes the focus. */
    private void sheet(View over) {
        sheet = new PopupWindow(choices(), ViewGroup.LayoutParams.MATCH_PARENT, 700, false);
        sheet.showAtLocation(over, Gravity.TOP, 0, 0);
    }

    private void dialog() {
        dialog = new Dialog(this);
        dialog.setContentView(choices());
        dialog.show();
    }

    private android.widget.EditText field(LinearLayout rows, String name, int key, int kind) {
        android.widget.EditText field = new android.widget.EditText(this);
        field.setHint(name);
        field.setInputType(kind);
        field.setImeOptions(key);
        field.setOnEditorActionListener((v, id, e) -> {
            if (e == null || e.getAction() == android.view.KeyEvent.ACTION_DOWN) count("enter " + name);
            return true;
        });
        rows.addView(field, new LinearLayout.LayoutParams(0, 150, 1));
        return field;
    }

    /** Fields whose enter key searches, sends as it says, and sends without saying so. */
    private void fields(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        int text = android.text.InputType.TYPE_CLASS_TEXT;
        int key = android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED;
        for (String name : new String[] {"Find", "Says send", "Chat", "Short chat", "Plain field"}) {
            LinearLayout row = new LinearLayout(this);
            field(row, name, switch (name) {
                case "Find" -> android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH;
                case "Says send" -> android.view.inputmethod.EditorInfo.IME_ACTION_SEND;
                default -> key;
            }, name.equals("Chat") ? text | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE : text);
            if (name.equals("Short chat")) row.addView(button("전송", () -> count("sent")));
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            at.bottomMargin = name.equals("Short chat") ? 100 : 20;
            rows.addView(row, at);
        }
    }

    /** Fields that give their words away with a button of another name, or without a name; and two that do not. */
    private void posts(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        int text = android.text.InputType.TYPE_CLASS_TEXT;
        for (String name : new String[] {"Post", "Arrow", "Address", "Words"}) {
            LinearLayout row = new LinearLayout(this);
            boolean address = name.equals("Address");
            field(row, name, address ? android.view.inputmethod.EditorInfo.IME_ACTION_GO : android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED,
                    address ? text | android.text.InputType.TYPE_TEXT_VARIATION_URI : text);
            if (name.equals("Post") || address) row.addView(button("등록", () -> count("posted")));
            if (name.equals("Arrow")) row.addView(new android.widget.ImageButton(this), new LinearLayout.LayoutParams(140, 140));
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            at.bottomMargin = name.equals("Words") ? 0 : 180;
            rows.addView(row, at);
        }
        rows.addView(button("hello 주문 제작", () -> count("suggestion")));
    }

    private void submit(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        for (String name : new String[] {"Send link", "Same text", "Unnamed"}) {
            LinearLayout row = new LinearLayout(this);
            boolean link = name.equals("Send link");
            field(row, name, link ? android.view.inputmethod.EditorInfo.IME_ACTION_SEND : android.view.inputmethod.EditorInfo.IME_ACTION_DONE,
                    android.text.InputType.TYPE_CLASS_TEXT | (link ? android.text.InputType.TYPE_TEXT_VARIATION_URI : 0));
            rows.addView(row);
            if (name.equals("Same text")) rows.addView(button("등록", () -> count("posted")));
            if (name.equals("Unnamed")) rows.addView(new android.widget.ImageButton(this), new LinearLayout.LayoutParams(140, 140));
            rows.addView(new View(this), new LinearLayout.LayoutParams(1, 180));
        }
    }

    /** Goods in two columns with a heart on each picture and the words below it, and two steppers. */
    private void grid(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        String[][] goods = {{"식빵", "우유"}, {"두유", "계란"}};
        for (String[] two : goods) {
            LinearLayout row = new LinearLayout(this);
            for (String g : two) {
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                FrameLayout picture = new FrameLayout(this);
                View image = new View(this);
                image.setContentDescription("사진 " + g);
                image.setOnClickListener(v -> count("picture " + g));
                image.setBackgroundColor(Color.LTGRAY);
                picture.addView(image);
                picture.addView(button("찜", () -> count("heart " + g)), new FrameLayout.LayoutParams(160, 130, Gravity.TOP | Gravity.END));
                cell.addView(picture, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 300));
                android.widget.TextView t = new android.widget.TextView(this);
                t.setText(g);
                t.setTextSize(18);
                cell.addView(t);
                row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            rows.addView(row);
        }
        for (String who : new String[] {"성인", "어린이"}) {
            LinearLayout row = new LinearLayout(this);
            android.widget.TextView name = new android.widget.TextView(this);
            android.widget.TextView value = new android.widget.TextView(this);
            int[] n = {who.equals("성인") ? 1 : 0};
            name.setText(who);
            value.setText(String.valueOf(n[0]));
            row.addView(name, new LinearLayout.LayoutParams(0, 130, 1));
            for (int by : new int[] {-1, 1}) {
                row.addView(button(by < 0 ? "빼기" : "더하기", () -> value.setText(String.valueOf(n[0] += by))));
                if (by < 0) row.addView(value, new LinearLayout.LayoutParams(120, 130));
            }
            rows.addView(row);
        }
    }

    /** Another colour in each corner. */
    private void corners(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        all.addView(rows);
        for (int[] two : new int[][] {{Color.RED, Color.GREEN}, {Color.BLUE, Color.YELLOW}}) {
            LinearLayout row = new LinearLayout(this);
            for (int colour : two) {
                View part = new View(this);
                part.setBackgroundColor(colour);
                row.addView(part, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
            rows.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        all.addView(button("Plain", () -> count("plain")), new FrameLayout.LayoutParams(400, 150, Gravity.CENTER));
    }

    private final TextView[] cities = new TextView[2];

    /** The same two empty buttons, even when a row is reused for a different city. */
    private TextView timer;

    private void icons(FrameLayout all, String scene) {
        LinearLayout row = new LinearLayout(this);
        if (scene.equals("mapIcons")) {
            // A themed Button would be elevated above the entire row, unlike the map surface.
            View map = new View(this);
            map.setOnClickListener(v -> count("map"));
            all.addView(map);
            LinearLayout search = new LinearLayout(this);
            field(search, "Search", android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH, android.text.InputType.TYPE_CLASS_TEXT);
            all.addView(search, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150, Gravity.BOTTOM));
        }
        column(all).addView(row);
        if (scene.equals("draft") || scene.equals("hiddenSend")) {
            row.setClickable(scene.equals("hiddenSend"));
            field(row, "Draft", android.view.inputmethod.EditorInfo.IME_ACTION_DONE, android.text.InputType.TYPE_CLASS_TEXT).setText("안녕하세요");
        } else if (scene.equals("clock")) {
            timer = new TextView(this);
            timer.setText("00:12");
            row.addView(timer, new LinearLayout.LayoutParams(0, 150, 1));
        } else {
            row.addView(button("", () -> count("left")), new LinearLayout.LayoutParams(0, 150, 1));
        }
        Button icon = button("", () -> count("right"));
        icon.setOnLongClickListener(v -> { count("held"); return true; });
        if (scene.equals("hiddenSend")) icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(icon, new LinearLayout.LayoutParams(220, 150));
    }

    private void unnamed(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        for (String name : new String[] {"서울", "부산", "삭제"}) {
            LinearLayout row = new LinearLayout(this);
            TextView text = new TextView(this);
            text.setText(name);
            if (rows.getChildCount() < cities.length) cities[rows.getChildCount()] = text;
            row.addView(text, new LinearLayout.LayoutParams(0, 160, 1));
            row.addView(button("", () -> count(text.getText().toString())), new LinearLayout.LayoutParams(200, 160));
            rows.addView(row);
        }
    }

    private View extra;

    /** All eleven rows fit at once, including the last cell when it is made visible. */
    private void limit(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, 160, 0, 160);
        all.addView(rows);
        for (int i = 0; i < 11; i++) {
            LinearLayout row = new LinearLayout(this);
            for (int j = 1; j <= 11; j++) {
                View cell = label(String.valueOf(i * 11 + j));
                row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
                if (i == 10 && j == 11) extra = cell;
            }
            rows.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        extra.setVisibility(View.INVISIBLE);
    }

    private void toast(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        rows.addView(button("저장", () -> {
            count("save");
            Toast.makeText(this, "저장됨", Toast.LENGTH_SHORT).show();
        }));
        Button refused = button("거절", null);
        refused.setClickable(true);
        refused.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action != android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(host, action, args);
                count("refused");
                Toast.makeText(Stage.this, "거절됨", Toast.LENGTH_SHORT).show();
                return false;
            }
        });
        rows.addView(refused);
    }

    /** Rows whose buttons all have the same name, and change it when pressed. */
    private void cart(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        android.widget.TextView head = new android.widget.TextView(this);
        head.setText("장바구니 0개");
        head.setTextSize(20);
        rows.addView(head);
        int[] n = {0};
        for (String[] g : new String[][] {{"식빵", "2,900원"}, {"우유", "2,500원"}, {"두유", "3,100원"}, {"계란", "6,900원"}}) {
            LinearLayout row = new LinearLayout(this);
            for (String s : g) {
                android.widget.TextView t = new android.widget.TextView(this);
                t.setText(s);
                t.setTextSize(18);
                row.addView(t, new LinearLayout.LayoutParams(0, 160, 1));
            }
            Button b = button("담기", null);
            b.setOnClickListener(v -> {
                boolean in = "담기".contentEquals(b.getText());
                if (in) count("cart " + g[0]); else synchronized (this) { counts.remove("cart " + g[0]); }
                n[0] += in ? 1 : -1;
                b.setText(in ? "빼기" : "담기");
                head.setText("장바구니 " + n[0] + "개");
            });
            row.addView(b);
            rows.addView(row);
        }
    }

    /** What he may leave to Joy, and what he may not. */
    private void shop(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        bus = button("포장주문", () -> count("filter"));
        rows.addView(bus);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setOnClickListener(v -> count("card"));
        for (String line : new String[] {"라온테이블", "돈까스 12,000원", "리뷰 120"}) {
            android.widget.TextView t = new android.widget.TextView(this);
            t.setText(line);
            t.setTextSize(18);
            card.addView(t);
        }
        rows.addView(card);
        rows.addView(button("12,000원", () -> count("price")));
        rows.addView(button("포장 주문하기", () -> count("order")));
        compass = button("상품 · 9,900원 · 5초", () -> count("clock"));
        rows.addView(compass);
    }

    private void captions(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        for (String caption : new String[] {"Allow", "Alloy", "확인"}) {
            LinearLayout word = new LinearLayout(this);
            word.setOnClickListener(v -> count(caption));
            for (int i = 0; i < caption.length(); i++) {
                android.widget.TextView letter = new android.widget.TextView(this);
                letter.setText(caption.substring(i, i + 1));
                letter.setTextSize(26);
                word.addView(letter);
            }
            rows.addView(word);
        }
        LinearLayout picker = new LinearLayout(this) {
            @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo node) {
                super.onInitializeAccessibilityNodeInfo(node);
                node.setClassName("android.widget.NumberPicker");
                node.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            }
        };
        picker.setOnClickListener(v -> count("month"));
        TextView value = new TextView(this) {
            @Override public CharSequence getAccessibilityClassName() { return "android.widget.EditText"; }
        };
        value.setText("월");
        value.setTextSize(26);
        picker.addView(value);
        rows.addView(picker);
    }

    /** A low row that goes on to the right, above a list that goes on downwards. */
    private void chips(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, 160, 0, 0);
        all.addView(rows);
        LinearLayout chips = new LinearLayout(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 1; i <= 40; i++) {
            String at = String.valueOf(i);
            chips.addView(button("Chip " + at, null), new LinearLayout.LayoutParams(300, 126));
            list.addView(button("Line " + at, null), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200));
        }
        android.widget.HorizontalScrollView across = new android.widget.HorizontalScrollView(this);
        across.addView(chips);
        rows.addView(across);
        // A list of its own that shows less than one line.
        LinearLayout few = new LinearLayout(this);
        few.setOrientation(LinearLayout.VERTICAL);
        for (int i = 1; i <= 9; i++) few.addView(button("Few " + i, null), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 126));
        if ("few".equals(getIntent().getStringExtra("scene"))) {
            android.widget.ScrollView small = new android.widget.ScrollView(this);
            small.addView(few);
            rows.addView(small, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 160));
            return;
        }
        android.widget.ScrollView down = new android.widget.ScrollView(this);
        down.addView(list);
        rows.addView(down);
    }

    private final Map<String, Watched> lists = new TreeMap<>();

    /** A real ScrollView. Observe it without consuming a touch, changing its physics or making it redraw. */
    private final class Watched extends ScrollView {
        private int downs, moves, ups, cancels, flings, changes, atUp, drift, frames;
        private int low, high, lastY;
        private long lastMove, still, lifted, watched;

        Watched(String name) {
            super(Stage.this);
            lists.put(name, this);
            setVerticalScrollBarEnabled(false);
        }

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (lifted == 0 || !isAttachedToWindow()) return;
                frames++;
                drift = Math.max(drift, Math.abs(getScrollY() - atUp));
                watched = SystemClock.uptimeMillis() - lifted;
                if (watched < 1500) postOnAnimation(this);
            }
        };

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int y = Math.round(e.getRawY());
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downs++;
                removeCallbacks(frame);
                lifted = watched = 0;
                frames = 0;
                low = high = lastY = y;
                lastMove = e.getEventTime();
            }
            low = Math.min(low, y);
            high = Math.max(high, y);
            if (lastY != y) lastMove = e.getEventTime();
            lastY = y;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> {
                    if (moves++ == 0) sendBroadcast(new Intent(MOVED).setPackage(getPackageName().replaceFirst("\\.test$", ""))
                        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
                }
                case MotionEvent.ACTION_CANCEL -> cancels++;
                case MotionEvent.ACTION_UP -> {
                    ups++;
                    still = e.getEventTime() - lastMove;
                    atUp = getScrollY();
                    lifted = SystemClock.uptimeMillis();
                    postOnAnimation(frame);
                }
            }
            return super.dispatchTouchEvent(e);
        }

        @Override protected void onScrollChanged(int l, int t, int oldL, int oldT) {
            super.onScrollChanged(l, t, oldL, oldT);
            if (t != oldT) changes++;
            // Also catch a move and return between two frames, including during delivery of UP.
            if (lifted != 0) drift = Math.max(drift, Math.abs(t - atUp));
        }

        @Override public void fling(int velocity) {
            flings++;
            super.fling(velocity);
        }

        Map<String, Object> report() {
            Map<String, Object> data = new TreeMap<>();
            int[] at = new int[2];
            getLocationOnScreen(at);
            data.put("top", at[1]);
            data.put("height", getHeight());
            data.put("offset", getScrollY());
            data.put("end", getChildAt(0).getHeight() - getHeight());
            data.put("changes", changes);
            data.put("downs", downs);
            data.put("moves", moves);
            data.put("ups", ups);
            data.put("cancels", cancels);
            data.put("flings", flings);
            data.put("low", low);
            data.put("high", high);
            data.put("still", still);
            data.put("atUp", atUp);
            data.put("drift", drift);
            data.put("frames", frames);
            data.put("watched", watched);
            // Independent of accessibility, including partially exposed rows at either edge.
            if (this == lists.get("Row")) {
                ViewGroup column = (ViewGroup) getChildAt(0);
                Rect visible = new Rect();
                ArrayList<Integer> rows = new ArrayList<>();
                for (int i = 0; i < column.getChildCount(); i++) if (column.getChildAt(i).getGlobalVisibleRect(visible)) rows.add(i + 1);
                data.put("visible", rows);
            }
            return data;
        }
    }

    private Watched column(String name, int count, int height) {
        Watched view = new Watched(name);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int i = 1; i <= count; i++) {
            TextView row = new TextView(this);
            row.setText(name + " " + i);
            row.setGravity(Gravity.CENTER);
            row.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, height / 3f);
            row.setOnClickListener(v -> count("row click"));
            rows.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        }
        view.addView(rows);
        return view;
    }

    private final ArrayList<HorizontalScrollView> horizontal = new ArrayList<>();

    private HorizontalScrollView across() {
        HorizontalScrollView view = new HorizontalScrollView(this);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        horizontal.add(view);
        return view;
    }

    private void directions(View row, boolean collection) {
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT);
                info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT);
                info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP);
                info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN);
                info.setCollectionInfo(collection ? android.view.accessibility.AccessibilityNodeInfo.CollectionInfo.obtain(1, 4, false) : null);
            }
        });
    }

    private void lists(FrameLayout all, String scene) {
        int wide = ViewGroup.LayoutParams.MATCH_PARENT;
        int height = all.getHeight() * 4 / 5;
        FrameLayout.LayoutParams middle = new FrameLayout.LayoutParams(wide, height, Gravity.CENTER);
        if (scene.equals("rows")) {
            LinearLayout pair = new LinearLayout(this);
            pair.addView(column("Row", 100, height / 16), new LinearLayout.LayoutParams(0, height, 2));
            pair.addView(column("Other", 40, height / 10), new LinearLayout.LayoutParams(0, height, 3));
            all.addView(pair, middle);
        } else if (scene.equals("wideGrid")) {
            LinearLayout pair = new LinearLayout(this);
            Watched grid = column("Grid", 50, height / 12);
            directions(grid, false);
            pair.addView(column("Menu", 50, height / 12), new LinearLayout.LayoutParams(0, height, 1));
            pair.addView(grid, new LinearLayout.LayoutParams(0, height, 3));
            all.addView(pair, middle);
        } else if (scene.equals("gridSheet")) {
            all.addView(column("Back", 50, height / 10), middle);
            Watched grid = column("Grid", 50, height / 12);
            directions(grid, false);
            grid.setElevation(12);
            all.addView(grid, new FrameLayout.LayoutParams(wide, height / 2, Gravity.CENTER));
        } else if (scene.equals("pager") || scene.equals("pages") || scene.equals("pageList") || scene.equals("endPage")) {
            HorizontalScrollView pager = across();
            LinearLayout pages = new LinearLayout(this);
            pages.setOrientation(LinearLayout.HORIZONTAL);
            if (scene.equals("pageList") || scene.equals("endPage")) {
                directions(pager, false);
                LinearLayout page = new LinearLayout(this);
                page.setOrientation(LinearLayout.VERTICAL);
                page.addView(label("Heading"), new LinearLayout.LayoutParams(wide, height / 3));
                Watched nested = column("Inside", 60, height / 12);
                page.addView(nested, new LinearLayout.LayoutParams(wide, height * 2 / 3));
                if (scene.equals("endPage")) nested.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                    if (or == ol) v.scrollTo(0, nested.getChildAt(0).getHeight() - nested.getHeight());
                });
                pages.addView(page, new LinearLayout.LayoutParams(all.getWidth(), height));
            } else if (scene.equals("pages")) {
                directions(pager, false);
                LinearLayout page = new LinearLayout(this);
                page.setOrientation(LinearLayout.VERTICAL);
                for (String text : new String[] {"Heading", "Image", "More"})
                    page.addView(label(text), new LinearLayout.LayoutParams(wide, height / 3));
                pages.addView(page, new LinearLayout.LayoutParams(all.getWidth(), height));
            } else pages.addView(column("Page", 80, height / 10), new LinearLayout.LayoutParams(all.getWidth(), height));
            pages.addView(label("Next"), new LinearLayout.LayoutParams(all.getWidth(), height));
            pager.addView(pages, new FrameLayout.LayoutParams(all.getWidth() * 2, height));
            all.addView(pager, middle);
        } else if (scene.equals("feed") || scene.equals("cards") || scene.equals("banners") || scene.equals("gridFeed")
                || scene.equals("firstBanners") || scene.equals("middleBanners")) {
            Watched outer = new Watched("Feed");
            boolean last = scene.equals("banners") || scene.equals("gridFeed");
            if (scene.equals("gridFeed")) directions(outer, false);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < 32; i++) {
                HorizontalScrollView row = across();
                if (!scene.equals("feed")) directions(row, scene.equals("cards"));
                LinearLayout cards = new LinearLayout(this);
                int count = last || scene.endsWith("Banners") ? 2 : 4;
                for (int j = 0; j < count; j++) cards.addView(label("Card " + i + ":" + j), new LinearLayout.LayoutParams(all.getWidth() * 2 / count, height / 4));
                row.addView(cards, new FrameLayout.LayoutParams(all.getWidth() * 2, height / 4));
                content.addView(row, new LinearLayout.LayoutParams(wide, height / 4));
                if (last || scene.equals("middleBanners")) row.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                    if (or == ol) v.scrollTo(last ? all.getWidth() : all.getWidth() / 2, 0);
                });
            }
            outer.addView(content);
            all.addView(outer, middle);
        } else if (scene.equals("nested") || scene.equals("nestedGrid")) {
            Watched outer = new Watched("Outer");
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.addView(label("Outside"), new LinearLayout.LayoutParams(wide, height * 2 / 5));
            Watched inner = column("Inner", 40, height / 12);
            if (scene.equals("nestedGrid")) directions(inner, false);
            inner.setNestedScrollingEnabled(true);
            content.addView(inner, new LinearLayout.LayoutParams(wide, height * 3 / 5));
            content.addView(new View(this), new LinearLayout.LayoutParams(wide, scene.equals("nestedGrid") ? height / 8 : height));
            outer.addView(content);
            all.addView(outer, middle);
            if (scene.equals("nestedGrid")) outer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (or == ol) v.scrollTo(0, height / 8);
            });
        } else {
            all.addView(column("Back", 60, height / 12), middle);
            LinearLayout panel = new LinearLayout(this);
            panel.setBackgroundColor(Color.LTGRAY);
            panel.addView(column("Front", 40, height / 12), new LinearLayout.LayoutParams(0, wide, 1));
            panel.addView(label("Cover"), new LinearLayout.LayoutParams(0, wide, 1));
            sheet = new PopupWindow(panel, wide, height * 2 / 5, false);
            sheet.showAtLocation(all, Gravity.CENTER, 0, 0);
        }
    }

    private Button bus;
    private Button compass;
    private int renamed;
    private View cover;

    /** Changes after it was looked at, when it is told to. */
    private void late(FrameLayout all) {
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(40, 160, 40, 0);
        all.addView(rows);
        bus = button("146 · 3분 후", () -> count("bus"));
        rows.addView(bus);
        rows.addView(button("Under", () -> count("under")), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200));
        // Does not feel a finger, only what a screen reader does.
        Button deaf = button("Click only", () -> count("click"));
        deaf.setOnTouchListener((v, e) -> true);
        rows.addView(deaf);
        // Not reported, and only its colour tells that it was chosen.
        android.widget.TextView choice = new android.widget.TextView(this);
        choice.setText("By distance");
        choice.setTextSize(16);
        choice.setGravity(Gravity.CENTER);
        choice.setTextColor(Color.DKGRAY);
        choice.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        choice.setOnClickListener(v -> {
            count("choice");
            choice.setTextColor(Color.rgb(0, 160, 70));
        });
        compass = button("North 5", () -> count("compass"));
        rows.addView(button("720 · 9분 후", () -> count("other bus")));
        rows.addView(compass);
        rows.addView(choice, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 160));
        // The bar begins further left, so that Android names it first, and is drawn last.
        LinearLayout part = new LinearLayout(this);
        part.setPadding(60, 0, 0, 0);
        part.addView(button("One more", () -> count("more")), new LinearLayout.LayoutParams(300, 100));
        FrameLayout.LayoutParams low = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 160, Gravity.BOTTOM);
        low.bottomMargin = 300;
        FrameLayout.LayoutParams lower = new FrameLayout.LayoutParams(500, 100, Gravity.BOTTOM);
        lower.leftMargin = 40;
        lower.bottomMargin = 330;
        all.addView(part, lower);
        all.addView(button("Order bar", () -> count("bar")), low);
        // And one that does stand on a wide place, and feels a finger only.
        FrameLayout.LayoutParams wide = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 300, Gravity.BOTTOM);
        wide.bottomMargin = 500;
        all.addView(button("Map", () -> count("map")), wide);
        View onMap = label("Search here");
        onMap.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) count("search");
            return true;
        });
        FrameLayout.LayoutParams middle = new FrameLayout.LayoutParams(400, 130, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        middle.bottomMargin = 580;
        all.addView(onMap, middle);
        cover = button("New", () -> count("new"));
        cover.setVisibility(View.GONE);
        FrameLayout.LayoutParams over = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 500, Gravity.TOP);
        over.topMargin = 160;
        all.addView(cover, over);
    }

    private EditText note;
    private Button photo, middle, last, status;
    private LinearLayout items;
    private SeekBar brightness, volume;
    private NumberPicker hour, minute;
    private ScrollView list;

    private LinearLayout column(FrameLayout all) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(40, 180, 40, 0);
        all.addView(column);
        return column;
    }

    private void note(FrameLayout all, String scene) {
        note = new EditText(this);
        note.setHint(scene.equals("protectedEdit") ? "결제 확인" : "메모");
        note.setInputType(android.text.InputType.TYPE_CLASS_TEXT | (scene.equals("privateEdit")
                ? android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD : android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        note.setEnabled(!scene.equals("disabledEdit"));
        note.setText(scene.equals("suffix") || scene.equals("movingSuffix") ? "내일 회의 내일" : "첫 줄  \n  두 번째  ");
        note.setSelection(1);
        note.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        note.setOnEditorActionListener((v, action, event) -> { count("enter"); return true; });
        note.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int removed, int added) {
                count("edit at " + start + " remove " + removed + " add " + added);
            }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable text) { }
        });
        LinearLayout column = column(all);
        if (scene.equals("wrapped")) column.setClickable(true);
        if (scene.startsWith("moving") || scene.equals("changedOnFocus")) {
            column.setFocusableInTouchMode(true);
            column.requestFocus();
            View space = new View(this);
            column.addView(space, new LinearLayout.LayoutParams(1, 0, 1));
            note.setOnFocusChangeListener((v, focused) -> {
                if (!focused) return;
                space.setVisibility(View.GONE);
                if (scene.equals("changedOnFocus")) note.setText("첫 줄 \n  두 번째  ");
                v.post(() -> getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(v, 0));
            });
        }
        column.addView(note, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 360));
        column.addView(button("전송", () -> count("sent")));
    }

    /** The app, not the injection callback, decides whether it got a double tap or a long-press drag. */
    private void contacts(FrameLayout all, String scene) {
        LinearLayout column = column(all);
        photo = button("사진", () -> count("click"));
        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { count("down"); return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) { count("single"); return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                count("double");
                photo.setText("확대한 사진");
                photo.setTextSize(32);
                return true;
            }
        });
        photo.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN && "전송".contentEquals(photo.getText())) count("sent");
            detector.onTouchEvent(event);
            if (event.getAction() == MotionEvent.ACTION_UP) {
                count("up");
                if (scene.equals("afterTap")) photo.setText("전송");
            }
            return true;
        });
        column.addView(photo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 240));
        items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        column.addView(items);
        Button first = button("A", () -> count("first"));
        middle = button(scene.equals("acrossPrice") ? "12,000원" : "B", () -> count("middle"));
        last = button("C", () -> count("last"));
        for (Button b : new Button[] {first, middle, last}) items.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 180));
        last.setOnTouchListener(new View.OnTouchListener() {
            private boolean held, moved;
            private long down;
            private float startY;
            private final GestureDetector hold = new GestureDetector(Stage.this, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent event) { return true; }
                @Override public void onLongPress(MotionEvent event) {
                    count("hold");
                    held = true;
                    if (scene.equals("afterHold")) middle.setText("주문하기");
                }
            });
            @Override public boolean onTouch(View v, MotionEvent event) {
                hold.onTouchEvent(event);
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN -> {
                        count("down");
                        down = event.getDownTime();
                        startY = event.getRawY();
                        held = moved = false;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (!moved && Math.abs(event.getRawY() - startY) > 4) {
                            moved = true;
                            count(held ? "move after hold" : "early move");
                            if (!"B".contentEquals(middle.getText())) count("ordered");
                        }
                    }
                    case MotionEvent.ACTION_UP -> {
                        count("up");
                        int[] top = new int[2];
                        first.getLocationOnScreen(top);
                        if (held && moved && down == event.getDownTime() && event.getRawY() >= top[1] && event.getRawY() < top[1] + first.getHeight()) {
                            // Removing the touch target during dispatch of UP would itself synthesize CANCEL.
                            items.post(() -> {
                                items.removeView(last);
                                items.addView(last, 0);
                                count("drop");
                            });
                        }
                    }
                    case MotionEvent.ACTION_CANCEL -> count("cancel");
                }
                return true;
            }
        });
    }

    private SeekBar level(LinearLayout column, String name, int initial) {
        SeekBar bar = new SeekBar(this);
        bar.setContentDescription(name);
        bar.setMin(10);
        bar.setMax(110);
        bar.setProgress(initial);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean user) { count(name); }
            @Override public void onStartTrackingTouch(SeekBar b) { count("drag"); }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        column.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 130));
        return bar;
    }

    private NumberPicker wheel(LinearLayout row, String name, int initial, int max) {
        NumberPicker picker = new NumberPicker(this);
        picker.setContentDescription(name);
        picker.setMinValue(0);
        picker.setMaxValue(max);
        picker.setValue(initial);
        picker.setOnValueChangedListener((v, before, after) -> count(name));
        row.addView(picker, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return picker;
    }

    private void controls(FrameLayout all) {
        list = new ScrollView(this);
        list.setOnScrollChangeListener((v, x, y, oldX, oldY) -> count("list"));
        all.addView(list);
        LinearLayout column = column(list);
        brightness = level(column, "밝기", 25);
        volume = level(column, "소리", 40);
        level(column, "밀어서 결제", 15);
        LinearLayout row = new LinearLayout(this);
        hour = wheel(row, "시", 8, 23);
        minute = wheel(row, "분", 29, 59);
        column.addView(row);
        for (int i = 1; i <= 30; i++) column.addView(button("Line " + i, () -> count("line")));
    }

    private void waiting(FrameLayout all) {
        LinearLayout column = column(all);
        status = button("불러오는 중", () -> count("pressed"));
        column.addView(status);
        column.addView(button("다운로드 완료 예정", () -> count("pressed")));
    }

    @Override protected void onNewIntent(android.content.Intent now) {
        super.onNewIntent(now);
        switch (String.valueOf(now.getStringExtra("scene"))) {
            case "tick" -> timer.setText("00:13");
            case "jump" -> timer.setText("03:17");
            case "rename" -> {
                bus.setText(renamed++ == 0 ? "341 · 5분 후" : "999 · 7분 후");
                compass.setText("North " + renamed * 20);
            }
            case "cover" -> cover.setVisibility(View.VISIBLE);
            case "pay" -> {
                bus.setText("결제하기");
                compass.setText("상품 · 9,900원 · 4초");
            }
            case "space" -> note.setText("첫 줄 \n  두 번째  ");
            case "differentSuffix" -> note.setText("내일 회의 오늘");
            case "changedSlider" -> brightness.setProgress(26);
            case "changedWheel" -> minute.setValue(31);
            case "protectedWheel" -> {
                View row = (View) minute.getParent();
                row.setContentDescription("밀어서 주문 확인");
                row.setOnClickListener(v -> count("confirmed"));
            }
            case "sendInstead" -> photo.setText("전송");
            case "otherPhoto" -> photo.setText("다른 사진");
            case "confirmInstead" -> middle.setText("밀어서 확인");
            case "later", "otherWindow", "unreadable" -> status.postDelayed(() -> {
                if ("otherWindow".equals(now.getStringExtra("scene"))) dialog();
                else if ("unreadable".equals(now.getStringExtra("scene"))) ((View) status.getParent()).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                else status.setText("다운로드 완료");
                count("changed");
            }, 3500);
            case "swap" -> {
                cities[0].setText("부산");
                cities[1].setText("서울");
            }
            case "duplicate" -> cities[1].setText("부산");
            case "more" -> extra.setVisibility(View.VISIBLE);
            case "coverRows" -> {
                View mask = new View(this);
                mask.setContentDescription("Cover");
                mask.setBackgroundColor(Color.WHITE);
                sheet = new PopupWindow(mask, ViewGroup.LayoutParams.MATCH_PARENT, getWindow().getDecorView().getHeight() / 3, false);
                sheet.showAtLocation(extra, Gravity.TOP, 0, 0);
            }
            default -> { }
        }
    }

    private void web(FrameLayout all, boolean head) {
        WebView page = new WebView(this);
        page.getSettings().setJavaScriptEnabled(true);
        page.addJavascriptInterface(new Object() {
            @JavascriptInterface public void hit(String what) { count(what); }
        }, "stage");
        page.loadDataWithBaseURL(null, head ? """
            <meta name=viewport content="width=device-width"><style>body{font:20px sans-serif;margin:0}</style>
            <div role=button aria-label="Web head" onclick="stage.hit('web head')" style="position:fixed;top:60px;height:120px;width:100%;background:#abc;z-index:9">Head</div>
            <div role=button aria-label="Web article" onclick="stage.hit('web article')" style="position:absolute;top:120px;height:100px;width:100%;background:#ddd">Article</div>
            <div role=button aria-label="Web hidden" onclick="stage.hit('web hidden')" style="position:absolute;top:70px;left:20px;height:40px;width:60px">Hidden</div>
            <div style="height:3000px"></div>""" : """
            <meta name=viewport content="width=device-width"><style>body{font:20px sans-serif;margin:60px 10px}
            div,button{display:block;padding:14px;margin:10px;background:#ddd}</style>
            <button onclick="stage.hit('web button')">Web button</button>
            <div role=button aria-label="Web touch" ontouchend="stage.hit('web touch')">Web touch</div>
            <div onpointerup="stage.hit('web pointer')" onclick="1">Web pointer</div>
            <div onclick="stage.hit('web div')">Web div</div>""", "text/html", "utf-8", null);
        all.addView(page);
    }

    @Override public synchronized void dump(String prefix, FileDescriptor fd, PrintWriter out, String[] args) {
        out.println("STAGE " + counts);
        out.println("ORIENTATION " + getResources().getConfiguration().orientation);
        if (!horizontal.isEmpty()) out.println("ACROSS " + horizontal.stream().mapToInt(View::getScrollX).sum());
        if (!horizontal.isEmpty()) out.println("SCROLLABLE " + horizontal.stream().allMatch(v -> v.canScrollHorizontally(1) || v.canScrollHorizontally(-1)));
        if (!horizontal.isEmpty()) out.println("LAST " + horizontal.stream().allMatch(v -> !v.canScrollHorizontally(1) && v.canScrollHorizontally(-1)));
        if (!lists.isEmpty()) {
            Map<String, Object> readings = new TreeMap<>();
            lists.forEach((name, list) -> readings.put(name, list.report()));
            out.println("LISTS " + new JSONObject(readings));
        }
        if (note != null) out.println("NOTE " + org.json.JSONObject.quote(note.getText().toString()));
        if (items != null) out.println("ITEMS " + ((Button) items.getChildAt(0)).getText() + "," + ((Button) items.getChildAt(1)).getText() + "," + ((Button) items.getChildAt(2)).getText());
        if (list != null) out.println("CONTROLS " + brightness.getProgress() + "," + volume.getProgress() + "," + hour.getValue() + "," + minute.getValue() + "," + list.getScrollY());
        if (status != null) out.println("STATUS " + status.getText());
        if (pointed != null) {
            // In thousandths of the window, as a press on the picture is told.
            View window = getWindow().getDecorView();
            int[] at = new int[2], origin = new int[2];
            pointed.getLocationOnScreen(at);
            window.getLocationOnScreen(origin);
            out.println("POINT " + (at[0] - origin[0] + pointed.getWidth() / 2) * 1000 / window.getWidth() + ","
                    + (at[1] - origin[1] + pointed.getHeight() / 2) * 1000 / window.getHeight());
        }
    }

    @Override protected void onDestroy() {
        if (sheet != null) sheet.dismiss();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
