package io.github.eliotcougar.ambletwin

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.*
import kotlinx.coroutines.*

private val PlaceType.symbol: ImageVector
    get() =
        when (this) {
            PlaceType.GROUP -> Icons.AutoMirrored.Filled.List
            PlaceType.ROUTE -> Icons.Default.PlayArrow
            PlaceType.RADIUS -> Icons.Default.Place
            PlaceType.POINT -> Icons.Default.LocationOn
        }

fun AppModel.edit(item: SavedPlace) {
    push(
        if (item.group != null) Screen.Group(item.id)
        else Screen.Pin(item.type, item.id, item.target, selection == item.id)
    )
}

@Composable
private fun SavedPlace.description(): String =
    when {
        group != null ->
            pluralStringResource(R.plurals.group_members, group.ids.size, group.ids.size)
        concrete.route != null -> "Route · ${requireNotNull(concrete.route).description()}"
        concrete.isRadius() -> "Radius · ${concrete.radiusMeters} m"
        else -> "Point · ${concrete.center.coordinates()}"
    }

private fun List<SavedPlace>.matching(query: String) =
    filter { it.name().contains(query.trim(), ignoreCase = true) }
        .sortedBy { it.name().lowercase() }

@Composable
fun LibraryScreen(model: AppModel) {
    val resources = LocalResources.current
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf<PlaceType?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val state = rememberLazyListState()
    val places =
        remember(model.locations, query, type) {
            model.locations.values.filter { type == null || it.type == type }.matching(query)
        }
    val labels =
        listOf(
            R.string.library_all_types,
            R.string.library_points,
            R.string.library_radii,
            R.string.library_routes,
            R.string.library_groups,
        )
    val scope = rememberCoroutineScope()
    Page(
        stringResource(R.string.location_library),
        model::back,
        actions = {
            MenuButton(
                stringResource(R.string.library_add),
                options =
                    buildList {
                        if (model.manual != null && model.selection == null && !model.scheduled)
                            add(
                                resources.getString(R.string.save_current_pin) to
                                    {
                                        model.push(
                                            Screen.Pin(
                                                PlaceType.POINT,
                                                initial = model.manual,
                                                select = true,
                                            )
                                        )
                                    }
                            )
                        add(
                            resources.getString(R.string.location_new_point) to
                                {
                                    model.push(Screen.Pin(PlaceType.POINT))
                                }
                        )
                        add(
                            resources.getString(R.string.location_new_radius) to
                                {
                                    model.push(Screen.Pin(PlaceType.RADIUS))
                                }
                        )
                        add(
                            resources.getString(R.string.route_new) to
                                {
                                    model.push(Screen.Pin(PlaceType.ROUTE))
                                }
                        )
                        add(
                            resources.getString(R.string.group_new) to
                                {
                                    if (model.locations.values.none { it.group == null })
                                        model.message =
                                            resources.getString(R.string.group_save_members_first)
                                    else model.push(Screen.Group(null))
                                }
                        )
                    },
            )
        },
    ) {
        FilterField(query) {
            query = it
            scope.launch { state.scrollToItem(0) }
        }
        Row(
            Modifier.fillMaxWidth()
                .semantics {
                    contentDescription = resources.getString(R.string.library_filter_types)
                }
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            labels.forEachIndexed { index, label ->
                val choice = PlaceType.entries.getOrNull(index - 1)
                FilterChip(
                    type == choice,
                    {
                        type = choice
                        scope.launch { state.scrollToItem(0) }
                    },
                    label = { Text(stringResource(label)) },
                )
            }
        }
        if (places.isEmpty())
            Detail(
                stringResource(
                    if (model.locations.isEmpty()) R.string.library_empty
                    else R.string.library_no_matches
                ),
                Modifier.padding(20.dp),
            )
        ScrollList(Modifier.weight(1f), state) {
            items(places, key = { it.id }) { item ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (item.id == model.selection) Mint else Color.White,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f).padding(6.dp)) {
                            Choice(
                                item.name(),
                                item.description(),
                                item.type.symbol,
                                model.selection == item.id,
                            ) {
                                model.choose(item)
                            }
                        }
                        Action(
                            Icons.Default.Edit,
                            stringResource(R.string.edit_named_location, item.name()),
                        ) {
                            model.edit(item)
                        }
                        MenuButton(
                            item.name(),
                            Icons.Default.MoreVert,
                            listOf(
                                resources.getString(R.string.marker_use) to { model.choose(item) },
                                resources.getString(R.string.marker_add_visit) to
                                    {
                                        model.push(Screen.Stop(true, destination = item.id))
                                    },
                                resources.getString(R.string.schedule_add_fixed) to
                                    {
                                        model.push(Screen.Stop(false, destination = item.id))
                                    },
                                resources.getString(R.string.delete_location) to
                                    {
                                        removing = item.id
                                    },
                            ),
                        )
                    }
                }
            }
        }
    }
    model.locations[removing]?.let { Removal(model, it) { removing = null } }
}

