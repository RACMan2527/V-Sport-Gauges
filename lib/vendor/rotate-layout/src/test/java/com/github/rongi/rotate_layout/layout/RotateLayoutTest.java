package com.github.rongi.rotate_layout.layout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RotateLayoutTest {
    private RotateLayout create(int angle) {
        RotateLayout layout = new RotateLayout(RuntimeEnvironment.getApplication());
        layout.setAngle(angle);
        return layout;
    }
    private void measureAndLayout(RotateLayout layout) {
        int spec = View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST);
        layout.measure(spec, spec);
        layout.layout(0, 0, layout.getMeasuredWidth(), layout.getMeasuredHeight());
    }
    @Test public void zeroAngleMaintainsLandscapeViewport() {
        RotateLayout layout = create(0);
        View child = new View(layout.getContext());
        layout.addView(child, new ViewGroup.LayoutParams(1280, 555));
        measureAndLayout(layout);
        assertSame(child, layout.getView());
        assertEquals(1280, layout.getMeasuredWidth());
        assertEquals(555, layout.getMeasuredHeight());
    }
    @Test public void rightAngleSwapsLandscapeViewport() {
        RotateLayout layout = create(90);
        layout.addView(new View(layout.getContext()), new ViewGroup.LayoutParams(1280, 555));
        measureAndLayout(layout);
        assertEquals(555, layout.getMeasuredWidth());
        assertEquals(1280, layout.getMeasuredHeight());
        assertEquals(90, layout.getAngle());
    }
    @Test public void changedAngleRecomputesViewport() {
        RotateLayout layout = create(90);
        layout.addView(new View(layout.getContext()), new ViewGroup.LayoutParams(1280, 555));
        measureAndLayout(layout);
        layout.setAngle(180);
        measureAndLayout(layout);
        assertEquals(1280, layout.getMeasuredWidth());
        assertEquals(555, layout.getMeasuredHeight());
    }
    @Test public void rotatedTouchReachesChildAndRestoresInputCoordinates() {
        RotateLayout layout = create(90);
        final float[] received = {Float.NaN, Float.NaN};
        View child = new View(layout.getContext()) {
            @Override public boolean onTouchEvent(MotionEvent event) {
                received[0] = event.getX();
                received[1] = event.getY();
                return true;
            }
        };
        layout.addView(child, new ViewGroup.LayoutParams(1280, 555));
        measureAndLayout(layout);
        MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 277.5f, 640f, 0);
        try {
            assertTrue(layout.dispatchTouchEvent(event));
            assertEquals(640f, received[0], 1f);
            assertEquals(277.5f, received[1], 1f);
            assertEquals(277.5f, event.getX(), 0.01f);
            assertEquals(640f, event.getY(), 0.01f);
        } finally {
            event.recycle();
        }
    }
}
