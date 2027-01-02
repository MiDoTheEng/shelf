package com.shelf.reader;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.StateListAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.widget.TextView;

/**
 * The warm look shared by all the apps: a cream page, white cards, one accent, and a card with a sun over hills.
 * Everything is a still picture: nothing loops, so an idle screen costs no battery.
 */
final class Warm {
    static final int ACC = 0xFF8E3450, PAGE = 0xFFF7F3EC, CARD = 0xFFFFFFFF, BODY = 0xFF1A1620, MUTED = 0xFF6A6672,
            LINE = 0xFFECE5DA, TINT = 0xFFF6E1E6, GOOD = 0xFF1B8150, BAD = 0xFFC62F3B;
    private static final int SKY1 = 0xFFB4566F, SKY2 = 0xFF8E3450, SKY3 = 0xFF3F1424, FAR = 0xFF762A42, NEAR = 0xFF34101E, SUN = 0xFFFFE3A0;

    private Warm() {}

    static float px(Context c, float dp) { return dp * c.getResources().getDisplayMetrics().density; }

    static GradientDrawable round(Context c, int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(c, r));
        return g;
    }

    /** A white card with a thin edge. */
    static GradientDrawable card(Context c, float r) {
        GradientDrawable g = round(c, CARD, r);
        g.setStroke(Math.max(1, Math.round(px(c, 1))), LINE);
        return g;
    }

    static GradientDrawable main(Context c, float r) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{SKY1, ACC});
        g.setCornerRadius(px(c, r));
        return g;
    }

    /** Ripple, and a small sink-and-spring while pressed. */
    static void press(View v, Drawable bg) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1F402810), bg, null));
        StateListAnimator s = new StateListAnimator();
        s.addState(new int[]{android.R.attr.state_pressed}, scale(0.96f, 90));
        s.addState(new int[]{}, scale(1f, 240));
        v.setStateListAnimator(s);
    }

    private static AnimatorSet scale(float to, long ms) {
        AnimatorSet a = new AnimatorSet();
        a.playTogether(ObjectAnimator.ofFloat(null, View.SCALE_X, to), ObjectAnimator.ofFloat(null, View.SCALE_Y, to));
        a.setDuration(ms);
        if (to == 1f) a.setInterpolator(new android.view.animation.OvershootInterpolator(2.5f));
        return a;
    }

    static Typeface heavy() {
        return android.os.Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, 800, false) : Typeface.DEFAULT_BOLD;
    }

    /** The page with a soft light of the accent at the top. */
    static Drawable page() { return new Light(false, 0); }

    /** The sun over two hills. */
    static Drawable sky(Context c, float r) { return new Light(true, px(c, r)); }

    /** Big white writing for the sky card. */
    static void big(TextView t) {
        t.setTypeface(heavy());
        t.setTextColor(0xFFFFFFFF);
        t.setLineSpacing(0, 0.95f);
    }

    /** A small dark pill for the sky card. */
    static void pill(TextView t) {
        Context c = t.getContext();
        t.setTextColor(0xFFFFFFFF);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(round(c, 0x40000000, 50));
        t.setPadding((int) px(c, 12), (int) px(c, 6), (int) px(c, 12), (int) px(c, 6));
    }

    private static final class Light extends Drawable {
        private final boolean sky;
        private final float r;
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG), flat = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path(), far = new Path(), near = new Path();
        private final RectF box = new RectF();
        private float d = 1;

        Light(boolean sky, float r) { this.sky = sky; this.r = r; d = android.content.res.Resources.getSystem().getDisplayMetrics().density; }

        @Override protected void onBoundsChange(Rect o) {
            box.set(o);
            float x = o.left, y = o.top, w = o.width(), h = o.height();
            if (w <= 0 || h <= 0) return;
            if (!sky) {
                base.setColor(PAGE);
                glow.setShader(new RadialGradient(x + w, y, w * 0.95f, (SKY1 & 0xFFFFFF) | 0x3D000000, SKY1 & 0xFFFFFF, Shader.TileMode.CLAMP));
                return;
            }
            base.setShader(new LinearGradient(x, y, x + w, y + h, new int[]{SKY1, SKY2, SKY3}, null, Shader.TileMode.CLAMP));
            glow.setShader(new RadialGradient(x + w * 0.67f, y + sunY(), w * 0.42f, 0x8CFFE3A0, 0x00FFE3A0, Shader.TileMode.CLAMP));
            float k = Math.min(h * 0.34f, 84 * d), b = y + h;
            clip.reset(); clip.addRoundRect(box, r, r, Path.Direction.CW);
            far.reset(); far.moveTo(x, b - k * 0.35f);
            far.cubicTo(x + w * 0.25f, b - k * 0.1f, x + w * 0.45f, b - k * 0.55f, x + w * 0.68f, b - k * 0.9f);
            far.cubicTo(x + w * 0.82f, b - k * 1.1f, x + w * 0.92f, b - k * 0.95f, x + w, b - k * 0.75f);
            far.lineTo(x + w, b); far.lineTo(x, b); far.close();
            near.reset(); near.moveTo(x + w * 0.34f, b);
            near.cubicTo(x + w * 0.55f, b - k * 0.15f, x + w * 0.75f, b - k * 0.55f, x + w, b - k * 0.42f);
            near.lineTo(x + w, b); near.close();
        }

        private float sunY() { return Math.min(box.height() * 0.34f, 62 * d); }

        @Override public void draw(Canvas c) {
            if (!sky) { c.drawRect(box, base); c.drawRect(box, glow); return; }
            c.save();
            c.clipPath(clip);
            c.drawRect(box, base);
            c.drawRect(box, glow);
            flat.setColor(SUN); c.drawCircle(box.left + box.width() * 0.67f, box.top + sunY(), Math.min(30 * d, box.height() * 0.16f), flat);
            flat.setColor(FAR); c.drawPath(far, flat);
            flat.setColor(NEAR); c.drawPath(near, flat);
            c.restore();
        }

        @Override public void getOutline(android.graphics.Outline o) { o.setRoundRect(getBounds(), r); }
        @Override public void setAlpha(int v) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