@Composable
private fun FilterField(value: String, update: (String) -> Unit) {
    OutlinedTextField(
        value,
        update,
        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        placeholder = { Text(stringResource(R.string.library_search)) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = {
            if (value.isNotEmpty())
                Action(Icons.Default.Close, stringResource(R.string.clear_search)) { update("") }
        },
        shape = RoundedCornerShape(16.dp),
    )
}

@Composable
fun ChooseLocation(
    title: String,
    places: Collection<SavedPlace>,
    dismiss: () -> Unit,
    choose: (SavedPlace) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    Sheet(title, dismiss) {
        FilterField(query) { query = it }
        val options = remember(places, query) { places.toList().matching(query) }
        if (options.isEmpty())
            Detail(stringResource(R.string.library_no_matches), Modifier.padding(16.dp))
        ScrollList(Modifier.heightIn(max = 440.dp)) {
            items(options, key = { it.id }) { item ->
                Choice(item.name(), item.description(), item.type.symbol) { choose(item) }
            }
        }
    }
}

@Composable
fun MarkerActions(model: AppModel, ids: List<String>, close: () -> Unit) {
    val matches = ids.mapNotNull { model.locations[it] }
    var item by remember(ids) { mutableStateOf(matches.singleOrNull()) }
    val place = item
    if (place == null)
        ChooseLocation(stringResource(R.string.marker_choose), matches, close) { item = it }
    else
        Sheet(place.name(), close) {
            Detail(place.description())
            Choice(stringResource(R.string.marker_use), icon = Icons.Default.LocationOn) {
                close()
                model.choose(place)
            }
            Choice(stringResource(R.string.edit_location_short), icon = Icons.Default.Edit) {
                close()
                model.edit(place)
            }
            Choice(stringResource(R.string.marker_add_visit), icon = Icons.Default.DateRange) {
                close()
                model.push(Screen.Stop(true, destination = place.id))
            }
        }
}

@Composable
fun GroupEditor(model: AppModel, page: Screen.Group) {
    val old = model.locations[page.id]?.group
    var name by rememberSaveable { mutableStateOf(old?.name.orEmpty()) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(old?.ids.orEmpty().toList()) }
    var weights by rememberSaveable { mutableStateOf(old?.weights.orEmpty().toMap()) }
    var avoid by rememberSaveable { mutableIntStateOf(old?.avoid ?: 0) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val places =
        remember(model.locations, query) {
            model.locations.values.filter { it.group == null }.matching(query)
        }
    Page(
        stringResource(if (old == null) R.string.group_new else R.string.group_edit),
        model::back,
        actions = {
            TextButton(
                {
                    model.saveGroup(
                        page.id,
                        LocationLibrary.Group(name.trim(), selected, weights, avoid),
                    )
                    model.back()
                },
                enabled = name.isNotBlank() && selected.isNotEmpty(),
            ) {
                Text(stringResource(R.string.save_location))
            }
        },
    ) {
        ScrollList(Modifier.weight(1f)) {
            item {
                Panel {
                    OutlinedTextField(
                        name,
                        { name = it },
                        label = { Text(stringResource(R.string.location_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Detail(
                        stringResource(R.string.group_choose_members) +
                            "  ·  ${selected.size} selected"
                    )
                    if (selected.isEmpty())
                        Detail(stringResource(R.string.group_member_required), color = Amber)
                    ToggleRow(stringResource(R.string.group_preferences), advanced) {
                        advanced = it
                    }
                    if (advanced) {
                        Detail(stringResource(R.string.weight_help))
                        Heading(
                            if (avoid == 0) stringResource(R.string.avoid_none)
                            else stringResource(R.string.avoid_count, avoid)
                        )
                        IntegerSlider(
                            avoid,
                            0..5,
                            Modifier.semantics { contentDescription = "Avoid recent members" },
                        ) {
                            avoid = it
                        }
                    }
                }
            }
            item { FilterField(query) { query = it } }
            items(places, key = { it.id }) { place ->
                val id = place.id
                val checked = id in selected
                Surface(shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(6.dp)) {
                        Choice(place.name(), place.description(), place.type.symbol, checked) {
                            selected = if (checked) selected - id else selected + id
                        }
                        if (advanced && checked) {
                            val weight = weights[id] ?: 1
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                Text("${weight}× ", fontWeight = FontWeight.Bold)
                                IntegerSlider(
                                    weight,
                                    1..10,
                                    Modifier.weight(1f).semantics {
                                        contentDescription = "Weight for ${place.name()}"
                                    },
                                ) {
                                    weights = weights + (id to it)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun AppModel.saveGroup(id: String?, group: LocationLibrary.Group) {
    LocationLibrary.saveGroup(app, id, group)
    changed(scheduled)
}

private data class Impact(
    val usage: List<String>,
    val replacements: List<SavedPlace>,
    val zoneNeeded: Boolean,
)

private fun AppModel.impact(item: SavedPlace): Impact {
    val id = item.id
    val usage = mutableListOf<String>()
    val removed = mutableSetOf(id)
    var site = id == FlexibleStore.home(app)
    var member = false
    var zone = false
    if (site) usage += app.getString(R.string.dependent_home)
    locations.values
        .filter { it.group?.ids?.contains(id) == true }
        .forEach {
            member = true
            usage += app.getString(R.string.dependent_group, it.name())
            if (it.members(locations).size == 1) removed += it.id
        }
    DayChanges.load(app).edits.forEach { (key, change) ->
        if (
            change.fixed?.locationId in removed ||
                change.visit?.location in removed ||
                change.visit?.afterLocation in removed
        ) {
            zone = zone || change.fixed?.locationId in removed
            site = site || change.visit?.afterLocation in removed
            usage += app.getString(R.string.day_dependency, key.day.display())
        }
    }
    val rules = ScheduleStore.entries(app).filter { it.locationId in removed }
    rules.forEach {
        zone = zone || it.locationId == id
        usage +=
            app.getString(
                R.string.dependent_fixed,
                "${locations[it.locationId]?.name()} · ${app.clock(it.startMinute)} – ${app.clock(it.endMinute)}",
            )
    }
    var drive = false
    ScheduleStore.loadFixedPlan(app).drives().forEach { (pair, d) ->
        val direct = d.route.entry.id == id
        if (direct || rules.any { it.id == pair.from || it.id == pair.to })
            usage += app.getString(R.string.dependent_drive, d.route.name())
        drive = drive || direct
    }
    FlexibleStore.visits(app).forEach {
        if (it.location in removed)
            usage +=
                app.getString(
                    R.string.dependent_visit,
                    "${locations[it.location]?.name()} · ${app.clock(it.earliest)}",
                )
        if (it.afterLocation == id) {
            site = true
            usage +=
                app.getString(R.string.dependent_after, locations[it.location]?.name().orEmpty())
        }
    }
    val route = item.target?.route
    val possible =
        locations.values.filter { entry ->
            entry.id !in removed &&
                entry.members(locations).isNotEmpty() &&
                (!member || entry.group == null) &&
                (!site || FlexibleStore.isHome(entry)) &&
                (!drive ||
                    (route != null &&
                        entry.target?.route?.let {
                            SchedulePlan.connects(it, route.origin, route.destination)
                        } == true))
        }
    return Impact(usage, possible, zone)
}

@Composable
private fun Removal(model: AppModel, entry: SavedPlace, dismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val impact = remember(entry) { model.impact(entry) }
    var replacing by remember { mutableStateOf(false) }
    var substitute by remember { mutableStateOf<SavedPlace?>(null) }
    val other = substitute
    fun remove(replacement: SavedPlace?) {
        scope.launch {
            val zone =
                if (impact.zoneNeeded && replacement != null) {
                    withContext(Dispatchers.IO) {
                        context.zoneFor(
                            replacement.members(model.locations).first().concrete.center
                        )
                    }
                        ?: run {
                            model.message = resources.getString(R.string.dependent_no_zone)
                            dismiss()
                            return@launch
                        }
                } else ZoneOffset.UTC
            LocationLibrary.remove(context, entry.id, replacement?.id, zone)
            model.changed()
            dismiss()
        }
    }
    when {
        other != null ->
            Confirm(
                stringResource(R.string.dependent_update),
                stringResource(R.string.dependent_confirm, entry.name(), other.name()),
                stringResource(R.string.dependent_update),
                dismiss,
            ) {
                remove(other)
            }
        replacing ->
            ChooseLocation(
                stringResource(R.string.dependent_replacement),
                impact.replacements,
                { replacing = false },
            ) {
                substitute = it
            }
        else ->
            Sheet(stringResource(R.string.delete_location_title), dismiss) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(
                            if (entry.group != null) R.string.group_delete_help
                            else R.string.delete_location_message,
                            entry.name(),
                        )
                    )
                    if (impact.usage.isNotEmpty()) {
                        Heading(stringResource(R.string.dependent_heading))
                        impact.usage.forEach { Detail("• $it") }
                        Detail(
                            stringResource(
                                if (entry.id == FlexibleStore.home(context))
                                    R.string.dependent_remove_body
                                else R.string.dependent_remove_regular
                            )
                        )
                        if (impact.replacements.isEmpty())
                            Detail(stringResource(R.string.dependent_no_match))
                        else
                            Button({ replacing = true }) {
                                Text(stringResource(R.string.dependent_replace))
                            }
                    }
                    TextButton({ remove(null) }) {
                        Text(
                            stringResource(
                                if (impact.usage.isEmpty()) R.string.delete_location
                                else R.string.dependent_remove
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
    }
}
