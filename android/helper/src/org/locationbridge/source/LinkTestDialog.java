package org.locationbridge.source;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The confirmation and the target selection belong to the same test request. */
final class LinkTestDialog {
    static AlertDialog show(AlertDialog.Builder builder, List<TargetDirectory.Device> choices,
                            String[] labels, String activeRun, Consumer<List<TargetDirectory.Device>> start) {
        Context context = builder.getContext();
        String lang = Language.code();
        ScrollView scroll = new ScrollView(context);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        int inset = Math.round(20 * context.getResources().getDisplayMetrics().density);
        body.setPadding(inset, 0, inset, inset / 2);
        scroll.addView(body);
        TextView prompt = new TextView(context);
        prompt.setText(LinkTestText.select(lang));
        body.addView(prompt);
        CheckBox[] boxes = new CheckBox[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            TargetDirectory.Device device = choices.get(i);
            CheckBox box = new CheckBox(context);
            box.setText(labels[i]);
            box.setMinHeight(Math.round(48 * context.getResources().getDisplayMetrics().density));
            box.setChecked(choices.size() == 1 || (activeRun != null && TargetPickerPolicy.active(device.state)));
            body.addView(box);
            boxes[i] = box;
        }
        TextView route = new TextView(context);
        route.setText(TargetPickerText.get(lang, TargetPickerText.Key.TEST_DETAILS));
        route.setPadding(0, inset / 2, 0, 0);
        body.addView(route);
        if (activeRun != null) {
            TextView warning = new TextView(context);
            warning.setText(LinkTestText.switchHint(lang));
            warning.setTextColor(McduPanel.AMBER);
            warning.setPadding(0, inset / 2, 0, 0);
            body.addView(warning);
        }
        String confirm = activeRun == null ? TargetPickerText.get(lang, TargetPickerText.Key.TEST_START)
                : LinkTestText.switchButton(lang);
        AlertDialog dialog = builder.setTitle(TargetPickerText.get(lang, TargetPickerText.Key.LINK_TEST))
                .setView(scroll)
                .setNegativeButton(TargetPickerText.get(lang, TargetPickerText.Key.CANCEL), null)
                .setPositiveButton(confirm, (d, which) -> {
                    ArrayList<TargetDirectory.Device> selected = new ArrayList<>();
                    for (int i = 0; i < boxes.length; i++) if (boxes[i].isChecked()) selected.add(choices.get(i));
                    start.accept(selected);
                }).create();
        dialog.setOnShowListener(d -> {
            Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Runnable update = () -> {
                int count = 0;
                boolean allWireless = true;
                for (int i = 0; i < boxes.length; i++) if (boxes[i].isChecked()) {
                    count++;
                    allWireless &= choices.get(i).wifi;
                }
                submit.setEnabled(count > 0 && count <= TermuxCommand.MAX_TARGETS && (count == 1 || allWireless));
                for (int i = 0; i < boxes.length; i++)
                    boxes[i].setEnabled(boxes[i].isChecked() || count == 0
                            || (count < TermuxCommand.MAX_TARGETS && allWireless && choices.get(i).wifi));
            };
            for (CheckBox box : boxes) box.setOnCheckedChangeListener((b, checked) -> update.run());
            update.run();
        });
        dialog.show();
        return dialog;
    }
}
