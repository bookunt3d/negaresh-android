package app.negaresh;

import android.content.Context;
import android.graphics.*;
import android.view.View;

final class Symbol extends View {
    enum Shape { HOME, FOLDER, MIC, DICTATION_MIC, SETTINGS, WAVE, BACK, LIVE_WAVE, STOP, DOCUMENT, VIDEO, MORE }
    private final Shape shape;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int color;

    Symbol(Context context, Shape shape, int color) {
        super(context);
        this.shape = shape;
        this.color = color;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.65f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        if (shape == Shape.LIVE_WAVE) {
            float step = Math.max(5f, getWidth() / 42f);
            float middle = getHeight() / 2f;
            paint.setStrokeWidth(step * .42f);
            for (int i = 0; i < 42; i++) {
                double phase = i * .37;
                float extent = (float) ((.12 + Math.abs(Math.sin(phase)) * .70)
                        * Math.sin((i + 2) * Math.PI / 45.0) * middle);
                float x = (i + .5f) * step;
                canvas.drawLine(x, middle - extent, x, middle + extent, paint);
            }
            return;
        }
        float scale = Math.min(getWidth(), getHeight()) * .76f / 24f;
        canvas.save();
        canvas.translate((getWidth() - 24 * scale) / 2f, (getHeight() - 24 * scale) / 2f);
        canvas.scale(scale, scale);
        switch (shape) {
            case STOP:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(6,6,18,18,2,2,paint);
                break;
            case VIDEO:
                canvas.drawRoundRect(2.5f, 4, 21.5f, 20, 2.5f, 2.5f, paint);
                canvas.drawLine(6, 12, 10, 12, paint);
                canvas.drawLine(13, 12, 18, 12, paint);
                canvas.drawLine(6, 16, 18, 16, paint);
                break;
            case DOCUMENT:
                path(canvas, new float[]{6,3,14,3,19,8,19,21,6,21,6,3}, true);
                path(canvas, new float[]{14,3,14,8,19,8}, false);
                canvas.drawLine(9, 13, 16, 13, paint);
                canvas.drawLine(9, 17, 16, 17, paint);
                break;
            case MORE:
                paint.setStyle(Paint.Style.FILL);
                for (int y = 6; y <= 18; y += 6) canvas.drawCircle(12,y,1.5f,paint);
                break;
            case HOME:
                path(canvas, new float[]{3,10,12,3,21,10,20,10,20,20,14,20,14,15,10,15,10,20,4,20,4,10}, true);
                break;
            case FOLDER:
                path(canvas, new float[]{3,19,3,6,10,6,12,9,21,9,21,19}, true);
                break;
            case DICTATION_MIC:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(8, 1.5f, 16, 14.5f, 4, 4, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.9f);
                canvas.drawArc(4.5f, 4, 19.5f, 18.5f, 0, 180, false, paint);
                canvas.drawLine(12, 18.5f, 12, 22, paint);
                canvas.drawLine(8.5f, 22, 15.5f, 22, paint);
                break;
            case MIC:
                canvas.drawRoundRect(9,3,15,15,3,3,paint);
                canvas.drawArc(6,7,18,18,0,180,false,paint);
                canvas.drawLine(12,18,12,21,paint);
                break;
            case SETTINGS:
                for (int i = 0; i < 3; i++) {
                    int y = 6 + i * 6, x = i == 1 ? 15 : 8;
                    canvas.drawLine(3, y, x - 2, y, paint);
                    canvas.drawLine(x + 2, y, 21, y, paint);
                    canvas.drawCircle(x, y, 2, paint);
                }
                break;
            case BACK:
                path(canvas, new float[]{9,5,16,12,9,19}, false);
                break;
            case WAVE:
                for (int i = 0; i < 5; i++) {
                    int half = new int[]{2,4,7,4,2}[i];
                    canvas.drawLine(4+i*4,12-half,4+i*4,12+half,paint);
                }
                break;
            default:
                break;
        }
        canvas.restore();
    }

    private void path(Canvas canvas,float[] coordinates,boolean close) {
        Path line = new Path();
        line.moveTo(coordinates[0],coordinates[1]);
        for(int i=2;i<coordinates.length;i+=2)line.lineTo(coordinates[i],coordinates[i+1]);
        if(close)line.close();
        canvas.drawPath(line,paint);
    }
}
