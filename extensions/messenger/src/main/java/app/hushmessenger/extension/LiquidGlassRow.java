package app.hushmessenger.extension;

import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/**
 * The glass intensity presets under Liquid glass (#liquid_glass). Until one is picked Balanced is checked, matching
 * [LiquidGlass.picked]. A pick saves the moment it's tapped.
 */
final class LiquidGlassRow {
    private final SettingsActivity page;
    private final List<RadioButton> choices = new ArrayList<>();

    LiquidGlassRow(SettingsActivity page) {
        this.page = page;
    }

    void addTo(LinearLayout content) {
        RadioGroup group = new RadioGroup(page);
        group.setTag("liquid_glass_choices");
        group.setOrientation(LinearLayout.VERTICAL);
        for (String style : LiquidGlass.STYLES) {
            RadioButton choice = page.radio(LiquidGlass.STYLE + "_" + style, page.text.get(LiquidGlass.KEY + "_" + style));
            choice.setOnClickListener(clicked -> pick(style));
            group.addView(choice, new RadioGroup.LayoutParams(-1, -2));
            choices.add(choice);
        }
        page.ui.add(content, group, 4);
        page.ui.add(content, page.ui.text(page.text.get("liquid_glass_help"), 13, page.ui.muted, false), 8);
        fill();
    }

    void fill() {
        String checked = LiquidGlass.STYLE + "_" + LiquidGlass.picked();
        for (RadioButton choice : choices) choice.setChecked(choice.getTag().equals(checked));
    }

    private void pick(String style) {
        if (Settings.preferences != null) Settings.preferences.edit().putString(LiquidGlass.STYLE, style).apply();
        fill();
        page.feedback(page.text.get("liquid_glass_picked", page.text.get(LiquidGlass.KEY + "_" + style)), Toast.LENGTH_SHORT);
    }
}
