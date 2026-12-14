package org.locationbridge.source;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;

/** Front view of the MCDU faceplate. Dimensions below are in dp. */
final class McduHardware {
    private McduHardware() {}

    static Drawable chassis() { return new Chassis(); }
    static Drawable bezel() { return new Bezel(); }
    static Button lineKey(Context context, boolean right) {
        return new Key(context, "", right ? Style.RIGHT : Style.LEFT);
    }
    static Button key(Context context, String label) { return new Key(context, label, Style.FUNCTION); }
    static Button characterKey(Context context, String label, boolean round) {
        return new Key(context, label, round ? Style.NUMBER : Style.LETTER);
    }

    private enum Style { LEFT, RIGHT, FUNCTION, LETTER, NUMBER }

    private abstract static class Panel extends Drawable {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int alpha = 255;

        final float density() {
            Resources resources = getCallback() instanceof View
                    ? ((View) getCallback()).getResources() : Resources.getSystem();
            return resources.getDisplayMetrics().density;
        }

        @Override public final void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            float d = density();
            int save = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(d, d);
            drawPanel(canvas, bounds.width() / d, bounds.height() / d);
            canvas.restoreToCount(save);
        }

        abstract void drawPanel(Canvas canvas, float w, float h);

        final void color(int rgb) {
            paint.setColor(rgb);
            paint.setAlpha(alpha);
        }

        @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
        @Override public int getAlpha() { return alpha; }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @SuppressWarnings("deprecation") // Still abstract in Drawable.
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class Chassis extends Panel {
        @Override void drawPanel(Canvas c, float w, float h) {
            color(0xff596574);
            c.drawRect(0,0,w,h,paint);
            color(0xff181c20);
            c.drawRect(8,h-172,14,h-90,paint);
            c.drawRect(w-14,h-172,w-8,h-90,paint);
            fastener(c,10,10,-24);
            fastener(c,w-10,10,34);
            fastener(c,10,h-10,13);
            fastener(c,w-10,h-10,-41);
        }

        private void fastener(Canvas c, float x, float y, float angle) {
            int save = c.save();
            c.translate(x,y);
            color(0xff292f35);
            c.drawCircle(0,0,4.5f,paint);
            color(0xff757f88);
            c.drawCircle(0,0,3.85f,paint);
            c.rotate(angle);
            color(0xff272d32);
            c.drawRect(-2.7f,-.65f,2.7f,.65f,paint);
            c.drawRect(-.65f,-2.7f,.65f,2.7f,paint);
            c.restoreToCount(save);
        }
    }

    private static final class Bezel extends Panel {
        @Override public boolean getPadding(Rect padding) {
            int inset = Math.round(6*density());
            padding.set(inset,inset,inset,inset);
            return true;
        }

        @Override void drawPanel(Canvas c, float w, float h) {
            color(0xff252b31);
            c.drawRoundRect(0,0,w,h,2,2,paint);
            color(0xff000000);
            c.drawRoundRect(1.5f,1.5f,w-1.5f,h-1.5f,1,1,paint);
        }
    }

    /** Native buttons preserve text layout, accessibility and the entire cell as a hit target. */
    private static final class Key extends Button {
        private static final int WHITE = 0xfff1f0e7, DIM = 0xff9da3a6, CYAN = 0xff84edf2;
        private static final ColorStateList LEGEND = new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {android.R.attr.state_selected}, {}},
                new int[]{DIM, CYAN, WHITE});
        private static final Typeface FONT = Typeface.create(
                Typeface.create("sans-serif-condensed", Typeface.NORMAL), 550, false);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Style style;
        private final float density;
        private final boolean line, cardinal;

        Key(Context context, String label, Style style) {
            super(context);
            this.style = style;
            line = style == Style.LEFT || style == Style.RIGHT;
            cardinal = style == Style.LETTER && label.length() == 1 && "ENSW".contains(label);
            density = getResources().getDisplayMetrics().density;
            setStateListAnimator(null);
            setElevation(0);
            setBackground(null);
            setDefaultFocusHighlightEnabled(false);
            setMinWidth(0);
            setMinimumWidth(Math.round(48*density));
            setMinHeight(0);
            setMinimumHeight(Math.round(48*density));
            if (line) return;
            boolean function = style == Style.FUNCTION;
            int x = Math.round(5*density), y = Math.round((function ? 5 : 4)*density);
            setPadding(x,y,x,y);
            setAllCaps(false);
            setGravity(Gravity.CENTER);
            setIncludeFontPadding(false);
            setTypeface(FONT);
            setSingleLine(false);
            setMaxLines(label.contains("\n") ? 2 : 1);
            setTextColor(LEGEND);
            int size = function ? 13 : label.length() > 1 ? 14 : 18;
            if (label.contains("\n")) size = 11;
            setAutoSizeTextTypeUniformWithConfiguration(9,size,1,TypedValue.COMPLEX_UNIT_DIP);
            setText(label);
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float x = getWidth() / (2*density), y = getHeight() / (2*density);
            int save = c.save();
            c.scale(density,density);
            if (line) {
                // Mirror the entire left-hand key, including its index line towards the screen.
                if (style == Style.RIGHT) {
                    c.translate(2*x,0);
                    c.scale(-1,1);
                }
                c.translate(19,y+5);
                cap(c,12.5f,8.5f);
                paint.setColor(isEnabled() ? WHITE : DIM);
                c.drawRect(-6,-1,6,1,paint);
                c.drawRect(15,-.55f,24,.55f,paint);
            } else {
                c.translate(x,y);
                if (style == Style.FUNCTION) {
                    cap(c,x-2.6f,Math.min(16,y-2.5f));
                } else {
                    float half = Math.min(x,y)-2.5f;
                    if (style == Style.NUMBER) half = Math.min(15,half-1.5f);
                    else half = Math.min(16.5f,half);
                    cap(c,half,half);
                    if (cardinal) {
                        float r = Math.min(11,half-2.5f);
                        paint.setColor(isEnabled() ? WHITE : DIM);
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(1);
                        c.drawRect(-r,-r,r,r,paint);
                        paint.setStyle(Paint.Style.FILL);
                    }
                }
            }
            c.restoreToCount(save);
            if (!line) super.onDraw(c);
        }

        private void cap(Canvas c, float w, float h) {
            float radius = style == Style.NUMBER ? w : 1.2f;
            if (isFocused()) {
                paint.setColor(CYAN);
                c.drawRoundRect(-w-1.4f,-h-1.4f,w+1.4f,h+1.4f,radius+1.4f,radius+1.4f,paint);
            }
            paint.setColor(0xff111519);
            c.drawRoundRect(-w,-h,w,h,radius,radius,paint);
            paint.setColor(isPressed() ? 0xff405866 : 0xff25282c);
            c.drawRoundRect(-w+.8f,-h+.8f,w-.8f,h-.8f,radius-.8f,radius-.8f,paint);
        }
    }
}
