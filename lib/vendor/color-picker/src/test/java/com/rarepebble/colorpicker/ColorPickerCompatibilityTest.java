package com.rarepebble.colorpicker;

import android.content.Context;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceScreen;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31, qualifiers = "port")
public class ColorPickerCompatibilityTest {
    private Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
                androidx.appcompat.R.style.Theme_AppCompat);
    }
    @Test public void portraitColorAndHexRoundTrip() {
        ColorPickerView picker = new ColorPickerView(context());
        assertEquals(LinearLayout.VERTICAL, ((LinearLayout) picker.getChildAt(0)).getOrientation());
        picker.setColor(0x80ff0000);
        assertEquals(0x80ff0000, picker.getColor());
        EditText hex = picker.findViewById(R.id.hexEdit);
        assertEquals("80ff0000", hex.getText().toString());
        hex.setText("4000ff00");
        assertEquals(0x4000ff00, picker.getColor());
    }
    @Test public void vSportHiddenHexPreservesAlpha() {
        ColorPickerView picker = new ColorPickerView(context());
        picker.showHex(false);
        picker.setColor(0x600000ff);
        assertEquals(View.GONE, picker.findViewById(R.id.hexEdit).getVisibility());
        assertEquals(View.VISIBLE, picker.findViewById(R.id.alphaView).getVisibility());
        assertEquals(0x600000ff, picker.getColor());
        picker.setCurrentColor(32, 120f, 1f, 1f);
        assertEquals(0x2000ff00, picker.getColor());
    }
    @Test @Config(qualifiers = "land") public void landscapeInflatesAndKeepsCurrentColor() {
        ColorPickerView picker = new ColorPickerView(context());
        assertEquals(LinearLayout.HORIZONTAL, ((LinearLayout) picker.getChildAt(0)).getOrientation());
        picker.setColor(Color.RED);
        picker.setOriginalColor(Color.BLUE);
        assertEquals(Color.RED, picker.getColor());
        picker.setCurrentColor(Color.GREEN);
        assertEquals(Color.GREEN, picker.getColor());
    }
    @Test public void libraryPreferencePersistsAndRestoresArgb() {
        Context ctx = context();
        PreferenceManager manager = new PreferenceManager(ctx);
        PreferenceScreen screen = manager.createPreferenceScreen(ctx);
        ColorPreference first = new ColorPreference(ctx);
        first.setKey("vendor-color-regression");
        screen.addPreference(first);
        first.setColor(0x4400ff00);
        ColorPreference second = new ColorPreference(ctx);
        second.setKey("vendor-color-regression");
        PreferenceScreen other = manager.createPreferenceScreen(ctx);
        other.addPreference(second);
        assertEquals(Integer.valueOf(0x4400ff00), second.getColor());
        second.setColor(null);
    }
}
