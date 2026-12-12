package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class GroupDialogs {
    private GroupDialogs() {}

    static void edit(Activity activity, List<LocationLibrary.Entry> locations, LocationLibrary.Entry existing, Runnable onChange) {
        List<LocationLibrary.Entry> candidates = new ArrayList<>();
        for (LocationLibrary.Entry entry : locations) {
            if (entry.group() == null) {
                candidates.add(entry);
            }
        }
        if (candidates.isEmpty() && existing == null) {
            new AlertDialog.Builder(activity).setMessage(R.string.group_save_members_first)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>(existing == null ? Collections.emptyList() : existing.group().ids());
        float density = activity.getResources().getDisplayMetrics().density;
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int inset = Math.round(20 * density);
        panel.setPadding(inset, 0, inset, 0);
        EditText name = new EditText(activity);
        name.setId(R.id.group_name);
        name.setSingleLine(true);
        name.setHint(R.string.location_name);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        if (existing != null) {
            name.setText(existing.name());
        }
        panel.addView(name, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        TextView help = new TextView(activity);
        help.setText(R.string.group_choose_members);
        panel.addView(help, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        var weights = new java.util.HashMap<String, Integer>();
        if (existing != null) weights.putAll(existing.group().weights());
        int[] avoid = {existing == null ? 0 : existing.group().avoid()};
        var preferences = ScheduleDialogs.button(panel, R.id.group_preferences);
        preferences.setText(R.string.group_preferences);
        preferences.setOnClickListener(view -> {
            var members = new ArrayList<>(candidates);
            members.removeIf(member -> !selected.contains(member.id()));
            if (members.isEmpty()) {
                Toast.makeText(activity, R.string.group_member_required, Toast.LENGTH_SHORT).show();
                return;
            }
            RoutineControls.preferences(activity, members, weights, avoid[0], count -> avoid[0] = count);
        });
        LocationPicker.attach(activity, panel, candidates, selected, null);
        panel.setFocusableInTouchMode(true);
        panel.requestFocus();

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(existing == null ? R.string.group_new : R.string.group_edit)
                .setView(panel).setPositiveButton(R.string.save_location, null)
                .setNegativeButton(android.R.string.cancel, null);
        if (existing != null) {
            builder.setNeutralButton(R.string.delete_location, null);
        }
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String label = name.getText().toString().trim();
            if (label.isEmpty()) {
                name.setError(activity.getString(R.string.location_name_required));
                return;
            }
            List<String> ids = new ArrayList<>(selected);
            ids.removeIf(id -> candidates.stream().noneMatch(candidate -> candidate.id().equals(id)));
            if (ids.isEmpty()) {
                Toast.makeText(activity, R.string.group_member_required, Toast.LENGTH_SHORT).show();
                return;
            }
            LocationLibrary.saveGroup(activity, existing == null ? null : existing.id(), new LocationLibrary.Group(label, ids, weights, avoid[0]));
            dialog.dismiss();
            onChange.run();
        });
        if (existing != null) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view ->
                    LocationRemoval.confirm(activity, existing.id(), () -> {
                        dialog.dismiss();
                        onChange.run();
                    }));
        }
    }
}
