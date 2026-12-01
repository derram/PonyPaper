package uk.cpjsmith.ponypaper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import java.io.File;

/**
 * Cover-crop preview for one album image. A drag pans the picture under the
 * crosshair. The stored point is the source location the dream keeps centred
 * when that image is cropped.
 */
final class BackgroundFocalEditor extends View {

    private Bitmap bitmap;
    private float focalX = BackgroundFit.FOCAL_CENTER;
    private float focalY = BackgroundFit.FOCAL_CENTER;
    private float lastTouchX;
    private float lastTouchY;
    private final int maxHeightPx;
    private final BackgroundFit.Dest dest = new BackgroundFit.Dest();
    private final Rect src = new Rect();
    private final Rect dst = new Rect();
    private final float[] panOut = new float[2];
    private final Paint shade = new Paint();
    private final Paint markDark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markLight = new Paint(Paint.ANTI_ALIAS_FLAG);

    BackgroundFocalEditor(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        maxHeightPx = Math.max(1, Math.round(screenH * 0.62f));
        shade.setColor(0xff1a1a1a);
        markDark.setStyle(Paint.Style.STROKE);
        markDark.setStrokeWidth(3f * density);
        markDark.setColor(0xff000000);
        markLight.setStyle(Paint.Style.STROKE);
        markLight.setStrokeWidth(1.5f * density);
        markLight.setColor(0xffffffff);
        setClickable(true);
    }

    /**
     * Downsampled preview. {@code maxEdge} is the longest decoded side.
     * Null when the file is not a decodable image.
     */
    static Bitmap decodePreview(File file, int maxEdge) {
        if (file == null || !file.isFile() || maxEdge < 1) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while (sample < 64 && longest / (sample * 2) >= maxEdge) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    void setBitmap(Bitmap bitmap) {
        this.bitmap = bitmap;
        invalidate();
    }

    void setFocal(float focalX, float focalY) {
        this.focalX = BackgroundFit.clampFocal(focalX);
        this.focalY = BackgroundFit.clampFocal(focalY);
        invalidate();
    }

    float getFocalX() {
        return focalX;
    }

    float getFocalY() {
        return focalY;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (widthMode == MeasureSpec.UNSPECIFIED || width <= 0) {
            width = Math.round(dp(320f));
        }
        int height = Math.round(width * 16f / 9f);
        if (height > maxHeightPx) height = maxHeightPx;
        if (height < 1) height = 1;
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int viewW = getWidth();
        int viewH = getHeight();
        canvas.drawRect(0, 0, viewW, viewH, shade);
        if (bitmap == null || bitmap.isRecycled() || viewW <= 0 || viewH <= 0) return;
        BackgroundFit.layoutFocal(bitmap.getWidth(), bitmap.getHeight(),
                viewW, viewH, false, focalX, focalY, dest);
        src.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
        dst.set(dest.left, dest.top, dest.right, dest.bottom);
        canvas.drawBitmap(bitmap, src, dst, null);
        float markX = dest.left + focalX * dest.width();
        float markY = dest.top + focalY * dest.height();
        drawMark(canvas, markX, markY);
    }

    private void drawMark(Canvas canvas, float x, float y) {
        float arm = dp(18f);
        float radius = dp(10f);
        canvas.drawLine(x - arm, y, x + arm, y, markDark);
        canvas.drawLine(x, y - arm, x, y + arm, markDark);
        canvas.drawCircle(x, y, radius, markDark);
        canvas.drawLine(x - arm, y, x + arm, y, markLight);
        canvas.drawLine(x, y - arm, x, y + arm, markLight);
        canvas.drawCircle(x, y, radius, markLight);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                float x = event.getX();
                float y = event.getY();
                pan(x - lastTouchX, y - lastTouchY);
                lastTouchX = x;
                lastTouchY = y;
                return true;
            default:
                return true;
        }
    }

    private void pan(float dx, float dy) {
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0 || bitmap == null || bitmap.isRecycled()) return;
        BackgroundFit.panFocal(bitmap.getWidth(), bitmap.getHeight(),
                viewW, viewH, focalX, focalY, dx, dy, panOut);
        focalX = panOut[0];
        focalY = panOut[1];
        invalidate();
    }

    private float dp(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
