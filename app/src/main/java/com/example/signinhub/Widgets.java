package io.github.sol01st.dailycheckin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.List;

/**
 * 自绘小控件：进度环 + 近 7 日柱图。
 *
 * 用来替代「一行行数字」，让首页一屏看完。
 */
public final class Widgets {

    /** 环形进度：底环 + 进度弧，中间文字由外层 TextView 叠放。 */
    public static class Ring extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int trackColor = 0xFFDDDDDD;
        private int progressColor = 0xFF146B55;
        private float stroke = 6f;
        private float progress = 0f;

        public Ring(Context c) {
            super(c);
            stroke = c.getResources().getDisplayMetrics().density * 6f;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStyle(Paint.Style.STROKE);
        }

        public void setColors(int track, int progressColor) {
            this.trackColor = track;
            this.progressColor = progressColor;
            invalidate();
        }

        public void setStrokeDp(float dp) {
            stroke = getResources().getDisplayMetrics().density * dp;
            invalidate();
        }

        /** 0..1 */
        public void setProgress(float p) {
            progress = Math.max(0f, Math.min(1f, p));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float half = stroke / 2f;
            rect.set(half, half, getWidth() - half, getHeight() - half);
            paint.setStrokeWidth(stroke);
            paint.setColor(trackColor);
            canvas.drawArc(rect, 0, 360, false, paint);
            if (progress > 0f) {
                paint.setColor(progressColor);
                canvas.drawArc(rect, -90, 360 * progress, false, paint);
            }
        }
    }

    /** 近 7 日柱图：最后一根（今天）用强调色，其余用淡色；空数据画一条基线。 */
    public static class Bars extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private List<Double> values;
        private int barColor = 0xFFBFD8CE;
        private int todayColor = 0xFF146B55;
        private int baseColor = 0xFFE5E9E7;

        public Bars(Context c) {
            super(c);
            basePaint.setStyle(Paint.Style.STROKE);
            basePaint.setStrokeWidth(c.getResources().getDisplayMetrics().density);
        }

        public void setData(List<Double> v, int barColor, int todayColor, int baseColor) {
            this.values = v;
            this.barColor = barColor;
            this.todayColor = todayColor;
            this.baseColor = baseColor;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            float baseY = h - d;
            basePaint.setColor(baseColor);
            canvas.drawLine(0, baseY, w, baseY, basePaint);
            if (values == null || values.isEmpty()) return;

            int n = values.size();
            double max = 0;
            for (Double v : values) if (v != null && v > max) max = v;

            float slot = (float) w / n;
            float barW = Math.min(slot * 0.5f, 16 * d);
            float radius = Math.min(barW / 2f, 3 * d);
            for (int i = 0; i < n; i++) {
                double v = values.get(i) == null ? 0 : values.get(i);
                float frac = max <= 0 ? 0f : (float) (v / max);
                if (v > 0 && frac < 0.08f) frac = 0.08f;   // 有收益但很小也要看得见
                float bh = frac * (h - 6 * d);
                if (bh <= 0) continue;
                float left = i * slot + (slot - barW) / 2f;
                float top = baseY - bh;
                paint.setColor(i == n - 1 ? todayColor : barColor);
                canvas.drawRoundRect(left, top, left + barW, baseY, radius, radius, paint);
            }
        }
    }
}