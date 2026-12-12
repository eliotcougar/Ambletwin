package io.github.eliotcougar.ambletwin;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.Html;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.time.Instant;
import java.util.Formatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class MainActivity extends Activity {
    private static final int NOTIFICATION_PERMISSION_REQUEST = 1;
    private static final int FUSED_LOCATION_PERMISSION_REQUEST = 2;
    private static final int LOCATION_LIBRARY_REQUEST = 3;
    private static final int SCHEDULE_REQUEST = 4;
    private static final int CONFIGURATION_REQUEST = 5;
    private static final String FUSED_LOCATION_PERMISSION_PROMPT = "fused_location_permission_prompt_shown";
    private static final int SURFACE = 0xFFFCFDF9;
    private static final int SEARCH_SURFACE = 0xFFEFF3EB;
    private static final int OUTLINE = 0xFFD8E2D8;
    private static final int INK = 0xFF162D25;
    private static final int MUTED = 0xFF4C6258;
    private static final int GREEN = 0xFF16664E;
    private static final int MINT = 0xFFDDF3E5;
    private static final int RIPPLE = 0x2616664E;

    private final ExecutorService searchWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService clockWorker = Executors.newSingleThreadExecutor();
    private final Runnable serviceObserver = this::renderServiceUpdate;
    private final Runnable routineRoadObserver = () -> {
        if (!FlexibleRoads.preparing()) {
            reloadSchedule();
            renderSelection();
        }
    };
    private final BroadcastReceiver scheduleClock = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            renderNextSchedule();
            if (Intent.ACTION_TIME_TICK.equals(intent.getAction())) weekRoutes.tick();
            else weekRoutes.refresh();
        }
    };
    private Future<?> searchTask;
    private Future<?> clockTask;
    private int searchGeneration;
    private int shownError;
    private boolean renderInProgress;
    private boolean resumed;

    private FrameLayout root;
    private LinearLayout top;
    private LinearLayout header;
    private LinearLayout bottom;
    private LinearLayout locationCard;
    private ScrollView resultsPanel;
    private LinearLayout results;
    private TextView mapRetry;
    private EditText searchBox;
    private ImageButton clear;
    private ImageButton recenter;
    private TextView placeName;
    private TextView selectionDetails;
    private Button saveLocation;
    private LinearLayout clockRow;
    private TextClock localClock;
    private TextView clockStatus;
    private LinearLayout nextSchedule;
    private TextView nextLocation;
    private TextView nextStart;
    private TextView status;
    private Button manualMode;
    private Button scheduleMode;
    private Switch mockSwitch;
    private TextView attribution;
    private RouteEditor routeEditor;
    private PositionEditor positionEditor;
    private OnBackInvokedCallback mapEditorBack;
    private Bundle libraryReturn;
    private MapPicker map;
    private WeekRoutePreview weekRoutes;
    private MockTarget selected;
    private MockTarget mapTarget;
    private Place clockPlace;
    private MockTarget clockMovingTarget;
    private long movingClockUpdatedAt;
    private SchedulePlan displayedSchedule;
    private SchedulePlan.Match displayedMatch;
    private MockLocationService.State displayedState;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        selected = MockTarget.load(this);
        mapTarget = selected;
        configureWindow();
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFFDDEAE8);
        root.setFocusableInTouchMode(true);
        map = new MapPicker(this, state, selected, place -> select(place, false), this::openMarkers, this::mapError);
        root.addView(map, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        buildTop(state);
        buildBottom();
        root.setOnApplyWindowInsetsListener(this::applyInsets);
        setContentView(root);
        root.requestFocus();
        if (state != null) {
            libraryReturn = state.getBundle(LocationLibraryActivity.LIBRARY_STATE);
            LocationLibrary.Entry moving = LocationLibrary.find(this, state.getString("movingId"));
            if (state.getBoolean("creatingPosition")) {
                startMapEditor(this::closePositionEditor, R.string.map_credits);
                positionEditor.restoreCreation(state);
            } else if (moving != null && moving.target() != null && moving.target().route() == null) {
                Place draft = new Place(state.getDouble("movingLatitude"), state.getDouble("movingLongitude"), "");
                openPositionEditor(moving, draft);
            } else if (state.getBoolean("editingRoute")) {
                String id = state.getString("editingRouteId");
                LocationLibrary.Entry existing = LocationLibrary.find(this, id);
                openRouteEditor(id, existing == null ? null : existing.target());
                routeEditor.restoreDraft(state);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void configureWindow() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            // Android 13 needs the decor installed before querying the window controller.
            getWindow().getDecorView();
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(appearance, appearance);
            }
        } else {
            int navigationAppearance = Build.VERSION.SDK_INT >= 27
                    ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0;
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                            | navigationAppearance);
        }
    }

    @SuppressWarnings("deprecation")
    private WindowInsets applyInsets(View view, WindowInsets insets) {
        int left;
        int right;
        int topInset;
        int bottomInset;
        boolean keyboardVisible;
        if (Build.VERSION.SDK_INT >= 30) {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            left = safe.left;
            right = safe.right;
            topInset = safe.top;
            bottomInset = safe.bottom;
            keyboardVisible = insets.isVisible(WindowInsets.Type.ime());
        } else {
            left = insets.getSystemWindowInsetLeft();
            right = insets.getSystemWindowInsetRight();
            topInset = insets.getSystemWindowInsetTop();
            bottomInset = insets.getStableInsetBottom();
            keyboardVisible = insets.getSystemWindowInsetBottom() > bottomInset;
        }
        header.setPadding(left + dp(16), topInset + dp(8), right + dp(16), dp(12));
        FrameLayout.LayoutParams bottomParams = (FrameLayout.LayoutParams) bottom.getLayoutParams();
        bottomParams.leftMargin = left + dp(14);
        bottomParams.rightMargin = right + dp(14);
        bottomParams.bottomMargin = bottomInset + dp(4);
        bottom.setLayoutParams(bottomParams);
        LinearLayout.LayoutParams resultParams = (LinearLayout.LayoutParams) resultsPanel.getLayoutParams();
        resultParams.leftMargin = left + dp(16);
        resultParams.rightMargin = right + dp(16);
        resultsPanel.setLayoutParams(resultParams);
        bottom.setVisibility(keyboardVisible ? View.INVISIBLE : View.VISIBLE);
        return insets;
    }

    private void buildTop(Bundle state) {
        top = column();
        root.addView(top, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP));
        header = column();
        header.setClickable(true);
        header.setBackgroundColor(SURFACE);
        header.setElevation(dp(4));
        top.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout brand = row();
        header.addView(brand, new LinearLayout.LayoutParams(MATCH_PARENT, dp(46)));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_ambletwin);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brand.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView title = text(24, INK, true);
        title.setText(R.string.app_name);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        titleParams.setMarginStart(dp(10));
        brand.addView(title, titleParams);
        ImageButton library = iconButton(LineIcon.Symbol.LIBRARY, R.string.location_library, SEARCH_SURFACE,
                view -> showLibrary());
        LinearLayout.LayoutParams libraryParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        libraryParams.setMarginEnd(dp(8));
        brand.addView(library, libraryParams);
        ImageButton menu = iconButton(LineIcon.Symbol.MENU, R.string.menu, SEARCH_SURFACE,
                this::showMenu);
        brand.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout searchRow = row();
        searchRow.setBackground(shape(SEARCH_SURFACE, 18, OUTLINE));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(MATCH_PARENT, dp(52));
        searchParams.topMargin = dp(9);
        header.addView(searchRow, searchParams);
        ImageButton submit = iconButton(LineIcon.Symbol.SEARCH, R.string.search, 0,
                view -> submitSearch());
        searchRow.addView(submit, new LinearLayout.LayoutParams(dp(48), MATCH_PARENT));
        searchBox = new EditText(this);
        searchBox.setId(R.id.address_search);
        searchBox.setBackground(null);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setTextSize(16);
        searchBox.setTextColor(INK);
        searchBox.setHintTextColor(MUTED);
        searchBox.setHint(R.string.search_hint);
        searchBox.setSingleLine();
        searchBox.setPadding(0, 0, dp(6), 0);
        searchBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        searchBox.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        searchBox.setSaveEnabled(false);
        if (state != null) {
            searchBox.setText(state.getString("query", ""));
        }
        searchBox.setOnEditorActionListener((view, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || (event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submitSearch();
                return true;
            }
            return false;
        });
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        clear = iconButton(LineIcon.Symbol.CLEAR, R.string.clear_search, 0, view -> {
            searchBox.setText("");
            searchBox.requestFocus();
            getSystemService(InputMethodManager.class).showSoftInput(searchBox,
                    InputMethodManager.SHOW_IMPLICIT);
        });
        clear.setVisibility(searchBox.length() == 0 ? View.GONE : View.VISIBLE);
        searchRow.addView(clear, new LinearLayout.LayoutParams(dp(48), MATCH_PARENT));

        resultsPanel = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int remaining = MeasureSpec.getSize(heightMeasureSpec);
                super.onMeasure(widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(Math.min(dp(340), remaining), MeasureSpec.AT_MOST));
            }
        };
        resultsPanel.setBackground(shape(SURFACE, 18, OUTLINE));
        resultsPanel.setElevation(dp(7));
        resultsPanel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        resultsPanel.setVisibility(View.GONE);
        results = column();
        resultsPanel.addView(results);
        LinearLayout.LayoutParams resultsParams = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        resultsParams.setMargins(dp(16), dp(8), dp(16), 0);
        top.addView(resultsPanel, resultsParams);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                clear.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                dismissResults();
            }
            @Override public void afterTextChanged(Editable text) {}
        });

        buildWeekRoutes(state);
        mapRetry = text(13, GREEN, true);
        mapRetry.setText(R.string.map_unavailable);
        mapRetry.setGravity(Gravity.CENTER);
        mapRetry.setPadding(dp(14), 0, dp(14), 0);
        mapRetry.setBackground(clickableSurface(SURFACE, 20, OUTLINE));
        mapRetry.setElevation(dp(3));
        mapRetry.setVisibility(View.GONE);
        mapRetry.setOnClickListener(view -> map.loadStyle(this::mapError));
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(WRAP_CONTENT, dp(48));
        retryParams.gravity = Gravity.CENTER_HORIZONTAL;
        retryParams.topMargin = dp(10);
        top.addView(mapRetry, retryParams);
    }

    private void buildWeekRoutes(Bundle state) {
        LinearLayout bar = row();
        bar.setBackground(shape(SURFACE, 18, OUTLINE));
        bar.setElevation(dp(4));
        bar.setClickable(true);
        TextView filter = text(14, MapPicker.WEEK_COLOR, true);
        filter.setId(R.id.week_route_filter);
        filter.setGravity(Gravity.CENTER_VERTICAL);
        filter.setPadding(dp(16), 0, dp(4), 0);
        filter.setBackground(clickableSurface(0, 16, 0));
        filter.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(filter, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView fit = text(14, GREEN, true);
        fit.setId(R.id.week_route_fit);
        fit.setText(R.string.week_routes_fit);
        fit.setContentDescription(getString(R.string.week_routes_fit_description));
        fit.setGravity(Gravity.CENTER);
        fit.setBackground(clickableSurface(SEARCH_SURFACE, 14, 0));
        bar.addView(fit, new LinearLayout.LayoutParams(dp(52), dp(48)));
        bar.addView(iconButton(LineIcon.Symbol.CLEAR, R.string.week_routes_hide, 0,
                v -> showWeekRoutes(false)), new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.setMargins(dp(16), dp(8), dp(16), 0);
        top.addView(bar, params);
        weekRoutes = new WeekRoutePreview(this, map, bar, filter, fit, state);
    }

    private void showWeekRoutes(boolean show) {
        dismissResults();
        hideKeyboard();
        weekRoutes.setEnabled(show);
        updateMapCredits();
    }

    private void updateMapCredits() {
        boolean roads = weekRoutes.enabled() || (mapTarget != null && mapTarget.route() != null);
        attribution.setText(roads ? R.string.route_map_credits : R.string.map_credits);
    }

    private void buildBottom() {
        bottom = column();
        root.addView(bottom, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));

        recenter = iconButton(LineIcon.Symbol.CENTER, R.string.recenter, SURFACE, view -> map.recenter());
        recenter.setElevation(dp(3));
        addMapControl(recenter, dp(8));

        LinearLayout zoomButtons = column();
        zoomButtons.setBackground(shape(SURFACE, 16, OUTLINE));
        zoomButtons.setElevation(dp(3));
        zoomButtons.addView(iconButton(LineIcon.Symbol.PLUS, R.string.zoom_in, 0,
                view -> map.zoom(true)), new LinearLayout.LayoutParams(MATCH_PARENT, dp(48)));
        zoomButtons.addView(divider());
        zoomButtons.addView(iconButton(LineIcon.Symbol.MINUS, R.string.zoom_out, 0,
                view -> map.zoom(false)), new LinearLayout.LayoutParams(MATCH_PARENT, dp(48)));
        addMapControl(zoomButtons, dp(12));

        LinearLayout card = column();
        locationCard = card;
        styleCard(card);
        bottom.addView(card, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout placeHeading = row();
        card.addView(placeHeading, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        placeName = text(21, INK, true);
        placeName.setMaxLines(2);
        placeName.setEllipsize(TextUtils.TruncateAt.END);
        placeHeading.addView(placeName, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        saveLocation = new Button(this, null, android.R.attr.borderlessButtonStyle);
        saveLocation.setId(R.id.save_location);
        saveLocation.setTextColor(GREEN);
        saveLocation.setOnClickListener(view -> editLocation(LocationLibrary.selectedId(this), selected));
        placeHeading.addView(saveLocation, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        selectionDetails = text(13, MUTED, false);
        selectionDetails.setPadding(0, dp(3), 0, dp(8));
        card.addView(selectionDetails);
        buildClockRow(card);
        buildNextSchedule(card);
        card.addView(divider());

        LinearLayout toggle = row();
        toggle.setMinimumHeight(dp(58));
        card.addView(toggle, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        manualMode = modeButton(toggle, R.id.mode_manual, R.string.manual_mode, false);
        scheduleMode = modeButton(toggle, R.id.mode_schedule, R.string.schedule, true);
        status = text(11, MUTED, true);
        status.setGravity(Gravity.CENTER);
        status.setLetterSpacing(0.08f);
        status.setPadding(dp(8), dp(5), dp(8), dp(5));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        statusParams.setMarginStart(dp(8));
        toggle.addView(status, statusParams);

        mockSwitch = new Switch(this);
        mockSwitch.setId(R.id.mock_switch);
        mockSwitch.setSaveEnabled(false);
        mockSwitch.setContentDescription(getString(R.string.mock_location));
        mockSwitch.setShowText(false);
        mockSwitch.setSwitchMinWidth(dp(50));
        mockSwitch.setMinimumHeight(dp(48));
        mockSwitch.setThumbTintList(switchColors(0xFFCCD5CE, SURFACE, 0xFFF3F6F1));
        mockSwitch.setTrackTintList(switchColors(0xFF7D8C82, GREEN, 0xFF819789));
        mockSwitch.setOnCheckedChangeListener((button, enabled) -> toggleMock(enabled));
        toggle.addView(mockSwitch, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));

        routeEditor = new RouteEditor(this, map, this::saveRoute, this::deleteRoute,
                this::closeRouteEditor, () -> {
                    hideKeyboard();
                    dismissResults();
                });
        styleCard(routeEditor.view);
        bottom.addView(routeEditor.view, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        positionEditor = new PositionEditor(this, map, clockWorker, this::savePosition, this::closePositionEditor);
        styleCard(positionEditor.view);
        bottom.addView(positionEditor.view, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        attribution = text(11, INK, false);
        attribution.setText(R.string.map_credits);
        attribution.setPadding(dp(8), dp(4), dp(8), dp(4));
        attribution.setGravity(Gravity.CENTER);
        attribution.setBackground(clickableSurface(0xEDFDFEFA, 12, 0));
        attribution.setOnClickListener(view -> showCredits());
        LinearLayout.LayoutParams creditParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        creditParams.gravity = Gravity.END;
        creditParams.topMargin = dp(5);
        bottom.addView(attribution, creditParams);
    }

    private Button modeButton(LinearLayout row, int id, int label, boolean scheduled) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setId(id);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setPadding(dp(3), 0, dp(3), 0);
        button.setMinHeight(dp(48));
        button.setOnClickListener(view -> switchMode(scheduled));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        params.setMarginEnd(dp(4));
        row.addView(button, params);
        return button;
    }

    private void styleMode(Button button, boolean chosen, boolean pending) {
        button.setEnabled(!pending);
        button.setSelected(chosen);
        button.setTextColor(chosen ? SURFACE : GREEN);
        button.setBackground(clickableSurface(chosen ? GREEN : SEARCH_SURFACE, 14, 0));
    }

    private void switchMode(boolean schedule) {
        if (schedule == ScheduleStore.enabled(this)) return;
        if (schedule && ScheduleStore.loadPlan(this).isEmpty()) {
            startActivityForResult(new Intent(this, ScheduleActivity.class), SCHEDULE_REQUEST);
            return;
        }
        if (!schedule && selected == null && MockLocationService.isRunning()) {
            Toast.makeText(this, R.string.manual_choose_pin, Toast.LENGTH_SHORT).show();
            return;
        }
        ScheduleStore.setEnabled(this, schedule);
        onScheduleChanged();
    }

    private boolean openMarkers(List<String> ids) {
        if (isEditingMap()) return false;
        List<LocationLibrary.Entry> hits = LocationLibrary.entries(this);
        hits.removeIf(entry -> !ids.contains(entry.id()));
        if (hits.isEmpty()) return false;
        hideKeyboard();
        dismissResults();
        if (hits.size() == 1) {
            markerActions(hits.get(0));
        } else {
            LocationPicker.choose(this, hits, R.string.marker_choose, this::markerActions);
        }
        return true;
    }

    private void markerActions(LocationLibrary.Entry entry) {
        String[] labels = {getString(R.string.marker_use), getString(R.string.edit_location_short), getString(R.string.marker_add_visit)};
        new AlertDialog.Builder(this).setTitle(entry.name()).setItems(labels, (dialog, which) -> {
            if (which == 0) {
                selectTarget(entry.target(), entry.id(), true);
            } else if (which == 1) {
                if (entry.target().route() != null) {
                    openRouteEditor(entry.id(), entry.target());
                } else {
                    new AlertDialog.Builder(this).setTitle(entry.name()).setItems(new String[]{
                            getString(R.string.library_edit_details), getString(R.string.library_move_on_map)},
                            (picker, action) -> {
                                if (action == 0) editLocation(entry.id(), entry.target());
                                else openPositionEditor(entry, entry.target().center());
                            }).setNegativeButton(android.R.string.cancel, null).show();
                }
            } else {
                startActivityForResult(new Intent(this, ScheduleActivity.class)
                        .putExtra(ScheduleActivity.ADD_VISIT, entry.id()), SCHEDULE_REQUEST);
            }
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void styleCard(LinearLayout card) {
        card.setPadding(dp(18), dp(13), dp(18), dp(3));
        card.setBackground(shape(SURFACE, 24, OUTLINE));
        card.setElevation(dp(5));
        card.setClickable(true);
    }

    private void submitSearch() {
        String query = searchBox.getText().toString().trim();
        if (query.isEmpty()) {
            searchBox.requestFocus();
            getSystemService(InputMethodManager.class).showSoftInput(searchBox,
                    InputMethodManager.SHOW_IMPLICIT);
            return;
        }
        if (searchTask != null) {
            return;
        }
        hideKeyboard();
        try {
            Place coordinates = AddressSearch.parseCoordinates(query);
            if (coordinates != null) {
                select(coordinates, true);
                return;
            }
        } catch (IllegalArgumentException invalid) {
            showSearchMessage(R.string.invalid_coordinates);
            return;
        }
        showSearchMessage(R.string.searching);
        int generation = ++searchGeneration;
        searchTask = searchWorker.submit(() -> {
            try {
                List<AddressSearch.Result> matches = AddressSearch.lookup(query);
                runOnUiThread(() -> {
                    if (generation == searchGeneration && !isDestroyed()) {
                        searchTask = null;
                        showResults(matches);
                    }
                });
            } catch (java.io.IOException | org.json.JSONException error) {
                runOnUiThread(() -> {
                    if (generation == searchGeneration && !isDestroyed()) {
                        searchTask = null;
                        showSearchMessage(R.string.search_failed);
                    }
                });
            }
        });
    }

    private void showResults(List<AddressSearch.Result> matches) {
        if (matches.isEmpty()) {
            showSearchMessage(R.string.search_empty);
            return;
        }
        results.removeAllViews();
        TextView heading = text(13, MUTED, true);
        heading.setText(R.string.search_results);
        heading.setPadding(dp(16), dp(11), dp(16), dp(7));
        results.addView(heading);
        for (AddressSearch.Result match : matches) {
            LinearLayout entry = column();
            entry.setPadding(dp(16), dp(9), dp(16), dp(9));
            entry.setMinimumHeight(dp(56));
            entry.setBackground(clickableSurface(SURFACE, 10, 0));
            TextView title = text(16, INK, true);
            title.setText(match.place().label().isEmpty()
                    ? match.place().coordinates() : match.place().label());
            entry.addView(title);
            if (!match.details().isEmpty()) {
                TextView detail = text(13, MUTED, false);
                detail.setText(match.details());
                entry.addView(detail);
            }
            entry.setOnClickListener(view -> select(match.place(), true));
            results.addView(entry, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
        resultsPanel.setVisibility(View.VISIBLE);
        resultsPanel.scrollTo(0, 0);
    }

    private void showSearchMessage(int message) {
        results.removeAllViews();
        TextView label = text(14, MUTED, false);
        label.setText(message);
        label.setPadding(dp(16), dp(14), dp(16), dp(14));
        results.addView(label);
        resultsPanel.setVisibility(View.VISIBLE);
    }

    private void dismissResults() {
        searchGeneration++;
        if (searchTask != null) {
            searchTask.cancel(true);
            searchTask = null;
        }
        resultsPanel.setVisibility(View.GONE);
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
        searchBox.clearFocus();
        root.requestFocus();
    }

    private void select(Place place, boolean center) {
        if (routeEditor.isOpen()) {
            hideKeyboard();
            dismissResults();
            routeEditor.pick(place, center);
        } else if (positionEditor.isOpen()) {
            hideKeyboard();
            dismissResults();
            positionEditor.pick(place, center);
        } else {
            selectTarget(new MockTarget(place, 0), null, center);
        }
    }

    private void selectTarget(MockTarget target, String entryId, boolean center) {
        hideKeyboard();
        dismissResults();
        if (usingArmedSchedule()) {
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.manual_switch_title, target.center().title(this)))
                    .setMessage(R.string.manual_switch_body)
                    .setPositiveButton(R.string.manual_switch, (dialog, item) -> useManual(target, entryId, center))
                    .setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        useManual(target, entryId, center);
    }

    private void useManual(MockTarget target, String entryId, boolean center) {
        boolean switching = ScheduleStore.enabled(this);
        boolean sameArea = target.sameArea(selected);
        LocationLibrary.select(this, target, entryId);
        if (switching) reloadSchedule();
        displayTarget(target, center);
        if (switching && sameArea && MockLocationService.isRunning()) {
            MockLocationService.apply(this);
        }
    }

    private void displayTarget(MockTarget target, boolean center) {
        boolean changedArea = !target.sameArea(selected);
        selected = target;
        if (!usingArmedSchedule()) {
            map.select(target, center);
            mapTarget = target;
        }
        renderSelection();
        if (changedArea && MockLocationService.isRunning() && !ScheduleStore.enabled(this)) {
            MockLocationService.apply(this);
        }
    }

    private void showLibrary() {
        hideKeyboard();
        dismissResults();
        if (!isEditingMap()) {
            openLibrary(null);
        }
    }

    private void openLibrary(Bundle state) {
        Intent intent = new Intent(this, LocationLibraryActivity.class);
        if (state != null) {
            intent.putExtra(LocationLibraryActivity.LIBRARY_STATE, state);
        }
        startActivityForResult(intent, LOCATION_LIBRARY_REQUEST);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CONFIGURATION_REQUEST && result == RESULT_OK) {
            selected = MockTarget.load(this);
            weekRoutes.setEnabled(Place.preferences(this).getBoolean(WeekRoutePreview.ENABLED, false));
            onScheduleChanged();
            return;
        }
        if (request == SCHEDULE_REQUEST && result == RESULT_OK && data != null
                && ScheduleActivity.START_ON_MAP.equals(data.getAction())) {
            reloadSchedule();
            toggleMock(true);
            return;
        }
        if (request != LOCATION_LIBRARY_REQUEST || result != RESULT_OK || data == null || data.getAction() == null) {
            return;
        }
        String id = data.getStringExtra(LocationLibraryActivity.ENTRY_ID);
        LocationLibrary.Entry entry = LocationLibrary.find(this, id);
        if (LocationLibraryActivity.USE_LOCATION.equals(data.getAction())) {
            if (entry != null) {
                if (entry.group() != null) {
                    Map<String, LocationLibrary.Entry> locations = new HashMap<>();
                    for (LocationLibrary.Entry location : LocationLibrary.entries(this)) {
                        locations.put(location.id(), location);
                    }
                    List<LocationLibrary.Entry> members = entry.members(locations);
                    if (members.isEmpty()) {
                        Toast.makeText(this, R.string.group_member_required, Toast.LENGTH_SHORT).show();
                        openLibrary(data.getBundleExtra(LocationLibraryActivity.LIBRARY_STATE));
                        return;
                    }
                    entry = LocationLibrary.manualPick(this, entry, members);
                }
                selectTarget(entry.target(), entry.id(), true);
            }
            return;
        }
        libraryReturn = data.getBundleExtra(LocationLibraryActivity.LIBRARY_STATE);
        switch (data.getAction()) {
            case LocationLibraryActivity.NEW_POINT, LocationLibraryActivity.NEW_RADIUS -> {
                startMapEditor(this::closePositionEditor, R.string.map_credits);
                positionEditor.create(LocationLibraryActivity.NEW_RADIUS.equals(data.getAction()));
            }
            case LocationLibraryActivity.MOVE_LOCATION -> {
                if (entry != null && entry.target() != null && entry.target().route() == null) {
                    openPositionEditor(entry, entry.target().center());
                }
            }
            case LocationLibraryActivity.EDIT_ROUTE -> {
                if (id == null || (entry != null && entry.target() != null && entry.target().route() != null)) {
                    openRouteEditor(id, entry == null ? null : entry.target());
                }
            }
            case LocationLibraryActivity.SAVE_ROUTE -> {
                MockTarget pin = MockTarget.load(this);
                if (pin != null && pin.route() != null) {
                    openRouteEditor(null, pin);
                }
            }
        }
        if (!isEditingMap()) {
            returnToLibrary();
        }
    }

    private void editLocation(String entryId, MockTarget target) {
        if (target.route() != null) {
            openRouteEditor(entryId, target);
            return;
        }
        hideKeyboard();
        dismissResults();
        LocationDialogs.edit(this, target, entryId, updated -> {
            boolean select = entryId == null || entryId.equals(LocationLibrary.selectedId(this));
            LocationLibrary.save(this, entryId, updated, select);
            if (select) {
                displayTarget(updated, updated.isRadius() && !updated.sameArea(selected));
            }
            onLibraryChanged();
        }, this::onLibraryChanged);
    }

    private void openRouteEditor(String entryId, MockTarget existing) {
        startMapEditor(this::closeRouteEditor, R.string.route_map_credits);
        routeEditor.open(entryId, existing, mapTarget == null ? null : mapTarget.center());
    }

    private void openPositionEditor(LocationLibrary.Entry entry, Place draft) {
        startMapEditor(this::closePositionEditor, R.string.map_credits);
        positionEditor.open(entry, draft);
    }

    private void startMapEditor(Runnable cancel, int credits) {
        hideKeyboard();
        dismissResults();
        weekRoutes.setEditing(true);
        locationCard.setVisibility(View.GONE);
        recenter.setVisibility(View.VISIBLE);
        attribution.setText(credits);
        if (Build.VERSION.SDK_INT >= 33) {
            mapEditorBack = cancel::run;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, mapEditorBack);
        }
    }

    private void saveRoute(RouteEditor.Saved route) {
        boolean select = route.entryId() == null ? !usingArmedSchedule()
                : route.entryId().equals(LocationLibrary.selectedId(this));
        LocationLibrary.save(this, route.entryId(), route.target(), select, route.startZone());
        routeEditor.close();
        endMapEditor();
        if (select) {
            displayTarget(route.target(), true);
        }
        onLibraryChanged();
        returnToLibrary();
    }

    private void deleteRoute() {
        routeEditor.close();
        endMapEditor();
        onLibraryChanged();
        returnToLibrary();
    }

    private void closeRouteEditor() {
        routeEditor.close();
        endMapEditor();
        returnToLibrary();
    }

    private void savePosition(PositionEditor.Saved change) {
        String id = change.id();
        boolean select = id != null && id.equals(LocationLibrary.selectedId(this));
        LocationLibrary.save(this, id, change.target(), select, change.zone());
        positionEditor.close();
        map.select(mapTarget, !select);
        endMapEditor();
        if (select) {
            displayTarget(change.target(), true);
        }
        if (id == null) {
            map.showSavedLocations(LocationLibrary.entries(this));
            Toast.makeText(this, change.target().isRadius() ? R.string.location_radius_saved : R.string.location_point_saved,
                    Toast.LENGTH_SHORT).show();
        } else {
            onLibraryChanged();
        }
        returnToLibrary();
    }

    private void closePositionEditor() {
        positionEditor.close();
        map.select(mapTarget, true);
        endMapEditor();
        returnToLibrary();
    }

    private void endMapEditor() {
        if (Build.VERSION.SDK_INT >= 33 && mapEditorBack != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mapEditorBack);
            mapEditorBack = null;
        }
        dismissResults();
        hideKeyboard();
        weekRoutes.setEditing(false);
        locationCard.setVisibility(View.VISIBLE);
        renderSelection();
    }

    private void returnToLibrary() {
        Bundle state = libraryReturn;
        libraryReturn = null;
        if (state != null) {
            openLibrary(state);
        }
    }

    private boolean isEditingMap() {
        return routeEditor.isOpen() || positionEditor.isOpen();
    }

    @SuppressLint("GestureBackNavigation") // Android 13+ uses the registered route editor callback.
    @Override public void onBackPressed() {
        if (routeEditor.isOpen()) {
            closeRouteEditor();
        } else if (positionEditor.isOpen()) {
            closePositionEditor();
        } else {
            super.onBackPressed();
        }
    }

    private void onLibraryChanged() {
        map.showSavedLocations(LocationLibrary.entries(this));
        reloadSchedule();
        FlexibleRoads.prepare(this, false);
        if (ScheduleStore.enabled(this) && MockLocationService.isRunning()) {
            MockLocationService.apply(this);
        }
        renderSelection();
    }

    private boolean usingArmedSchedule() {
        return ScheduleStore.enabled(this) && MockLocationService.state != MockLocationService.State.OFF;
    }

    private void buildNextSchedule(LinearLayout card) {
        nextSchedule = column();
        nextSchedule.setVisibility(View.GONE);
        nextSchedule.addView(divider());
        LinearLayout details = column();
        details.setPadding(0, dp(9), 0, dp(9));
        nextSchedule.addView(details);

        nextLocation = text(14, INK, true);
        nextLocation.setId(R.id.next_schedule_location);
        nextLocation.setMaxLines(2);
        nextLocation.setEllipsize(TextUtils.TruncateAt.END);
        details.addView(nextLocation);
        nextStart = text(13, MUTED, false);
        nextStart.setId(R.id.next_schedule_start);
        details.addView(nextStart);
        card.addView(nextSchedule);
    }

    private void reloadSchedule() {
        displayedSchedule = ScheduleStore.enabled(this) ? ScheduleStore.loadPlan(this) : null;
        renderNextSchedule();
        weekRoutes.refresh();
    }

    private void renderNextSchedule() {
        SchedulePlan.Upcoming upcoming = displayedSchedule == null
                ? null : displayedSchedule.nextStartAfter(Instant.now());
        nextSchedule.setVisibility(upcoming == null ? View.GONE : View.VISIBLE);
        if (upcoming == null) {
            return;
        }
        nextLocation.setText(getString(R.string.next_schedule_location,
                upcoming.slot().name()));
        long time = upcoming.start().toEpochMilli();
        int flags = DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_WEEKDAY
                | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_ABBREV_WEEKDAY;
        String localStart = DateUtils.formatDateRange(this, new Formatter(), time, time,
                flags, upcoming.slot().entry().zone().getId()).toString();
        nextStart.setText(getString(R.string.next_schedule_start, localStart));
    }

    private void buildClockRow(LinearLayout card) {
        clockRow = row();
        clockRow.setVisibility(View.GONE);
        clockRow.setMinimumHeight(dp(36));
        clockRow.setPadding(0, 0, 0, dp(8));
        card.addView(clockRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        TextView label = text(14, MUTED, true);
        label.setText(R.string.local_time);
        label.setLabelFor(R.id.local_clock);
        label.setPaddingRelative(0, 0, dp(12), 0);
        clockRow.addView(label, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));

        localClock = new TextClock(this);
        localClock.setId(R.id.local_clock);
        localClock.setTextColor(GREEN);
        localClock.setTextSize(18);
        localClock.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        var locale = getResources().getConfiguration().getLocales().get(0);
        localClock.setFormat12Hour(DateFormat.getBestDateTimePattern(locale, "hm"));
        localClock.setFormat24Hour(DateFormat.getBestDateTimePattern(locale, "Hm"));
        clockRow.addView(localClock, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));

        clockStatus = text(13, MUTED, false);
        clockRow.addView(clockStatus, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
    }

    private void showLocalTime(Place place, boolean keepClockVisible) {
        clockPlace = place;
        if (clockTask != null) {
            clockTask.cancel(true);
            clockTask = null;
        }
        clockRow.setVisibility(place == null ? View.GONE : View.VISIBLE);
        if (!keepClockVisible) {
            localClock.setVisibility(View.GONE);
        }
        if (place == null) {
            return;
        }
        if (!keepClockVisible) {
            clockStatus.setVisibility(View.VISIBLE);
            clockStatus.setText(R.string.time_zone_loading);
        }
        clockTask = clockWorker.submit(() -> {
            String zoneId;
            try {
                zoneId = TimeZoneLookup.forPlace(getAssets(), place);
            } catch (IOException e) {
                Log.w("Ambletwin", "Could not read the time-zone data", e);
                zoneId = null;
            }
            String resolvedZone = zoneId;
            runOnUiThread(() -> {
                if (clockPlace != place || isDestroyed()) {
                    return;
                }
                clockTask = null;
                if (resolvedZone == null) {
                    localClock.setVisibility(View.GONE);
                    clockStatus.setText(R.string.local_time_unavailable);
                    clockStatus.setVisibility(View.VISIBLE);
                    return;
                }
                if (!resolvedZone.equals(localClock.getTimeZone())) {
                    localClock.setTimeZone(resolvedZone);
                }
                clockStatus.setVisibility(View.GONE);
                localClock.setVisibility(View.VISIBLE);
            });
        });
    }

    private void toggleMock(boolean enabled) {
        if (renderInProgress) {
            return;
        }
        if (!enabled) {
            MockLocationService.stop(this);
        } else if (!MockLocationService.isSelected(this)) {
            renderSelection();
            showSetup();
        } else if (!MockLocationService.locationEnabled(this)) {
            renderSelection();
            new AlertDialog.Builder(this).setTitle(R.string.enable_location_title)
                    .setMessage(R.string.enable_location_body)
                    .setPositiveButton(R.string.location_settings,
                            (dialog, item) -> openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    .setNegativeButton(R.string.close, null).show();
        } else {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PERMISSION_GRANTED
                    && !Place.preferences(this).getBoolean("notification_prompt_shown", false)) {
                Place.preferences(this).edit().putBoolean("notification_prompt_shown", true).apply();
                renderSelection();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        NOTIFICATION_PERMISSION_REQUEST);
            } else {
                MockLocationService.apply(this);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST && results.length > 0) {
            MockLocationService.apply(this);
        }
    }

    private void renderServiceUpdate() {
        if (displayedState != MockLocationService.State.ACTIVE) {
            requestFusedLocationPermission();
        }
        if (isEditingMap()) {
            return;
        }
        SchedulePlan.Match match = displayedSchedule == null ? null : MockLocationService.scheduledMatch();
        if (displayedState == MockLocationService.State.ACTIVE && MockLocationService.state == displayedState
                && mapTarget != null && (mapTarget.route() != null || mapTarget.isRadius())
                && Objects.equals(displayedMatch, match)) {
            renderCurrentFix(mapTarget, true);
        } else {
            renderSelection();
        }
    }

    private void requestFusedLocationPermission() {
        if (!resumed || !MockLocationService.isRunning() || PlayServicesMock.hasPermission(this)) {
            return;
        }
        var prefs = Place.preferences(this);
        if (!prefs.getBoolean(FUSED_LOCATION_PERMISSION_PROMPT, false) && PlayServicesMock.isAvailable(this)) {
            prefs.edit().putBoolean(FUSED_LOCATION_PERMISSION_PROMPT, true).apply();
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, FUSED_LOCATION_PERMISSION_REQUEST);
        }
    }

    private void renderSelection() {
        if (isEditingMap()) {
            return;
        }
        MockLocationService.State state = MockLocationService.state;
        boolean active = state == MockLocationService.State.ACTIVE;
        boolean starting = state == MockLocationService.State.STARTING;
        boolean stopping = state == MockLocationService.State.STOPPING;
        boolean scheduleEnabled = displayedSchedule != null;
        boolean scheduled = scheduleEnabled;
        SchedulePlan.Match match = scheduled ? MockLocationService.scheduledMatch() : null;
        if (scheduled && match == null) match = displayedSchedule.targetAt(Instant.now());
        displayedState = state;
        displayedMatch = match;
        MockTarget visible = scheduled ? (match == null ? null : match.slot().target()) : selected;
        String selectedId = LocationLibrary.selectedId(this);
        String displayedId = match != null ? match.displayedLocationId() : scheduled ? null : selectedId;
        map.setDisplayedLocationId(visible == null ? null : displayedId);
        if (visible != mapTarget) {
            boolean center = visible != null && !visible.sameArea(mapTarget);
            map.select(visible, center && !(scheduled && weekRoutes.showingPaths()));
            mapTarget = visible;
        }
        boolean hasPlace = visible != null;
        Place center = hasPlace ? visible.center() : null;
        RoadRoute route = hasPlace ? visible.route() : null;
        updateMapCredits();
        placeName.setText(hasPlace ? center.title(this) : getString(scheduled
                ? R.string.notification_starting : R.string.choose_location));
        saveLocation.setVisibility(hasPlace && !scheduled ? View.VISIBLE : View.GONE);
        saveLocation.setText(selectedId == null
                ? R.string.save_location : R.string.edit_location_short);
        boolean radius = hasPlace && visible.isRadius();
        String description = null;
        if (!hasPlace) {
            description = getString(scheduled ? R.string.schedule_loading : R.string.choose_location_hint);
        } else if (route != null) {
            description = LocationDialogs.routeDescription(this, route);
        } else if (radius) {
            description = LocationDialogs.radiusDescription(this, visible.radiusMeters());
        }
        if (match != null) {
            String scheduleStatus = getString(match.inInterval()
                    ? R.string.schedule_active_description : R.string.schedule_held_description);
            if (match.slot().isGroup()) {
                scheduleStatus = getString(R.string.library_entry_details, scheduleStatus, match.slot().name());
            } else if (!match.picks().isEmpty()) {
                List<String> chosen = new java.util.ArrayList<>();
                for (GroupPicks.Pick pick : match.picks()) {
                    chosen.add(pick.member().name());
                }
                scheduleStatus = getString(R.string.group_drive_pick, TextUtils.join(", ", chosen));
            }
            description = description == null ? scheduleStatus
                    : getString(R.string.library_entry_details, scheduleStatus, description);
        }
        boolean canStart = scheduleEnabled
                ? active || !displayedSchedule.isEmpty()
                : selected != null;
        if (scheduleEnabled && !canStart && !starting && !stopping) {
            description = getString(R.string.schedule_add_to_start);
        }
        int error = MockLocationService.errorMessage;
        selectionDetails.setText(error == 0 ? description : getString(error));
        selectionDetails.setVisibility(error == 0 && description == null ? View.GONE : View.VISIBLE);
        if (scheduleEnabled && state == MockLocationService.State.OFF && canStart && error == 0) {
            selectionDetails.setText(R.string.schedule_paused);
            selectionDetails.setVisibility(View.VISIBLE);
        }
        if (error != 0 && error != shownError) {
            selectionDetails.announceForAccessibility(getString(error));
        }
        shownError = error;
        recenter.setVisibility(hasPlace ? View.VISIBLE : View.GONE);
        renderCurrentFix(visible, active);
        status.setText(switch (state) {
            case ACTIVE -> R.string.status_on;
            case STARTING -> R.string.status_starting;
            case STOPPING -> R.string.status_stopping;
            case OFF -> R.string.status_off;
        });
        status.setBackground(shape(active ? MINT : SEARCH_SURFACE, 20, 0));
        status.setTextColor(active ? GREEN : MUTED);
        styleMode(manualMode, !scheduleEnabled, starting || stopping);
        styleMode(scheduleMode, scheduleEnabled, starting || stopping);
        mockSwitch.setContentDescription(getString(scheduleEnabled ? R.string.mock_schedule : R.string.mock_location));
        renderInProgress = true;
        mockSwitch.setEnabled((active || canStart) && !starting && !stopping);
        mockSwitch.setChecked(active || starting);
        renderInProgress = false;
    }

    private void renderCurrentFix(MockTarget visible, boolean active) {
        RoadRoute route = visible == null ? null : visible.route();
        MockLocationService.PublishedFix fix = active && visible != null && (visible.isRadius() || route != null)
                ? MockLocationService.currentFixFor(visible) : null;
        Place current = fix == null ? null : fix.point();
        GeoCircle.Arc path = fix == null ? null : fix.radiusPath();
        map.showMockPoint(current, path);
        Place timeAt = current != null ? current : visible == null ? null : visible.center();
        boolean sameMovingTarget = current != null && visible.sameArea(clockMovingTarget);
        Place end = path != null ? path.end() : route == null ? null : route.last();
        boolean clockChanged = clockPlace == null ? timeAt != null : !clockPlace.sameCoordinates(timeAt);
        long now = SystemClock.elapsedRealtime();
        if (clockChanged && (!sameMovingTarget || current.sameCoordinates(end)
                || now - movingClockUpdatedAt >= 5000)) {
            clockMovingTarget = current == null ? null : visible;
            movingClockUpdatedAt = now;
            showLocalTime(timeAt, sameMovingTarget && localClock.getVisibility() == View.VISIBLE);
        }
    }

    private void mapError(boolean show) {
        if (mapRetry != null) {
            mapRetry.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private void showMenu(View anchor) {
        if (isEditingMap()) {
            return;
        }
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, R.string.schedule, 0, R.string.schedule);
        menu.getMenu().add(0, R.string.week_routes, 1, R.string.week_routes)
                .setCheckable(true).setChecked(weekRoutes.enabled());
        menu.getMenu().add(0, R.string.settings, 2, R.string.settings);
        menu.getMenu().add(0, R.string.configuration, 3, R.string.configuration);
        menu.getMenu().add(0, R.string.setup, 4, R.string.setup);
        menu.getMenu().add(0, R.string.credits_title, 5, R.string.credits_title);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.string.schedule) {
                dismissResults();
                hideKeyboard();
                startActivityForResult(new Intent(this, ScheduleActivity.class), SCHEDULE_REQUEST);
            } else if (item.getItemId() == R.string.week_routes) {
                showWeekRoutes(!weekRoutes.enabled());
            } else if (item.getItemId() == R.string.settings) {
                dismissResults();
                hideKeyboard();
                LocationDialogs.showSettings(this, workdaysChanged -> {
                    if (workdaysChanged && ScheduleStore.enabled(this)) {
                        onScheduleChanged();
                    } else {
                        if (workdaysChanged) weekRoutes.refresh();
                        renderSelection();
                    }
                });
            } else if (item.getItemId() == R.string.configuration) {
                dismissResults();
                hideKeyboard();
                startActivityForResult(new Intent(this, ConfigurationActivity.class), CONFIGURATION_REQUEST);
            } else if (item.getItemId() == R.string.setup) {
                showSetup();
            } else {
                showCredits();
            }
            return true;
        });
        menu.show();
    }

    private void onScheduleChanged() {
        map.showSavedLocations(LocationLibrary.entries(this));
        reloadSchedule();
        FlexibleRoads.prepare(this, false);
        if (MockLocationService.isRunning()) {
            if (!ScheduleStore.enabled(this) && selected == null) {
                MockLocationService.stop(this);
            } else {
                MockLocationService.apply(this);
            }
        }
        renderSelection();
    }

    private void showSetup() {
        new AlertDialog.Builder(this).setTitle(R.string.setup)
                .setMessage(R.string.setup_body)
                .setPositiveButton(R.string.open_developer_options,
                        (dialog, item) -> openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                .setNegativeButton(R.string.close, null).show();
    }

    private void showCredits() {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.credits_title)
                .setMessage(Html.fromHtml(getString(R.string.credits_body) + "<br><br>"
                        + getString(R.string.route_credits_body) + "<br><br>"
                        + getString(R.string.elevation_credits_body), Html.FROM_HTML_MODE_LEGACY))
                .setPositiveButton(R.string.close, null).show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            message.setMovementMethod(LinkMovementMethod.getInstance());
        }
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private TextView text(float size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return view;
    }

    private View divider() {
        View view = new View(this);
        view.setBackgroundColor(OUTLINE);
        view.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(1)));
        return view;
    }

    private void addMapControl(View control, int bottomMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), WRAP_CONTENT);
        params.gravity = Gravity.END;
        params.bottomMargin = bottomMargin;
        bottom.addView(control, params);
    }

    private ImageButton iconButton(LineIcon.Symbol icon, int label, int surface,
                                   View.OnClickListener click) {
        ImageButton button = new ImageButton(this);
        button.setImageDrawable(new LineIcon(icon, INK));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setMinimumHeight(dp(48));
        button.setBackground(clickableSurface(surface, 16, 0));
        button.setContentDescription(getString(label));
        button.setTooltipText(getString(label));
        button.setOnClickListener(click);
        return button;
    }

    private GradientDrawable shape(int fill, int radius, int border) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        if (border != 0) {
            background.setStroke(dp(1), border);
        }
        return background;
    }

    private RippleDrawable clickableSurface(int fill, int radius, int border) {
        ColorStateList tint = ColorStateList.valueOf(RIPPLE);
        return fill == 0
                ? new RippleDrawable(tint, null, shape(0xFFFFFFFF, radius, 0))
                : new RippleDrawable(tint, shape(fill, radius, border), null);
    }

    private static ColorStateList switchColors(int disabled, int checked, int off) {
        return new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {android.R.attr.state_checked}, {}},
                new int[]{disabled, checked, off});
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    @Override protected void onStart() {
        super.onStart();
        selected = MockTarget.load(this);
        displayedState = null;
        map.view.onStart();
        weekRoutes.start();
        IntentFilter clockChanges = new IntentFilter(Intent.ACTION_TIME_TICK);
        clockChanges.addAction(Intent.ACTION_TIME_CHANGED);
        registerReceiver(scheduleClock, clockChanges);
        map.showSavedLocations(LocationLibrary.entries(this));
        reloadSchedule();
        FlexibleRoads.observe(routineRoadObserver);
        MockLocationService.observe(serviceObserver);
    }

    @Override protected void onResume() {
        super.onResume();
        map.view.onResume();
        resumed = true;
        requestFusedLocationPermission();
    }

    @Override protected void onPause() {
        resumed = false;
        map.view.onPause();
        super.onPause();
    }

    @Override protected void onStop() {
        unregisterReceiver(scheduleClock);
        FlexibleRoads.removeObserver(routineRoadObserver);
        MockLocationService.removeObserver(serviceObserver);
        weekRoutes.stop();
        map.view.onStop();
        super.onStop();
    }

    @Override public void onLowMemory() { super.onLowMemory(); map.view.onLowMemory(); }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        map.view.onSaveInstanceState(outState);
        weekRoutes.save(outState);
        outState.putString("query", searchBox.getText().toString());
        outState.putBundle(LocationLibraryActivity.LIBRARY_STATE, libraryReturn);
        positionEditor.saveState(outState);
        routeEditor.saveState(outState);
    }

    @Override protected void onDestroy() {
        dismissResults();
        routeEditor.destroy();
        positionEditor.close();
        searchWorker.shutdownNow();
        clockWorker.shutdownNow();
        weekRoutes.destroy();
        map.view.onDestroy();
        super.onDestroy();
    }
}
