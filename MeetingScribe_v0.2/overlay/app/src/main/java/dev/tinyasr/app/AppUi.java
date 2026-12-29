package dev.tinyasr.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared, dependency-free Persian UI components. */
final class AppUi {
    static final int BG = Color.rgb(246, 248, 252);
    static final int INK = Color.rgb(26, 39, 66);
    static final int MUTED = Color.rgb(101, 114, 138);
    static final int BLUE = Color.rgb(35, 93, 204);
    static final int LIGHT = Color.rgb(234, 241, 253);
    static final int RED = Color.rgb(194, 57, 68);
    static final int GREEN = Color.rgb(36, 119, 99);
    private AppUi() { }

    static int dp(Context context, int n) {
        return Math.round(context.getResources().getDisplayMetrics().density * n);
    }

    static GradientDrawable shape(Context context, int color, int radius, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(context, radius));
        if (strokeColor != 0) d.setStroke(dp(context, 1), strokeColor);
        return d;
    }

    static LinearLayout column(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return layout;
    }

    static TextView text(Context context, String s, int size, boolean bold, int color) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    static Button button(Context context, String title, boolean primary) {
        Button b = new Button(context);
        b.setAllCaps(false);
        b.setText(title);
        b.setTextSize(16);
        b.setTextColor(primary ? Color.WHITE : BLUE);
        b.setBackground(shape(context, primary ? BLUE : LIGHT, 14, 0));
        b.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        b.setMinimumHeight(dp(context, 56));
        return b;
    }

    static LinearLayout card(Context context) {
        LinearLayout c = column(context);
        c.setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18));
        c.setBackground(shape(context, Color.WHITE, 20, Color.rgb(228, 232, 240)));
        return c;
    }

    static LinearLayout.LayoutParams margins(Context context, int top, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(context, top), 0, dp(context, bottom));
        return p;
    }
}
