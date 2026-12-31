package io.leno.music;

import android.app.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import static io.leno.music.Art.*;
import static android.view.ViewGroup.LayoutParams.*;

abstract class Screen extends Activity {
    private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(1.8f);

    int dp(int value) { return value < 0 ? value : Math.round(value * getResources().getDisplayMetrics().density); }
    int width() { return getResources().getConfiguration().screenWidthDp; }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    void add(LinearLayout into, View view, int w, int h) { add(into, view, w, h, 0); }
    void add(LinearLayout into, View view, int w, int h, float weight) {
        into.addView(view, new LinearLayout.LayoutParams(dp(w), dp(h), weight));
    }
    void space(LinearLayout into, int height) { add(into, new Space(this), 1, height); }
    void pad(View view, int start, int end) { view.setPadding(dp(start), 0, dp(end), 0); }

    TextView label(String text, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setIncludeFontPadding(false);
        if (bold) v.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        return v;
    }

    TextView center(String text, int size, int color, boolean bold) {
        TextView v = label(text, size, color, bold);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    void touch(View v, Runnable action) {
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x28FF4D6D), null, round(PURE_WHITE, dp(16))));
        v.setOnClickListener(ignore -> action.run());
    }

    Icon button(Mark mark, String description, int size, int color, Runnable action) {
        Icon v = new Icon(this, mark, color, size);
        v.setContentDescription(description);
        touch(v, action);
        return v;
    }

    LinearLayout pill(Mark icon, String text, boolean filled, Runnable action) {
        LinearLayout b = row();
        b.setGravity(Gravity.CENTER);
        int color = filled ? PURE_WHITE : INK;
        pad(b, 14, 16);
        b.setBackground(filled ? accentPill(dp(24)) : roundStroke(WASH, LINE, dp(1), dp(24)));
        add(b, new Icon(this, icon, filled ? PURE_WHITE : GREEN, 16), 18, 24);
        add(b, new Space(this), 6, 1);
        add(b, label(text, 14, color, true), WRAP_CONTENT, 36);
        touch(b, action);
        return b;
    }

    LinearLayout pair(String title, String sub, int size) {
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER_VERTICAL);
        add(box, label(title, size, INK, true), MATCH_PARENT, WRAP_CONTENT);
        space(box, 4);
        add(box, label(sub, 12, MUTED, false), MATCH_PARENT, WRAP_CONTENT);
        return box;
    }

    FrameLayout cover(Song song, int radius, int noteSize, int maxDim) {
        FrameLayout box = new FrameLayout(this);
        box.setBackground(round(WASH, dp(radius)));
        box.setClipToOutline(true);
        box.addView(new Icon(this, Mark.NOTE, GREEN, noteSize));
        ImageView image = new ImageView(this);
        box.addView(image, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        if (song != null) Art.cover(image, song, maxDim);
        return box;
    }

    LinearLayout section(String title, Mark mark, String action, Runnable callback) {
        LinearLayout bar = row();
        pad(bar, 20, 14);
        add(bar, label(title, 18, INK, true), 0, 50, 1);
        if (callback != null) {
            LinearLayout item = row();
            pad(item, 8, 8);
            add(item, new Icon(this, mark, GREEN, 16), 18, 40);
            add(item, label(" " + action, 13, GREEN, true), WRAP_CONTENT, 40);
            touch(item, callback);
            add(bar, item, WRAP_CONTENT, 42);
        }
        return bar;
    }

    final class Sheet {
        final Dialog dialog = new Dialog(Screen.this);
        final LinearLayout base = column();
        final LinearLayout body = column();

        Sheet(String title) {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            Window win = dialog.getWindow();
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setGravity(Gravity.BOTTOM);
            win.setDimAmount(0.62f);
            dialog.setCanceledOnTouchOutside(true);
            base.setBackground(roundStroke(CARD_HI, LINE, dp(1), dp(26)));
            base.setPadding(dp(12), dp(10), dp(12), dp(22));
            View handle = new View(Screen.this);
            handle.setBackground(round(0xff384258, dp(3)));
            add(base, handle, 38, 4);
            space(base, 6);
            LinearLayout heading = row();
            pad(heading, 12, 0);
            add(heading, label(title, 19, INK, true), 0, 54, 1);
            add(heading, button(Mark.CLOSE, "关闭", 20, MUTED, dialog::dismiss), 46, 46);
            add(base, heading, MATCH_PARENT, 54);
            ScrollView scroll = new ScrollView(Screen.this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int max = dp((int) (getResources().getConfiguration().screenHeightDp * .58));
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(
                        Math.min(max, MeasureSpec.getSize(heightSpec)), MeasureSpec.AT_MOST));
                }
            };
            scroll.addView(body);
            add(base, scroll, MATCH_PARENT, WRAP_CONTENT);
            dialog.setContentView(base);
        }

        void option(Mark mark, String text, Runnable action) {
            LinearLayout entry = row();
            pad(entry, 12, 12);
            int color = mark == Mark.TRASH ? DANGER : INK;
            add(entry, new Icon(Screen.this, mark, mark == Mark.TRASH ? DANGER : GREEN, 21), 24, 50);
            add(entry, new Space(Screen.this), 14, 1);
            add(entry, label(text, 16, color, false), 0, 52, 1);
            touch(entry, () -> { dialog.dismiss(); action.run(); });
            add(body, entry, MATCH_PARENT, 52);
        }

        void show() {
            dialog.show();
            dialog.getWindow().setLayout(MATCH_PARENT, WRAP_CONTENT);
            base.setTranslationY(dp(28));
            base.setAlpha(.7f);
            base.animate().translationY(0).alpha(1f).setDuration(190).setInterpolator(EASE_OUT).start();
        }
    }

    void confirm(String question, Runnable action) {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setMessage(question).setNegativeButton("取消", null)
            .setPositiveButton("确定", (dialog, which) -> action.run()).show();
    }
}
