package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

final class LocationPicker {
    private record Item(LocationLibrary.Entry entry, String label, String search) {
        @Override public String toString() { return label; }
    }

    private LocationPicker() {}

    static void choose(Activity activity, List<LocationLibrary.Entry> locations, int title,
                       Consumer<LocationLibrary.Entry> chosen) {
        if (locations.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle(title).setMessage(R.string.dependent_no_match)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        LinearLayout fields = ScheduleDialogs.panel(activity);
        fields.setFocusableInTouchMode(true);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title).setView(fields)
                .setNegativeButton(android.R.string.cancel, null).create();
        attach(activity, fields, locations, null, entry -> {
            dialog.dismiss();
            chosen.accept(entry);
        });
        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        fields.requestFocus();
    }

    static void attach(Activity activity, LinearLayout panel, List<LocationLibrary.Entry> locations,
                       Set<String> selected, Consumer<LocationLibrary.Entry> choose) {
        Locale locale = activity.getResources().getConfiguration().getLocales().get(0);
        var byId = new HashMap<String, LocationLibrary.Entry>();
        for (var entry : locations) byId.put(entry.id(), entry);
        List<Item> all = new ArrayList<>();
        for (var entry : locations) {
            MockTarget target = entry.target();
            String details;
            if (entry.group() != null) {
                int count = entry.members(byId).size();
                details = activity.getResources().getQuantityString(R.plurals.group_members, count, count);
            } else if (target.isRadius()) {
                details = LocationDialogs.radiusDescription(activity, target.radiusMeters());
            } else {
                details = activity.getString(R.string.library_entry_details,
                        activity.getString(target.route() == null ? R.string.location_point : R.string.library_routes),
                        target.center().coordinates());
            }
            String label = activity.getString(R.string.library_entry_details, entry.name(), details);
            all.add(new Item(entry, label, label.toLowerCase(locale)));
        }
        Collator collator = Collator.getInstance(locale);
        all.sort((one, two) -> collator.compare(one.entry().name(), two.entry().name()));
        EditText search = new EditText(activity);
        search.setId(R.id.location_picker_search);
        search.setHint(R.string.flex_filter_locations);
        search.setSingleLine(true);
        panel.addView(search, new LinearLayout.LayoutParams(-1, -2));
        ListView list = new ListView(activity);
        int layout = selected == null ? android.R.layout.simple_list_item_1 : android.R.layout.simple_list_item_multiple_choice;
        List<Item> visible = new ArrayList<>();
        ArrayAdapter<Item> adapter = new ArrayAdapter<>(activity, layout, visible);
        if (selected != null) {
            list.setId(R.id.group_member_list);
            list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        }
        list.setAdapter(adapter);
        list.setFastScrollEnabled(true);
        var metrics = activity.getResources().getDisplayMetrics();
        int height = Math.min(Math.round(300 * metrics.density), metrics.heightPixels / 3);
        panel.addView(list, new LinearLayout.LayoutParams(-1, height));
        TextView empty = ScheduleDialogs.addText(panel, activity.getString(R.string.library_no_matches), 14);
        list.setEmptyView(empty);
        list.setOnItemClickListener((parent, view, position, rowId) -> {
            var entry = visible.get(position).entry();
            if (selected == null) {
                choose.accept(entry);
            } else if (list.isItemChecked(position)) {
                selected.add(entry.id());
            } else {
                selected.remove(entry.id());
            }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                String query = text.toString().trim().toLowerCase(locale);
                visible.clear();
                list.clearChoices();
                for (Item item : all) {
                    if (item.search().contains(query)) visible.add(item);
                }
                adapter.notifyDataSetChanged();
                if (selected != null) {
                    for (int i = 0; i < visible.size(); i++) {
                        if (selected.contains(visible.get(i).entry().id())) list.setItemChecked(i, true);
                    }
                }
                list.setSelection(0);
            }
        });
        search.setText("");
    }
}
