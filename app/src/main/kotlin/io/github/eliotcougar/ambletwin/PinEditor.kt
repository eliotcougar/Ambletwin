package io.github.eliotcougar.ambletwin

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.*
import kotlinx.coroutines.*

/** Drafts never write the selected location or alter the live service until Save. */
class PinDraft(page: Screen.Pin) {
    var start by mutableStateOf(page.initial?.route?.origin ?: page.initial?.center)
    var end by mutableStateOf(page.initial?.route?.destination)
    var route by mutableStateOf(page.initial?.route)
    var pickingEnd by mutableStateOf(false)
    var name by mutableStateOf(page.initial?.center?.label.orEmpty())
    var radius by mutableStateOf(page.type == PlaceType.RADIUS)
    var meters by
        mutableStateOf(
            (page.initial?.radiusMeters?.takeIf { it > 0 } ?: LocationLibrary.DEFAULT_RADIUS_METERS)
                .toString()
        )
    var details by mutableStateOf(page.initial != null && page.type != PlaceType.ROUTE)
    var focus by mutableStateOf<Place?>(null)
    val distance: Int?
        get() =
            if (radius) meters.toIntOrNull()?.takeIf { it in 1..MockTarget.MAX_RADIUS_METERS }
            else 0
}

@Composable
fun PinEditor(model: AppModel, page: Screen.Pin) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = remember(page) { model.draft ?: PinDraft(page).also { model.draft = it } }
    val road = page.type == PlaceType.ROUTE
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    fun generate() {
        val from = draft.start ?: return
        val to = draft.end ?: return
        busy = true
        error = 0
        scope.launch {
            try {
                draft.route = runInterruptible(Dispatchers.IO) { RoadRouter.generate(from, to) }
                if (draft.route == null) error = R.string.route_not_found
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = R.string.route_failed
            } finally {
                busy = false
            }
        }
    }
    fun save() {
        val point = if (road) draft.route?.first else draft.start
        val center = point?.copy(label = draft.name.trim()) ?: return
        val pin = MockTarget(center, draft.distance ?: return, draft.route)
        busy = true
        scope.launch {
            try {
                val required =
                    page.id != null &&
                        (ScheduleStore.entries(context).any { it.locationId == page.id } ||
                            DayChanges.load(context).edits.values.any {
                                it.fixed?.locationId == page.id
                            })
                val zone =
                    if (required) withContext(Dispatchers.IO) { context.zoneFor(center) } else null
                if (required && zone == null) {
                    error = R.string.schedule_zone_unavailable
                    return@launch
                }
                LocationLibrary.save(context, page.id, pin, page.select, zone)
                model.changed(if (model.scheduled) page.id != null else page.select)
                if (page.select) model.centerRequest++
                model.back()
            } finally {
                busy = false
            }
        }
    }
    val title =
        stringResource(
            when {
                road -> if (page.id == null) R.string.route_new else R.string.route_edit
                page.id != null -> R.string.edit_location
                page.select -> R.string.save_location_title
                draft.radius -> R.string.location_new_radius
                else -> R.string.location_new_point
            }
        )
    val pin = draft.start?.let { MockTarget(it, draft.distance ?: 0) }
    MapCanvas(
        model,
        pin,
        pick = { place ->
            if (!busy) {
                error = 0
                draft.route = null
                draft.focus = place
                if (road && draft.pickingEnd) draft.end = place
                else {
                    draft.start = place
                    if (draft.name.isBlank()) draft.name = place.label
                    if (road && draft.end == null) draft.pickingEnd = true
                }
            }
        },
        top = { picker ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Action(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    stringResource(android.R.string.cancel),
                    tap = model::back,
                )
                Heading(title)
            }
            LaunchedEffect(picker, pin, draft.route, draft.end, draft.focus) {
                picker.setDisplayedLocationId(page.id)
                if (road) picker.previewRoute(draft.start, draft.end, draft.route, draft.focus)
                else picker.select(pin, true)
            }
        },
        bottom = {
            if (road) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        !draft.pickingEnd,
                        { draft.pickingEnd = false },
                        label = { Text("A  ·  " + stringResource(R.string.route_start)) },
                    )
                    FilterChip(
                        draft.pickingEnd,
                        { draft.pickingEnd = true },
                        label = { Text("B  ·  " + stringResource(R.string.route_end)) },
                    )
                }
                val same = draft.start?.sameCoordinates(draft.end) == true
                Detail(
                    when {
                        busy -> stringResource(R.string.route_generating)
                        error != 0 -> stringResource(error)
                        draft.start == null -> stringResource(R.string.route_pick_start)
                        draft.end == null -> stringResource(R.string.route_pick_end)
                        same -> stringResource(R.string.route_distinct_endpoints)
                        else -> draft.route?.description() ?: stringResource(R.string.route_ready)
                    }
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button(
                    { if (draft.route == null) generate() else draft.details = true },
                    Modifier.fillMaxWidth(),
                    enabled = !busy && !same && draft.start != null && draft.end != null,
                ) {
                    Text(
                        stringResource(
                            if (draft.route == null) R.string.route_generate
                            else R.string.route_save
                        )
                    )
                }
            } else {
                Detail(
                    stringResource(
                        if (page.id != null) R.string.position_help
                        else if (draft.radius) R.string.position_choose_radius
                        else R.string.position_choose_point
                    )
                )
                draft.start?.let { Heading(it.coordinates()) }
                Button(
                    {
                        if (page.id != null && draft.name.isNotBlank() && draft.distance != null)
                            save()
                        else draft.details = true
                    },
                    Modifier.fillMaxWidth(),
                    enabled = !busy && draft.start != null,
                ) {
                    Text(
                        stringResource(
                            if (page.id != null) R.string.position_save
                            else R.string.position_continue
                        )
                    )
                }
                if (error != 0) Detail(stringResource(error), color = Amber)
            }
        },
    )
    if (draft.details) {
        val dismiss = { if (page.initial != null && !road) model.back() else draft.details = false }
        Sheet(title, dismiss) {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    draft.name,
                    { draft.name = it.take(1024) },
                    label = { Text(stringResource(R.string.location_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!road) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            !draft.radius,
                            { draft.radius = false },
                            label = { Text(stringResource(R.string.location_point)) },
                        )
                        FilterChip(
                            draft.radius,
                            { draft.radius = true },
                            label = { Text(stringResource(R.string.location_radius)) },
                        )
                    }
                    if (draft.radius) {
                        NumberField(
                            stringResource(R.string.radius_meters),
                            draft.meters,
                            { draft.meters = it },
                            Modifier.fillMaxWidth(),
                            draft.distance == null,
                        )
                        if (draft.distance == null)
                            Detail(
                                stringResource(
                                    R.string.radius_invalid,
                                    MockTarget.MAX_RADIUS_METERS.toString(),
                                ),
                                color = Amber,
                            )
                    }
                    OutlinedButton({ draft.details = false }, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.library_move_on_map))
                    }
                }
                if (error != 0) Detail(stringResource(error), color = Amber)
                Button(
                    { save() },
                    Modifier.fillMaxWidth(),
                    enabled = !busy && draft.name.isNotBlank() && draft.distance != null,
                ) {
                    Text(stringResource(R.string.save_location))
                }
            }
        }
    }
}
