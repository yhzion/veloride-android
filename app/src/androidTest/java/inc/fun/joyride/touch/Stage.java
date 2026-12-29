package inc.fun.joyride.touch;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.Map;
import java.util.TreeMap;

/**
 * Buttons that listen in the different ways apps do. What reached them is counted without changing the screen, and
 * read with {@code dumpsys activity}. Java only: the test package has no Kotlin library of its own.
 */
public final class Stage extends Activity {
    private final Map<String, Integer> counts = new TreeMap<>();
    private PopupWindow sheet;
    private Dialog dialog;

    private synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }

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
            case "posts" -> posts(all);
            case "grid" -> grid(all);
            case "corners" -> corners(all);
            case "cart" -> cart(all);
            case "shop" -> shop(all);
            case "submit" -> submit(all);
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

    @Override protected void onNewIntent(android.content.Intent now) {
        super.onNewIntent(now);
        switch (String.valueOf(now.getStringExtra("scene"))) {
            case "rename" -> {
                bus.setText(renamed++ == 0 ? "341 · 5분 후" : "999 · 7분 후");
                compass.setText("North " + renamed * 20);
            }
            case "cover" -> cover.setVisibility(View.VISIBLE);
            case "pay" -> {
                bus.setText("결제하기");
                compass.setText("상품 · 9,900원 · 4초");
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
    }

    @Override protected void onDestroy() {
        if (sheet != null) sheet.dismiss();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
