package io.github.eliotcougar.ambletwin;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.MalformedJsonException;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.text.DateFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class ConfigurationActivity extends CollectionScreenActivity {
    private static final int EXPORT = 1, IMPORT = 2, RESTORE = 3;
    private Transfer transfer;
    private AlertDialog dialog;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        transfer = getLastNonConfigurationInstance() instanceof Transfer retained ? retained : new Transfer();
        LinearLayout root = column();
        root.setBackgroundColor(SURFACE);
        configureInsets(root);
        var bar = titleBar(R.string.configuration, R.string.schedule_back_to_map, null);
        bar.setPadding(dp(16), dp(6), dp(16), dp(10));
        root.addView(bar);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(wideLayout() ? 48 : 20), dp(8), dp(wideLayout() ? 48 : 20), dp(28));
        LinearLayout here = column();
        here.setPadding(dp(18), dp(14), dp(18), dp(16));
        here.setBackground(surface(MINT, 20, 0));
        line(here, R.string.configuration_here, 16, GREEN, true, 0);
        TextView summary = label(16, INK, false);
        summary.setText(getString(R.string.configuration_summary, LocationLibrary.entries(this).size(),
                ScheduleStore.entries(this).size(), FlexibleStore.visits(this).size()));
        summary.setLineSpacing(dp(3), 1);
        summary.setPadding(0, dp(6), 0, 0);
        here.addView(summary);
        content.addView(here);
        line(content, R.string.configuration_save, 20, INK, true, 24);
        line(content, R.string.configuration_save_detail, 15, MUTED, false, 6);
        line(content, R.string.configuration_privacy, 14, 0xFF865119, false, 10);
        button(content, true);
        line(content, R.string.configuration_restore, 20, INK, true, 26);
        line(content, R.string.configuration_restore_detail, 15, MUTED, false, 6);
        button(content, false);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    private void line(LinearLayout parent, int res, int size, int color, boolean bold, int gap) {
        TextView view = label(size, color, bold);
        view.setText(res);
        view.setLineSpacing(dp(2), 1);
        view.setPadding(0, dp(gap), 0, 0);
        parent.addView(view);
    }

    private void button(LinearLayout parent, boolean export) {
        Button button = export ? action(R.id.configuration_export, GREEN, 0xFFFFFFFF)
                : action(R.id.configuration_import, SOFT, GREEN);
        button.setText(export ? R.string.configuration_export : R.string.configuration_import);
        button.setOnClickListener(view -> pick(export));
        var params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = dp(14);
        parent.addView(button, params);
    }

    private void pick(boolean export) {
        Intent intent = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/json" : "*/*");
        if (export) {
            String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT));
            intent.putExtra(Intent.EXTRA_TITLE, "Ambletwin-" + time + ".json");
        }
        try {
            startActivityForResult(intent, export ? EXPORT : IMPORT);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            message(R.string.configuration_picker_error);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || (request != EXPORT && request != IMPORT)) return;
        Uri uri = data == null ? null : data.getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            transfer.message = request == EXPORT ? R.string.configuration_write_error : R.string.configuration_read_error;
            render();
            return;
        }
        transfer.start(getApplicationContext(), request, uri);
    }

    // Keep the validated document in memory across rotation, never in a Bundle or a public temp file.
    @Override public Object onRetainNonConfigurationInstance() { return transfer; }

    @Override protected void onStart() {
        super.onStart();
        transfer.changed = this::render;
        render();
    }

    @Override protected void onStop() {
        transfer.changed = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }

    private void message(int text) {
        dialog = new AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show();
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        if (dialog != null) dialog.dismiss();
        if (transfer.busy != 0) {
            dialog = new AlertDialog.Builder(this).setCancelable(false).setMessage(transfer.busy).show();
        } else if (transfer.message != 0) {
            int result = transfer.message;
            transfer.message = 0;
            if (result == R.string.configuration_imported || result == R.string.configuration_exported) {
                Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                if (result == R.string.configuration_imported) {
                    setResult(RESULT_OK);
                    finish();
                }
            } else message(result);
        } else if (transfer.preview != null) {
            var file = transfer.preview;
            String date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(file.created));
            String summary = getString(R.string.configuration_summary, file.locations, file.intervals, file.visits);
            String details = getString(R.string.configuration_details, date, summary, file.drives, file.changes,
                    file.home == null ? getString(R.string.configuration_no_home) : file.home);
            boolean off = MockLocationService.state == MockLocationService.State.OFF;
            var builder = new AlertDialog.Builder(this).setTitle(R.string.configuration_preview)
                    .setMessage(off ? details : getString(R.string.configuration_off) + "\n\n" + details)
                    .setNegativeButton(android.R.string.cancel, (d, which) -> transfer.preview = null)
                    .setOnCancelListener(d -> transfer.preview = null);
            if (off) builder.setPositiveButton(R.string.configuration_replace, (d, which) -> {
                if (MockLocationService.state != MockLocationService.State.OFF) {
                    transfer.preview = null;
                    message(R.string.configuration_off);
                    return;
                }
                FlexibleRoads.resetForImport();
                transfer.start(getApplicationContext(), RESTORE, null);
            });
            dialog = builder.show();
        }
    }

    private static final class Transfer {
        private static final java.util.concurrent.ExecutorService IO = Executors.newSingleThreadExecutor();
        private final Handler main = new Handler(Looper.getMainLooper());
        Runnable changed;
        ConfigurationBackup preview;
        int busy, message;

        void start(Context context, int request, Uri uri) {
            ConfigurationBackup approved = preview;
            preview = null;
            busy = request == EXPORT ? R.string.configuration_writing : request == IMPORT
                    ? R.string.configuration_reading : R.string.configuration_restoring;
            if (changed != null) changed.run();
            IO.execute(() -> {
                var resolver = context.getContentResolver();
                try {
                    if (request == EXPORT) {
                        var file = ConfigurationBackup.capture(context);
                        try (var out = resolver.openOutputStream(uri, "wt")) {
                            if (out == null) throw new IOException();
                            file.write(out);
                        }
                        complete(R.string.configuration_exported, null);
                    } else if (request == IMPORT) {
                        ConfigurationBackup file;
                        try (var in = resolver.openInputStream(uri)) {
                            if (in == null) throw new IOException();
                            file = ConfigurationBackup.read(in);
                        }
                        complete(0, file);
                    } else {
                        complete(approved.replace(context) ? R.string.configuration_imported
                                : R.string.configuration_import_error, null);
                    }
                } catch (ConfigurationBackup.UnsupportedVersion error) {
                    complete(R.string.configuration_version, null);
                } catch (ConfigurationBackup.TooLarge error) {
                    complete(R.string.configuration_large, null);
                } catch (IOException | JSONException | RuntimeException error) {
                    boolean invalid = error instanceof JSONException || error instanceof IllegalArgumentException
                            || error instanceof MalformedJsonException || error instanceof java.time.DateTimeException
                            || error instanceof CharacterCodingException || error instanceof java.io.EOFException;
                    complete(request == EXPORT ? R.string.configuration_write_error
                            : request == RESTORE ? R.string.configuration_import_error
                            : invalid ? R.string.configuration_invalid : R.string.configuration_read_error, null);
                }
            });
        }

        private void complete(int result, ConfigurationBackup file) {
            main.post(() -> {
                busy = 0;
                message = result;
                preview = file;
                if (changed != null) changed.run();
            });
        }
    }
}
