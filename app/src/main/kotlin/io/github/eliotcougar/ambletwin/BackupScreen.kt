package io.github.eliotcougar.ambletwin

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.time.*
import java.util.Date
import kotlinx.coroutines.*

private enum class Transfer(val label: Int, val failure: Int) {
    EXPORT(R.string.configuration_writing, R.string.configuration_write_error),
    READ(R.string.configuration_reading, R.string.configuration_read_error),
    RESTORE(R.string.configuration_restoring, R.string.configuration_import_error),
}

private fun AppModel.transfer(operation: Transfer, uri: Uri? = null) {
    if (importing) return
    if (operation == Transfer.RESTORE) {
        if (MockLocationService.state != MockLocationService.State.OFF) {
            message = app.getString(R.string.configuration_off)
            return
        }
        FlexibleRoads.resetForImport()
    }
    importing = true
    activityLabel = operation.label
    val resolver = app.contentResolver
    viewModelScope.launch {
        val result =
            try {
                withContext(Dispatchers.IO) {
                    when (operation) {
                        Transfer.EXPORT -> {
                            val snapshot = ConfigurationBackup.capture(app)
                            resolver
                                .openOutputStream(requireNotNull(uri), "wt")
                                ?.use(snapshot::write) ?: throw IOException()
                            R.string.configuration_exported
                        }
                        Transfer.READ -> {
                            val file =
                                resolver.openInputStream(requireNotNull(uri))?.use {
                                    ConfigurationBackup.read(it)
                                } ?: throw IOException()
                            withContext(Dispatchers.Main.immediate) { preview = file }
                            0
                        }
                        Transfer.RESTORE ->
                            if (requireNotNull(preview).replace(app))
                                R.string.configuration_imported
                            else operation.failure
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ConfigurationBackup.TooLarge) {
                R.string.configuration_large
            } catch (_: ConfigurationBackup.UnsupportedVersion) {
                R.string.configuration_version
            } catch (e: Exception) {
                if (
                    operation == Transfer.READ &&
                        (e is org.json.JSONException ||
                            e is IllegalArgumentException ||
                            e is DateTimeException ||
                            e is java.nio.charset.CharacterCodingException ||
                            e is android.util.MalformedJsonException ||
                            e is java.io.EOFException)
                )
                    R.string.configuration_invalid
                else operation.failure
            } finally {
                importing = false
                if (operation == Transfer.RESTORE) {
                    preview = null
                    camera = null
                    centerRequest++
                    changed(false)
                }
            }
        if (result != 0) message = app.getString(result)
    }
}

@Composable
fun BackupScreen(model: AppModel, playback: Playback) {
    val context = LocalContext.current
    val pickerError = stringResource(R.string.configuration_picker_error)
    val export =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) {
            it?.let { model.transfer(Transfer.EXPORT, it) }
        }
    val open =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            it?.let { model.transfer(Transfer.READ, it) }
        }
    fun picker(action: () -> Unit) {
        try {
            action()
        } catch (_: ActivityNotFoundException) {
            model.message = pickerError
        }
    }
    val off = playback.state == MockLocationService.State.OFF
    Page(stringResource(R.string.configuration), { if (!model.importing) model.back() }) {
        Form {
            if (model.importing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Heading(stringResource(model.activityLabel))
            }
            Panel {
                Heading(stringResource(R.string.configuration_here))
                Detail(
                    stringResource(
                        R.string.configuration_summary,
                        model.locations.size,
                        ScheduleStore.entries(context).size,
                        FlexibleStore.visits(context).size,
                    )
                )
            }
            Panel {
                Heading(stringResource(R.string.configuration_save))
                Detail(stringResource(R.string.configuration_save_detail))
                Detail(stringResource(R.string.configuration_privacy), color = Amber)
                Button(
                    { picker { export.launch("Ambletwin-${LocalDate.now()}.json") } },
                    Modifier.fillMaxWidth(),
                    enabled = !model.importing,
                ) {
                    Text(stringResource(R.string.configuration_export))
                }
            }
            Panel {
                Heading(stringResource(R.string.configuration_restore))
                Detail(stringResource(R.string.configuration_restore_detail))
                if (!off) Detail(stringResource(R.string.configuration_off), color = Amber)
                OutlinedButton(
                    { picker { open.launch(arrayOf("*/*")) } },
                    Modifier.fillMaxWidth(),
                    enabled = off && !model.importing,
                ) {
                    Text(stringResource(R.string.configuration_import))
                }
            }
        }
    }
    if (!model.importing)
        model.preview?.let { file ->
            val description =
                stringResource(
                    R.string.configuration_details,
                    java.text.DateFormat.getDateTimeInstance().format(Date(file.created)),
                    stringResource(
                        R.string.configuration_summary,
                        file.locations,
                        file.intervals,
                        file.visits,
                    ),
                    file.drives,
                    file.changes,
                    file.home ?: stringResource(R.string.configuration_no_home),
                )
            Confirm(
                stringResource(R.string.configuration_preview),
                description,
                stringResource(R.string.configuration_replace),
                { model.preview = null },
            ) {
                model.transfer(Transfer.RESTORE)
            }
        }
}
