package com.example.paint_server;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// 畫布：自己做的一個 View，負責「把所有筆跡畫出來」和「接收手指滑動」
public class PaintView extends View {

    // 手指畫完一筆、或用橡皮擦點一下時，要通知誰（由 Activity 來接）
    public interface Listener {
        void onStrokeFinished(List<float[]> points);
        void onEraseAt(float x, float y);
    }

    private final List<Stroke> strokes = new CopyOnWriteArrayList<>();   // 畫布上所有的筆
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);        // 畫筆的樣式
    private List<float[]> current = null;   // 手指正在畫、還沒放開的那一筆
    private int myColor = Color.BLACK;
    private boolean touchEnabled = false;   // Server 只看不畫，所以預設不能畫
    private boolean eraserMode = false;
    private Listener listener;

    public PaintView(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setStyle(Paint.Style.STROKE);      // 只畫線，不填滿
        paint.setStrokeWidth(10f);               // 線的粗細
        paint.setStrokeCap(Paint.Cap.ROUND);     // 線頭圓圓的
        paint.setStrokeJoin(Paint.Join.ROUND);   // 轉角圓圓的
    }

    public void setListener(Listener listener) { this.listener = listener; }
    public void setTouchEnabled(boolean enabled) { this.touchEnabled = enabled; }
    public void setEraserMode(boolean eraser) { this.eraserMode = eraser; }
    public void setMyColor(int color) { this.myColor = color; }
    public List<Stroke> getStrokes() { return strokes; }

    // ===== 改變畫布內容（任何執行緒都可以呼叫） =====

    public void addStroke(Stroke s) {
        for (Stroke old : strokes) {
            if (old.id.equals(s.id)) return;   // 同一筆已經有了就不要重複加
        }
        strokes.add(s);
        postInvalidate();   // postInvalidate：請畫面「找時間重畫一次」，在背景執行緒也能用
    }

    public void removeStroke(String id) {
        // 注意：不用 removeIf，舊版 Android（API 25）的 CopyOnWriteArrayList 用 removeIf 會閃退
        for (Stroke s : strokes) {
            if (s.id.equals(id)) strokes.remove(s);
        }
        postInvalidate();
    }

    public void removeStrokesOf(String owner) {
        for (Stroke s : strokes) {
            if (s.owner.equals(owner)) strokes.remove(s);
        }
        postInvalidate();
    }

    public void clearAll() {
        strokes.clear();
        postInvalidate();
    }

    // 找某人「最後畫的那一筆」（撤銷用）
    public Stroke findLastStrokeOf(String owner) {
        List<Stroke> snapshot = new ArrayList<>(strokes);
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            if (snapshot.get(i).owner.equals(owner)) return snapshot.get(i);
        }
        return null;
    }

    // 找手指點的位置附近、屬於 owner 的那一筆（橡皮擦用）
    public Stroke findStrokeNear(float x, float y, String owner) {
        float w = getWidth();
        float h = getHeight();
        float limit = 40f;   // 手指附近 40 像素內都算點到
        List<Stroke> snapshot = new ArrayList<>(strokes);
        for (int i = snapshot.size() - 1; i >= 0; i--) {   // 從最上面（最新）的開始找
            Stroke s = snapshot.get(i);
            if (!s.owner.equals(owner)) continue;          // 只能擦自己的
            for (float[] p : s.points) {
                float dx = (p[0] - x) * w;
                float dy = (p[1] - y) * h;
                if (dx * dx + dy * dy < limit * limit) return s;
            }
        }
        return null;
    }

    // ===== 畫出來 =====

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(Color.WHITE);   // 先塗白底
        for (Stroke s : strokes) {
            drawLine(canvas, s.points, s.color);
        }
        if (current != null) {
            drawLine(canvas, current, myColor);   // 正在畫的那一筆也要看得到
        }
    }

    // 把很多個點連成一條線畫出來；點是 0~1 的比例，所以要乘上畫布的寬高變回像素
    private void drawLine(Canvas canvas, List<float[]> points, int color) {
        if (points.isEmpty()) return;
        float w = getWidth();
        float h = getHeight();
        paint.setColor(color);
        Path path = new Path();
        float[] first = points.get(0);
        path.moveTo(first[0] * w, first[1] * h);
        if (points.size() == 1) {
            path.lineTo(first[0] * w + 0.1f, first[1] * h);   // 只點一下，也畫出一個小點
        }
        for (int i = 1; i < points.size(); i++) {
            float[] p = points.get(i);
            path.lineTo(p[0] * w, p[1] * h);
        }
        canvas.drawPath(path, paint);
    }

    // ===== 手指 =====

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!touchEnabled || listener == null) return false;

        // 像素 → 0~1 的比例
        float x = clamp(event.getX() / getWidth());
        float y = clamp(event.getY() / getHeight());

        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:      // 手指按下
                if (eraserMode) {
                    listener.onEraseAt(x, y);
                    return true;
                }
                current = new ArrayList<>();
                current.add(new float[]{x, y});
                break;
            case MotionEvent.ACTION_MOVE:      // 手指滑動
                if (current != null) current.add(new float[]{x, y});
                break;
            case MotionEvent.ACTION_UP:        // 手指放開：這一筆畫完了
                if (current != null) {
                    current.add(new float[]{x, y});
                    listener.onStrokeFinished(current);
                    current = null;
                }
                break;
        }
        invalidate();   // 重畫（在主執行緒用 invalidate 就好）
        return true;
    }

    private float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));   // 手指滑出畫布外時，限制在 0~1 之間
    }
}
