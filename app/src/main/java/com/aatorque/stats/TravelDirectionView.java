package com.aatorque.stats;

import android.content.Context;
import android.util.AttributeSet;
import androidx.appcompat.widget.AppCompatTextView;

/** Display only: the shared GPS controller owns all receiver callbacks. */
public class TravelDirectionView extends AppCompatTextView {
    private final Runnable refresh = () -> setText(SharedRoadGps.INSTANCE.headerText());
    public TravelDirectionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setText(" • -- • --′");
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        SpeedLimitController.viewAttached();
        SharedRoadGps.INSTANCE.viewAttached(getContext());
        SharedRoadGps.INSTANCE.addObserver(refresh);
    }
    @Override protected void onDetachedFromWindow() {
        SharedRoadGps.INSTANCE.removeObserver(refresh);
        SpeedLimitController.viewDetached();
        SharedRoadGps.INSTANCE.viewDetached();
        super.onDetachedFromWindow();
    }
}
