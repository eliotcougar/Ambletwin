package io.github.eliotcougar.ambletwin;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.SectionIndexer;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class LocationLibraryActivity extends CollectionScreenActivity {
    static final String USE_LOCATION = "use-location";
    static final String MOVE_LOCATION = "move-location";
    static final String NEW_POINT = "new-point";
    static final String NEW_RADIUS = "new-radius";
    static final String EDIT_ROUTE = "edit-route";
    static final String SAVE_ROUTE = "save-route";
    static final String ENTRY_ID = "entry-id";
    static final String LIBRARY_STATE = "library-state";

    private enum Filter {
        ALL(R.string.library_all_types), POINT(R.string.library_points),
        RADIUS(R.string.library_radii), ROUTE(R.string.library_routes), GROUP(R.string.library_groups);

        private final int label;

        Filter(int label) { this.label = label; }

        boolean matches(LocationLibrary.Entry entry) {
            MockTarget target = entry.target();
            return switch (this) {
                case ALL -> true;
                case POINT -> target != null && target.route() == null && !target.isRadius();
                case RADIUS -> target != null && target.isRadius();
                case ROUTE -> target != null && target.route() != null;
                case GROUP -> entry.group() != null;
            };
        }
    }

    private Filter filter = Filter.ALL;
    private List<LocationLibrary.Entry> locations;
    private final Map<String, LocationLibrary.Entry> byId = new HashMap<>();
    private String selectedId;
    private EditText search;
    private Button filterButton;
    private Button add;
    private ListView list;
    private TextView empty;
    private LocationAdapter adapter;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Bundle state = saved == null ? getIntent().getBundleExtra(LIBRARY_STATE) : saved;
        if (state != null) {
            filter = Filter.valueOf(state.getString("filter", Filter.ALL.name()));
        }
        LinearLayout root = column();
        root.setFocusableInTouchMode(true);
        root.setBackgroundColor(SURFACE);
        buildHeader(root, state == null ? "" : state.getString("search", ""));
        buildList(root);
        configureInsets(root);
        setContentView(root);
        root.requestFocus();
        reload(state);
    }

    private void buildHeader(LinearLayout root, String query) {
        LinearLayout header = column();
        header.setPadding(dp(16), dp(6), dp(16), dp(12));
        root.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        add = action(R.id.library_add, GREEN, 0xFFFFFFFF);
        add.setOnClickListener(this::showAdd);
        header.addView(titleBar(R.string.location_library, R.string.schedule_back_to_map, add),
                new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout controls = new LinearLayout(this);
        boolean wide = wideLayout();
        controls.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams controlParams = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        controlParams.topMargin = dp(12);
        header.addView(controls, controlParams);

        search = new EditText(this);
        search.setId(R.id.library_search);
        search.setSingleLine(true);
        search.setTextSize(16);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setHint(R.string.library_search);
        search.setPadding(dp(14), dp(4), dp(14), dp(4));
        search.setMinHeight(dp(48));
        search.setBackground(surface(SOFT, 16, 0));
        search.setSaveEnabled(false);
        search.setText(query);
        controls.addView(search, new LinearLayout.LayoutParams(wide ? 0 : MATCH_PARENT, WRAP_CONTENT, wide ? 1 : 0));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { render(null); }
            @Override public void afterTextChanged(Editable s) {}
        });

        filterButton = action(R.id.library_type_filter, SOFT, GREEN);
        filterButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        filterButton.setOnClickListener(view -> chooseFilter());
        LinearLayout.LayoutParams filterParams = new LinearLayout.LayoutParams(wide ? WRAP_CONTENT : MATCH_PARENT, WRAP_CONTENT);
        if (wide) {
            filterParams.setMarginStart(dp(10));
        } else {
            filterParams.topMargin = dp(8);
        }
        controls.addView(filterButton, filterParams);

        View divider = new View(this);
        divider.setBackgroundColor(OUTLINE);
        root.addView(divider, new LinearLayout.LayoutParams(MATCH_PARENT, dp(1)));
    }

    private void buildList(LinearLayout root) {
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        list = new ListView(this);
        list.setId(R.id.library_locations_list);
        list.setSaveEnabled(false);
        list.setDivider(new ColorDrawable(OUTLINE));
        list.setDividerHeight(dp(1));
        list.setFastScrollEnabled(true);
        adapter = new LocationAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) ->
                openMap(USE_LOCATION, adapter.getItem(position).id()));
        content.addView(list, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        empty = label(16, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(12), dp(24), dp(12));
        content.addView(empty, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        list.setEmptyView(empty);
    }

    private void reload(Bundle position) {
        selectedId = LocationLibrary.selectedId(this);
        locations = LocationLibrary.entries(this);
        byId.clear();
        for (LocationLibrary.Entry entry : locations) {
            byId.put(entry.id(), entry);
        }
        Collator alphabet = Collator.getInstance(locale());
        locations.sort((left, right) -> alphabet.compare(left.name(), right.name()));
        add.setText(R.string.library_add);
        render(position);
    }

    private void render(Bundle position) {
        filterButton.setText(getString(R.string.schedule_show_days, getString(filter.label)));
        String query = search.getText().toString().trim().toLowerCase(locale());
        List<LocationLibrary.Entry> filtered = new ArrayList<>();
        for (LocationLibrary.Entry entry : locations) {
            if (filter.matches(entry) && entry.name().toLowerCase(locale()).contains(query)) {
                filtered.add(entry);
            }
        }
        empty.setText(locations.isEmpty() ? R.string.library_empty : R.string.library_no_matches);
        adapter.replace(filtered);
        if (position == null || filtered.isEmpty()) {
            list.setSelectionFromTop(0, 0);
            return;
        }
        int index = Math.min(filtered.size() - 1, position.getInt("index"));
        String anchor = position.getString("anchor");
        for (int i = 0; i < filtered.size(); i++) {
            if (filtered.get(i).id().equals(anchor)) {
                index = i;
                break;
            }
        }
        list.setSelectionFromTop(index, position.getInt("offset"));
    }

    private void chooseFilter() {
        hideKeyboard();
        Filter[] types = Filter.values();
        String[] labels = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            labels[i] = getString(types[i].label);
        }
        new AlertDialog.Builder(this).setTitle(R.string.library_filter_types)
                .setSingleChoiceItems(labels, filter.ordinal(), (picker, index) -> {
                    picker.dismiss();
                    if (filter != types[index]) {
                        filter = types[index];
                        render(null);
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private boolean scheduleArmed() {
        return ScheduleStore.enabled(this) && MockLocationService.state != MockLocationService.State.OFF;
    }

    private boolean canSavePin() {
        return selectedId == null && !scheduleArmed() && MockTarget.load(this) != null;
    }

    private void showAdd(View anchor) {
        hideKeyboard();
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, R.string.location_new_point, 0, R.string.location_new_point);
        menu.getMenu().add(0, R.string.location_new_radius, 1, R.string.location_new_radius);
        menu.getMenu().add(0, R.string.route_new, 2, R.string.route_new);
        menu.getMenu().add(0, R.string.group_new, 3, R.string.group_new);
        if (canSavePin()) {
            menu.getMenu().add(0, R.string.save_current_pin, 4, R.string.save_current_pin);
        }
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.string.save_current_pin) {
                MockTarget pin = MockTarget.load(this);
                if (pin != null && canSavePin()) {
                    if (pin.route() != null) {
                        openMap(SAVE_ROUTE, null);
                    } else {
                        editDetails(null, pin);
                    }
                }
            } else if (item.getItemId() == R.string.group_new) {
                GroupDialogs.edit(this, locations, null, () -> applyChanges(false));
            } else if (item.getItemId() == R.string.location_new_point) {
                openMap(NEW_POINT, null);
            } else if (item.getItemId() == R.string.location_new_radius) {
                openMap(NEW_RADIUS, null);
            } else {
                openMap(EDIT_ROUTE, null);
            }
            return true;
        });
        menu.show();
    }

    private void edit(View anchor, LocationLibrary.Entry entry) {
        hideKeyboard();
        if (entry.group() != null) {
            GroupDialogs.edit(this, locations, entry, () -> applyChanges(false));
            return;
        }
        if (entry.target().route() != null) {
            openMap(EDIT_ROUTE, entry.id());
            return;
        }
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, R.string.library_edit_details, 0, R.string.library_edit_details);
        menu.getMenu().add(0, R.string.library_move_on_map, 1, R.string.library_move_on_map);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.string.library_move_on_map) {
                openMap(MOVE_LOCATION, entry.id());
            } else {
                editDetails(entry.id(), entry.target());
            }
            return true;
        });
        menu.show();
    }

    private void editDetails(String id, MockTarget target) {
        LocationDialogs.edit(this, target, id, updated -> {
            boolean selected = id == null || id.equals(LocationLibrary.selectedId(this));
            LocationLibrary.save(this, id, updated, selected);
            applyChanges(selected && !updated.sameArea(target));
        }, () -> applyChanges(false));
    }

    private void applyChanges(boolean changedSelection) {
        FlexibleRoads.prepare(this, false);
        if (MockLocationService.isRunning() && (changedSelection || ScheduleStore.enabled(this))) {
            MockLocationService.apply(this);
        }
        reload(viewState());
    }

    private void openMap(String action, String id) {
        hideKeyboard();
        setResult(RESULT_OK, new Intent(action).putExtra(ENTRY_ID, id).putExtra(LIBRARY_STATE, viewState()));
        finish();
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private Bundle viewState() {
        Bundle out = new Bundle();
        out.putString("filter", filter.name());
        out.putString("search", search.getText().toString());
        int first = list.getFirstVisiblePosition();
        if (list.getChildCount() != 0 && first < adapter.getCount()) {
            out.putString("anchor", adapter.getItem(first).id());
            out.putInt("index", first);
            out.putInt("offset", list.getChildAt(0).getTop());
        }
        return out;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putAll(viewState());
    }

    private Locale locale() {
        return getResources().getConfiguration().getLocales().get(0);
    }

    private final class LocationAdapter extends BaseAdapter implements SectionIndexer {
        private List<LocationLibrary.Entry> items = Collections.emptyList();
        private final List<Integer> starts = new ArrayList<>();
        private String[] sections = new String[0];

        void replace(List<LocationLibrary.Entry> updated) {
            items = updated;
            starts.clear();
            List<String> letters = new ArrayList<>();
            String previous = null;
            for (int i = 0; i < items.size(); i++) {
                String name = items.get(i).name().trim();
                String letter = name.isEmpty() ? "#" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(locale());
                if (!letter.equals(previous)) {
                    starts.add(i);
                    letters.add(letter);
                    previous = letter;
                }
            }
            sections = letters.toArray(new String[0]);
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public LocationLibrary.Entry getItem(int index) { return items.get(index); }
        @Override public long getItemId(int index) { return index; }
        @Override public String[] getSections() { return sections; }

        @Override public int getPositionForSection(int index) {
            return starts.isEmpty() ? 0 : starts.get(Math.min(Math.max(0, index), starts.size() - 1));
        }

        @Override public int getSectionForPosition(int index) {
            int section = starts.size() - 1;
            while (section > 0 && starts.get(section) > index) {
                section--;
            }
            return Math.max(0, section);
        }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            LocationRow row = recycled instanceof LocationRow existing ? existing : new LocationRow();
            row.bind(getItem(position));
            return row;
        }
    }

    private final class LocationRow extends LinearLayout {
        private final TextView name = label(16, INK, true);
        private final TextView details = label(13, MUTED, false);
        private final Button edit = action(View.NO_ID, SOFT, GREEN);
        private LocationLibrary.Entry entry;

        LocationRow() {
            super(LocationLibraryActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(72));
            setPaddingRelative(dp(18), dp(9), dp(24), dp(9));
            LinearLayout words = column();
            words.addView(name);
            details.setPadding(0, dp(4), 0, 0);
            words.addView(details);
            addView(words, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            edit.setFocusable(false);
            edit.setText(R.string.edit_location_short);
            edit.setOnClickListener(view -> edit(view, entry));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            params.setMarginStart(dp(10));
            addView(edit, params);
        }

        void bind(LocationLibrary.Entry location) {
            entry = location;
            MockTarget target = location.target();
            String title = target == null ? location.name() : target.center().title(LocationLibraryActivity.this);
            name.setText(title);
            int count = target == null ? location.members(byId).size() : 0;
            String description = target == null ? getResources().getQuantityString(R.plurals.group_members, count, count)
                    : target.route() != null ? LocationDialogs.routeDescription(LocationLibraryActivity.this, target.route())
                    : getString(R.string.library_entry_details, target.isRadius()
                    ? LocationDialogs.radiusDescription(LocationLibraryActivity.this, target.radiusMeters())
                    : getString(R.string.location_point), target.center().coordinates());
            if (location.id().equals(selectedId)) {
                description = getString(R.string.library_entry_selected, description);
            }
            details.setText(description);
            edit.setContentDescription(getString(R.string.edit_named_location, title));
        }
    }
}
