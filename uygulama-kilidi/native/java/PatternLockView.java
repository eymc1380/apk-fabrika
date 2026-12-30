package com.erhan.uygulamakilidi;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Native 3x3 Desen Kilidi Görünümü — akıcı dokunma, ara nokta tamamlama ve gizli çizgi modu.
 */
public class PatternLockView extends View {
    public interface OnPatternListener {
        void onPatternComplete(String patternCsv);
    }

    private final Paint dotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final float[] nodeX = new float[9];
    private final float[] nodeY = new float[9];
    private final List<Integer> selected = new ArrayList<>();

    private float touchX = -1f;
    private float touchY = -1f;
    private boolean drawing = false;
    private boolean errorState = false;
    private boolean hidePath = false;
    private boolean vibrateEnabled = true;
    private float hitRadius = 48f;
    private OnPatternListener listener;

    public PatternLockView(Context context) {
        super(context);
        init();
    }

    public PatternLockView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        float d = getResources().getDisplayMetrics().density;

        dotRingPaint.setStyle(Paint.Style.STROKE);
        dotRingPaint.setStrokeWidth(2f * d);
        dotRingPaint.setColor(Color.parseColor("#334155"));

        dotFillPaint.setStyle(Paint.Style.FILL);
        dotFillPaint.setColor(Color.parseColor("#64748B"));

        activeRingPaint.setStyle(Paint.Style.STROKE);
        activeRingPaint.setStrokeWidth(2.6f * d);
        activeRingPaint.setColor(Color.parseColor("#22D3EE"));

        activeFillPaint.setStyle(Paint.Style.FILL);
        activeFillPaint.setColor(Color.parseColor("#6366F1"));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(4.5f * d);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setColor(Color.parseColor("#AA22D3EE"));
    }

    public void setOnPatternListener(OnPatternListener l) {
        this.listener = l;
    }

    public void setHidePath(boolean hide) {
        this.hidePath = hide;
        invalidate();
    }

    public void setVibrateEnabled(boolean enabled) {
        this.vibrateEnabled = enabled;
    }

    public void showErrorAndClear() {
        errorState = true;
        invalidate();
        postDelayed(new Runnable() {
            @Override
            public void run() {
                clearPattern();
            }
        }, 550L);
    }

    public void clearPattern() {
        selected.clear();
        drawing = false;
        errorState = false;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int side = Math.min(w, h);
        float pad = side * 0.16f;
        float step = (side - 2f * pad) / 2f;
        float ox = (w - side) / 2f + pad;
        float oy = (h - side) / 2f + pad;
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                int idx = r * 3 + c;
                nodeX[idx] = ox + c * step;
                nodeY[idx] = oy + r * step;
            }
        }
        hitRadius = step * 0.36f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        int ringColor = errorState ? Color.parseColor("#F43F5E") : Color.parseColor("#22D3EE");
        int fillColor = errorState ? Color.parseColor("#F43F5E") : Color.parseColor("#6366F1");
        int lineColor = errorState ? Color.parseColor("#CCF43F5E") : Color.parseColor("#AA22D3EE");
        activeRingPaint.setColor(ringColor);
        activeFillPaint.setColor(fillColor);
        linePaint.setColor(lineColor);

        // Bağlantı çizgisi
        if (!hidePath && !selected.isEmpty()) {
            for (int i = 0; i < selected.size() - 1; i++) {
                int a = selected.get(i);
                int b = selected.get(i + 1);
                canvas.drawLine(nodeX[a], nodeY[a], nodeX[b], nodeY[b], linePaint);
            }
            if (drawing && touchX >= 0 && touchY >= 0) {
                int last = selected.get(selected.size() - 1);
                canvas.drawLine(nodeX[last], nodeY[last], touchX, touchY, linePaint);
            }
        }

        // 9 nokta
        for (int i = 0; i < 9; i++) {
            boolean isSel = !hidePath && selected.contains(i);
            float outerR = isSel ? 22f * d : 16f * d;
            float innerR = isSel ? 8.5f * d : 5.5f * d;
            canvas.drawCircle(nodeX[i], nodeY[i], outerR, isSel ? activeRingPaint : dotRingPaint);
            canvas.drawCircle(nodeX[i], nodeY[i], innerR, isSel ? activeFillPaint : dotFillPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float x = event.getX();
        float y = event.getY();
        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                errorState = false;
                selected.clear();
                drawing = true;
                touchX = x;
                touchY = y;
                checkHit(x, y);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!drawing) return false;
                touchX = x;
                touchY = y;
                checkHit(x, y);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!drawing) return false;
                drawing = false;
                invalidate();
                if (!selected.isEmpty() && listener != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < selected.size(); i++) {
                        if (i > 0) sb.append("-");
                        sb.append(selected.get(i));
                    }
                    listener.onPatternComplete(sb.toString());
                }
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void checkHit(float x, float y) {
        for (int i = 0; i < 9; i++) {
            if (selected.contains(i)) continue;
            float dx = x - nodeX[i];
            float dy = y - nodeY[i];
            if (dx * dx + dy * dy <= hitRadius * hitRadius) {
                if (!selected.isEmpty()) {
                    int prev = selected.get(selected.size() - 1);
                    int mid = findMidNode(prev, i);
                    if (mid >= 0 && !selected.contains(mid)) {
                        selected.add(mid);
                    }
                }
                selected.add(i);
                if (vibrateEnabled) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                }
                break;
            }
        }
    }

    private int findMidNode(int a, int b) {
        int ra = a / 3, ca = a % 3;
        int rb = b / 3, cb = b % 3;
        if (((ra + rb) % 2 == 0) && ((ca + cb) % 2 == 0)) {
            int rm = (ra + rb) / 2;
            int cm = (ca + cb) / 2;
            int mid = rm * 3 + cm;
            if (mid != a && mid != b) return mid;
        }
        return -1;
    }
}
