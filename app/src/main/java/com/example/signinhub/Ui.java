package io.github.sol01st.dailycheckin;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 统一视觉层：配色、字号、圆角、间距。
 *
 * 只用四档字号（28 / 17 / 13 / 11），避免层级靠字号堆叠。
 */
public final class Ui {
    public final int bg, card, cardAlt, ink, muted, accent, accentSoft, red, amber, line, onAccent;
    public final boolean dark;
    private final Context ctx;
    private final float density;

    public Ui(Context c) {
        ctx = c;
        density = c.getResources().getDisplayMetrics().density;
        dark = (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            bg = Color.rgb(15, 20, 18);
            card = Color.rgb(26, 33, 30);
            cardAlt = Color.rgb(34, 42, 38);
            ink = Color.rgb(232, 240, 235);
            muted = Color.rgb(150, 167, 158);
            accent = Color.rgb(48, 180, 132);
            accentSoft = Color.rgb(30, 42, 36);
            red = Color.rgb(255, 125, 105);
            amber = Color.rgb(224, 179, 84);
            line = Color.rgb(40, 49, 45);
            onAccent = Color.rgb(12, 20, 17);
        } else {
            bg = Color.rgb(245, 247, 246);
            card = Color.WHITE;
            cardAlt = Color.rgb(238, 242, 240);
            ink = Color.rgb(22, 39, 31);
            muted = Color.rgb(107, 122, 114);
            accent = Color.rgb(20, 107, 85);
            accentSoft = Color.rgb(231, 240, 236);
            red = Color.rgb(198, 74, 60);
            amber = Color.rgb(184, 134, 43);
            line = Color.rgb(233, 238, 235);
            onAccent = Color.WHITE;
        }
    }

    public int dp(float v) {
        return Math.round(v * density);
    }

    public Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    public Typeface regular() {
        return Typeface.create("sans-serif", Typeface.NORMAL);
    }

    // ---- 文本 ----

    public TextView text(String s, float sizeSp, int color, boolean bold) {
        TextView v = new TextView(ctx);
        v.setText(s);
        v.setTextSize(sizeSp);
        v.setTextColor(color);
        v.setTypeface(bold ? medium() : regular());
        v.setIncludeFontPadding(false);
        return v;
    }

    /** 胶囊按钮 */
    public TextView pill(String s, int bgColor, int fg, float sizeSp, float radiusDp) {
        TextView v = text(s, sizeSp, fg, true);
        v.setGravity(android.view.Gravity.CENTER);
        v.setBackground(fill(bgColor, radiusDp));
        v.setPadding(dp(12), dp(6), dp(12), dp(6));
        v.setMinWidth(0);
        v.setMinHeight(0);
        v.setSingleLine(true);
        return v;
    }

    // ---- 形状 ----

    public GradientDrawable fill(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    public GradientDrawable outline(int fillColor, int strokeColor, float radiusDp, float strokeDp) {
        GradientDrawable d = fill(fillColor, radiusDp);
        d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }

    public GradientDrawable circle(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    // ---- 布局 ----

    public void add(LinearLayout parent, View v, float topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topMarginDp);
        parent.addView(v, p);
    }

    public void addFixed(LinearLayout parent, View v, float widthDp, float heightDp, float leftDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(widthDp), dp(heightDp));
        p.leftMargin = dp(leftDp);
        parent.addView(v, p);
    }

    public LinearLayout row() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }

    public LinearLayout column() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static int statusColor(Ui ui, String status) {
        if ("SUCCESS".equals(status)) return ui.accent;
        if ("ALREADY".equals(status)) return ui.accent;
        if ("EXPIRED".equals(status) || "NO_TOKEN".equals(status)) return ui.amber;
        return ui.red;
    }
}