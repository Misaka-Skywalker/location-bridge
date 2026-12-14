package org.locationbridge.source;

import android.content.Context;
import android.content.res.Configuration;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.LinearLayout;

import java.util.function.Consumer;

/** The navigation and numeric keys share a bank, independent of the six alphabet rows. */
final class McduKeyboard extends LinearLayout {
    private static final String[][] NAVIGATION = {
            {"RETURN", "STD"},
            {"←", "↑"},
            {"→", "↓"}
    };
    private static final String[][] DESCRIPTIONS = {
            {"返回上次查看的页面", "普通模式"},
            {"上一页", "上一行"},
            {"下一页", "下一行"}
    };
    private static final String[][] NUMBERS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {".", "0", "+/−"}
    };
    private static final String[][] LETTERS = {
            {"A", "B", "C", "D", "E"},
            {"F", "G", "H", "I", "J"},
            {"K", "L", "M", "N", "O"},
            {"P", "Q", "R", "S", "T"},
            {"U", "V", "W", "X", "Y"},
            {"Z", "/", "SP", "Δ", "CLR"}
    };

    McduKeyboard(Context context, Consumer<String> input) {
        super(context);
        setOrientation(HORIZONTAL);
        setBaselineAligned(false);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        Configuration config = getResources().getConfiguration();
        int width = config.orientation == Configuration.ORIENTATION_LANDSCAPE ? 524 : config.screenWidthDp;
        float density = getResources().getDisplayMetrics().density;
        int height = Math.round(Math.max(246, Math.min(312, width * .69f)) * density);

        // Both banks have full-cell touch targets. Only the space between groups is inactive.
        LinearLayout left = bank(context, height, 3, 0);
        LinearLayout right = bank(context, height, 5, Math.round((width < 352 ? 4 : 10) * density));
        for (int row = 0; row < NAVIGATION.length; row++) {
            LinearLayout strip = row(left, 0);
            for (int col = 0; col < NAVIGATION[row].length; col++) {
                String label = NAVIGATION[row][col];
                Button key = McduHardware.key(context, label);
                key.setContentDescription(DashboardText.get(DESCRIPTIONS[row][col]));
                key.setTooltipText(key.getContentDescription());
                key.setMaxLines(1);
                if (row > 0) key.setAutoSizeTextTypeUniformWithConfiguration(12, 21, 1, TypedValue.COMPLEX_UNIT_DIP);
                addKey(strip, key, label, input);
            }
        }
        addCharacters(left, NUMBERS, true, Math.round(4 * density), input);
        addCharacters(right, LETTERS, false, 0, input);
    }

    private LinearLayout bank(Context context, int height, int columns, int gap) {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(VERTICAL);
        LayoutParams params = new LayoutParams(0, height, columns);
        params.leftMargin = gap;
        addView(group, params);
        return group;
    }

    private static LinearLayout row(LinearLayout bank, int gap) {
        LinearLayout strip = new LinearLayout(bank.getContext());
        strip.setBaselineAligned(false);
        LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1);
        params.topMargin = gap;
        bank.addView(strip, params);
        return strip;
    }

    private static void addCharacters(LinearLayout bank, String[][] labels, boolean round, int gap,
                                      Consumer<String> input) {
        for (int i = 0; i < labels.length; i++) {
            LinearLayout strip = row(bank, i == 0 ? gap : 0);
            for (String label : labels[i]) {
                Button key = McduHardware.characterKey(bank.getContext(), label, round);
                if ("CLR".equals(label)) {
                    key.setOnLongClickListener(v -> {
                        input.accept("CLEAR");
                        return true;
                    });
                }
                addKey(strip, key, label, input);
            }
        }
    }

    private static void addKey(LinearLayout strip, Button key, String label, Consumer<String> input) {
        key.setOnClickListener(v -> input.accept(label));
        strip.addView(key, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
    }
}
