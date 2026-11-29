package com.shelf.reader;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * The reader's one-page / two-page button, drawn in gold. It shows what a tap switches to: a
 * small open book for two pages side by side, or a single page with a folded corner for one.
 */
final class SpreadIcon extends View {
    private final float d;
    private boolean openBook = true;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    SpreadIcon(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.7f * d);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setColor(BookView.GOLD);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor((BookView.GOLD & 0x00FFFFFF) | 0x26000000);
        text.setStyle(Paint.Style.STROKE);
        text.setStrokeWidth(1.2f * d);
        text.setStrokeCap(Paint.Cap.ROUND);
        text.setColor((BookView.GOLD & 0x00FFFFFF) | 0x8C000000);
        setClickable(true);
    }

    /** True to show the open book (a tap gives two pages), false for a single page. */
    void showOpenBook(boolean on) {
        openBook = on;
        setContentDescription(on ? "Two pages side by side" : "One page");
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(Math.round(50 * d), Math.round(46 * d));
    }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        if (openBook) {
            drawOpenBook(c, cx, cy);
        } else {
            drawPage(c, cx, cy);
        }
    }

    /** Two pages bowing gently from the spine, with a few lines of text on each. */
    private void drawOpenBook(Canvas c, float cx, float cy) {
        float half = 11.5f * d, h = 8f * d, sag = 2.2f * d;
        float top = cy - h, bottom = cy + h;
        for (int side = -1; side <= 1; side += 2) {
            float edge = cx + side * half;
            path.reset();
            path.moveTo(cx, top + sag);
            path.quadTo(cx + side * half * 0.45f, top - sag * 0.6f, edge, top);
            path.lineTo(edge, bottom - sag * 0.4f);
            path.quadTo(cx + side * half * 0.45f, bottom - sag * 1.6f, cx, bottom + sag * 0.2f);
            path.close();
            c.drawPath(path, fill);
            c.drawPath(path, line);
            // Lines of text, following the curve of the page.
            for (int i = 0; i < 3; i++) {
                float y = top + sag + 3.6f * d + i * 3.4f * d;
                float a = cx + side * 3.2f * d, b = cx + side * (half - 3f * d) * (i == 2 ? 0.7f : 1f);
                c.drawLine(a, y, b, y - side * side * 0.5f * d, text);
            }
        }
        c.drawLine(cx, top + sag, cx, bottom + sag * 0.2f, line);
    }

    /** One page with its corner turned down. */
    private void drawPage(Canvas c, float cx, float cy) {
        float w = 7.5f * d, h = 9.5f * d, fold = 4.5f * d;
        float l = cx - w, r = cx + w, t = cy - h, b = cy + h;
        path.reset();
        path.moveTo(l, t);
        path.lineTo(r - fold, t);
        path.lineTo(r, t + fold);
        path.lineTo(r, b);
        path.lineTo(l, b);
        path.close();
        c.drawPath(path, fill);
        c.drawPath(path, line);
        path.reset();
        path.moveTo(r - fold, t);
        path.lineTo(r - fold, t + fold);
        path.lineTo(r, t + fold);
        c.drawPath(path, line);
        for (int i = 0; i < 4; i++) {
            float y = t + 7f * d + i * 3.3f * d;
            float end = i == 3 ? cx + 1f * d : r - 3f * d;
            c.drawLine(l + 3f * d, y, end, y, text);
        }
    }
}
