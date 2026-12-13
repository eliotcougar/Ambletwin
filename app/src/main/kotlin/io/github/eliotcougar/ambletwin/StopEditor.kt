package io.github.eliotcougar.ambletwin

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.*
import java.util.UUID
import kotlinx.coroutines.*

private enum class Picker {
    DESTINATION,
    HOME,
    AFTER,
    START,
    END,
    DELETE,
}

private enum class After(val label: Int) {
    STAY(R.string.flex_after_continue),
    HOME(R.string.flex_after_home_named),
    PLACE(R.string.flex_after_place),
}

@Composable
fun StopEditor(model: AppModel, page: Screen.Stop, roads: Progress) {
    val context = LocalContext.current
    val once = page.day != null
    val id = rememberSaveable { page.id ?: UUID.randomUUID().toString() }
    val opened = rememberSaveable { System.currentTimeMillis() }
    val exception = remember(page) { page.day?.let { DayChanges.load(context).get(it, id) } }
    val oldVisit =
        remember(page) {
            exception?.visit ?: FlexibleStore.visits(context).firstOrNull { it.id == id }
        }
    val oldFixed =
        remember(page) {
            exception?.fixed ?: ScheduleStore.entries(context).firstOrNull { it.id == id }
        }
    val flexible = page.flexible
    val members = model.locations
    val homes = remember(members) { members.values.filter(FlexibleStore::isHome) }
    val baseHome = remember(page, model.revision) { FlexibleStore.home(context) }
    var home by rememberSaveable { mutableStateOf(baseHome) }
    var destination by rememberSaveable {
        mutableStateOf(page.destination ?: oldVisit?.location ?: oldFixed?.locationId)
    }
    var afterId by rememberSaveable { mutableStateOf(oldVisit?.afterLocation) }
    var after by rememberSaveable {
        mutableStateOf(
            when {
                oldVisit?.returnHome == true -> After.HOME
                oldVisit?.afterLocation != null -> After.PLACE
                else -> After.STAY
            }
        )
    }
    var start by rememberSaveable {
        mutableIntStateOf(oldVisit?.earliest ?: oldFixed?.startMinute ?: if (flexible) 720 else 540)
    }
    var end by rememberSaveable {
        mutableIntStateOf(oldVisit?.latest ?: oldFixed?.endMinute ?: if (flexible) 780 else 1020)
    }
    var ranged by rememberSaveable { mutableStateOf(start != end) }
    var minimum by rememberSaveable { mutableStateOf((oldVisit?.minimum ?: 30).toString()) }
    var maximum by rememberSaveable { mutableStateOf((oldVisit?.maximum ?: 40).toString()) }
    var vary by rememberSaveable { mutableStateOf(minimum != maximum) }
    var probability by rememberSaveable {
        mutableIntStateOf(if (once) 100 else oldVisit?.chance ?: 100)
    }
    var priority by rememberSaveable { mutableIntStateOf(oldVisit?.priority ?: 1) }
    var extra by rememberSaveable { mutableIntStateOf(oldVisit?.groupStops?.chance ?: 0) }
    var limit by rememberSaveable { mutableIntStateOf(oldVisit?.groupStops?.limit ?: 2) }
    val baseDays = oldVisit?.days ?: oldFixed?.days ?: ScheduleDays.DAILY
    var repeat by rememberSaveable { mutableStateOf(baseDays.kind) }
    var mask by rememberSaveable { mutableIntStateOf(baseDays.mask) }
    var picker by rememberSaveable { mutableStateOf<Picker?>(null) }
    val days =
        if (repeat == ScheduleDays.Kind.SPECIFIC && mask == 0) null
        else ScheduleDays(repeat, if (repeat == ScheduleDays.Kind.SPECIFIC) mask else 0)
    val dest = members[destination]
    val group = dest?.group
    val anchor = dest?.members(members)?.firstOrNull()?.target?.center
    val zone by
        key(anchor) {
            produceState<ZoneId?>(
                if (oldFixed?.locationId == destination) oldFixed?.zone else null,
                anchor,
            ) {
                if (anchor != null && value == null)
                    value = withContext(Dispatchers.IO) { context.zoneFor(anchor) }
            }
        }
    val min = minimum.toIntOrNull() ?: 0
    val max = if (vary) maximum.toIntOrNull() ?: 0 else min
    val stayValid =
        min in 1..FlexibleStore.MAX_STAY_MINUTES && max in min..FlexibleStore.MAX_STAY_MINUTES
    val multiple = group != null && extra > 0
    val fixed =
        if (!flexible && dest != null && days != null && zone != null && start != end)
            Fixed(id, dest.id, start, end, requireNotNull(zone), days)
        else null
    val visit =
        if (
            flexible &&
                dest != null &&
                anchor != null &&
                days != null &&
                stayValid &&
                (after != After.PLACE || members[afterId] != null)
        )
            Visit(
                id,
                dest.id,
                start,
                if (ranged) end else start,
                min,
                max,
                days,
                after == After.HOME,
                oldVisit?.savedAt ?: 0,
                afterId.takeIf { after == After.PLACE },
                probability,
                priority,
                if (group == null) FlexibleStore.GroupStops.SINGLE
                else FlexibleStore.GroupStops(extra, limit),
            )
        else null
    val valid = fixed != null || (visit != null && FlexibleStore.isHome(members[home]))
    val title =
        page.day?.let { stringResource(R.string.only_date, it.display()) }
            ?: stringResource(
                when {
                    flexible ->
                        if (page.id == null) R.string.flex_new_visit else R.string.flex_edit_visit
                    page.id == null -> R.string.schedule_add_fixed
                    else -> R.string.schedule_edit
                }
            )
    fun save() {
        val updated =
            visit?.let {
                if (once || it != oldVisit) it.copy(savedAt = System.currentTimeMillis()) else it
            }
        if (page.day != null) {
            if (!model.changeDate(Occurrence(id, page.day), DayChanges.Change(fixed, updated)))
                return
        } else {
            if (updated != null) FlexibleStore.save(context, updated, requireNotNull(home))
            else ScheduleStore.save(context, requireNotNull(fixed))
            model.changed(model.scheduled)
        }
        model.back()
    }
    Page(
        title,
        model::back,
        actions = {
            TextButton({ save() }, enabled = valid) { Text(stringResource(R.string.save_location)) }
        },
    ) {
        Form {
            Panel {
                Choice(
                    dest?.name() ?: stringResource(R.string.flex_destination),
                    when {
                        anchor == null && dest != null -> stringResource(R.string.flex_visit_empty)
                        group != null ->
                            if (flexible) stringResource(R.string.flex_group_random)
                            else stringResource(R.string.schedule_group_zone, zone?.id.orEmpty())
                        dest != null ->
                            zone?.id ?: stringResource(R.string.schedule_zone_unavailable)
                        else -> stringResource(R.string.flex_local_time)
                    },
                    Icons.Default.LocationOn,
                ) {
                    picker = Picker.DESTINATION
                }
                if (flexible) {
                    if (homes.isEmpty()) {
                        Detail(stringResource(R.string.flex_home_empty), color = Amber)
                        TextButton({ model.push(Screen.Library) }) {
                            Text(stringResource(R.string.location_library))
                        }
                    } else {
                        HorizontalDivider()
                        Choice(
                            members[home]?.let {
                                if (it.name().equals("Home", true)) it.name()
                                else stringResource(R.string.flex_home_name, it.name())
                            } ?: stringResource(R.string.flex_choose_home),
                            if (home == null) stringResource(R.string.flex_home_needed_short)
                            else null,
                            Icons.Default.Home,
                        ) {
                            if (!once) picker = Picker.HOME
                        }
                    }
                }
            }
            Panel {
                if (flexible) {
                    Heading(
                        stringResource(
                            if (multiple) R.string.group_trip_arrival else R.string.flex_arrival
                        )
                    )
                    SwitchModes(R.string.flex_arrival_at, R.string.flex_arrival_between, ranged) {
                        ranged = it
                    }
                } else Heading(stringResource(R.string.schedule_add_fixed))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ picker = Picker.START }, Modifier.weight(1f)) {
                        Text(
                            stringResource(
                                if (!flexible) R.string.schedule_start_time
                                else if (ranged) R.string.flex_from_time
                                else R.string.flex_exact_arrival,
                                context.clock(start),
                            )
                        )
                    }
                    if (!flexible || ranged)
                        OutlinedButton({ picker = Picker.END }, Modifier.weight(1f)) {
                            Text(
                                stringResource(
                                    if (flexible) R.string.flex_until_time
                                    else R.string.schedule_end_time,
                                    context.clock(end),
                                )
                            )
                        }
                }
                if (end < start && (!flexible || ranged))
                    Detail(stringResource(R.string.overnight_hint))
                if (end == start && !flexible)
                    Detail(stringResource(R.string.schedule_equal_times), color = Amber)
                if (flexible) {
                    Heading(
                        stringResource(
                            if (multiple) R.string.group_trip_stay else R.string.flex_stay_for
                        )
                    )
                    SwitchModes(R.string.flex_duration_fixed, R.string.flex_duration_range, vary) {
                        vary = it
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField(
                            stringResource(
                                if (vary) R.string.flex_minimum else R.string.flex_duration_minutes
                            ),
                            minimum,
                            { minimum = it },
                            Modifier.weight(1f),
                        )
                        if (vary)
                            NumberField(
                                stringResource(R.string.flex_maximum),
                                maximum,
                                { maximum = it },
                                Modifier.weight(1f),
                            )
                    }
                    if (!stayValid)
                        Detail(stringResource(R.string.flex_invalid_stay), color = Amber)
                } else if (
                    oldFixed != null &&
                        remember(id) {
                            ScheduleStore.loadFixedPlan(context).drives().keys.any { it.from == id }
                        }
                ) {
                    Detail(stringResource(R.string.schedule_drive_end_help))
                }
            }
            if (!once)
                Panel {
                    Heading(stringResource(R.string.schedule_repeat))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(ScheduleDays.DAILY, ScheduleDays.WORKDAYS, ScheduleDays.WEEKENDS)
                            .forEach { option ->
                                FilterChip(
                                    days == option,
                                    {
                                        repeat = option.kind
                                        mask = option.mask
                                    },
                                    label = { Text(context.daysText(option)) },
                                )
                            }
                    }
                    DayPicker(days?.effectiveMask(ScheduleStore.workdays(context)) ?: 0) {
                        repeat = ScheduleDays.Kind.SPECIFIC
                        mask = it
                    }
                    TextButton({
                        repeat = ScheduleDays.Kind.SPECIFIC
                        mask = 0
                    }) {
                        Text(stringResource(R.string.schedule_clear_days))
                    }
                    if (days == null)
                        Detail(stringResource(R.string.schedule_days_required), color = Amber)
                }
            if (flexible) {
                if (group != null)
                    Panel {
                        Heading(stringResource(R.string.group_trip_title))
                        if (group.ids.size < 2) Detail(stringResource(R.string.group_trip_single))
                        else {
                            Detail(stringResource(R.string.group_trip_help))
                            Percent(stringResource(R.string.group_trip_chance, extra), extra) {
                                extra = it
                            }
                            if (extra > 0) {
                                val fewerStops = stringResource(R.string.group_trip_fewer)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        { limit-- },
                                        modifier =
                                            Modifier.semantics { contentDescription = fewerStops },
                                        enabled = limit > 2,
                                    ) {
                                        Text("−", fontSize = 24.sp)
                                    }
                                    Text(
                                        stringResource(R.string.group_trip_limit, limit),
                                        Modifier.weight(1f),
                                    )
                                    Action(
                                        Icons.Default.Add,
                                        stringResource(R.string.group_trip_more),
                                        limit < group.ids.size,
                                    ) {
                                        limit++
                                    }
                                }
                                Detail(stringResource(R.string.group_trip_limit_help))
                            }
                        }
                    }
                Panel {
                    Heading(
                        stringResource(
                            if (multiple) R.string.group_trip_after else R.string.flex_after
                        )
                    )
                    After.entries.forEach { option ->
                        val label =
                            when (option) {
                                After.STAY -> stringResource(R.string.flex_after_continue)
                                After.HOME ->
                                    stringResource(
                                        R.string.flex_after_home_named,
                                        members[home]?.name() ?: "Home",
                                    )
                                After.PLACE ->
                                    members[afterId]?.let {
                                        stringResource(R.string.flex_after_place_named, it.name())
                                    } ?: stringResource(R.string.flex_after_place)
                            }
                        Choice(
                            label,
                            if (option == After.STAY) stringResource(R.string.flex_after_wait)
                            else null,
                            selected = after == option,
                        ) {
                            if (option == After.PLACE) picker = Picker.AFTER else after = option
                        }
                    }
                    if (after != After.STAY) Detail(stringResource(R.string.flex_after_depart))
                }
                Panel {
                    if (!once) {
                        Percent(stringResource(R.string.visit_chance, probability), probability) {
                            probability = it
                        }
                        Detail(stringResource(R.string.chance_help))
                    }
                    Heading("Priority")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(R.string.tier_low, R.string.tier_normal, R.string.tier_high)
                            .forEachIndexed { i, label ->
                                FilterChip(
                                    priority == i,
                                    { priority = i },
                                    label = { Text(stringResource(label)) },
                                )
                            }
                    }
                    Detail(stringResource(R.string.priority_help))
                }
            }
            NeighborPreview(
                model,
                fixed,
                visit?.let { if (it == oldVisit) it else it.copy(savedAt = opened) },
                home,
                page.day,
                zone,
                roads.revision,
            ) {
                end = it
                ranged = true
            }
            Button({ save() }, Modifier.fillMaxWidth(), enabled = valid) {
                Text(stringResource(R.string.save_location))
            }
            if (!once && page.id != null)
                TextButton({ picker = Picker.DELETE }, Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.delete_location),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
        }
    }
    when (val which = picker) {
        Picker.HOME,
        Picker.AFTER,
        Picker.DESTINATION ->
            ChooseLocation(
                stringResource(
                    when (which) {
                        Picker.HOME -> R.string.flex_choose_home
                        Picker.AFTER -> R.string.flex_choose_after
                        else -> R.string.flex_destination
                    }
                ),
                if (which == Picker.DESTINATION) members.values else homes,
                { picker = null },
            ) {
                when (which) {
                    Picker.HOME -> home = it.id
                    Picker.AFTER -> {
                        after = After.PLACE
                        afterId = it.id
                    }
                    else -> destination = it.id
                }
                picker = null
            }
        Picker.START,
        Picker.END ->
            TimeDialog(if (which == Picker.START) start else end, { picker = null }) { value ->
                if (which == Picker.START) start = value else end = value
                picker = null
            }
        Picker.DELETE ->
            Confirm(
                stringResource(if (flexible) R.string.flex_delete else R.string.schedule_delete),
                dest?.name().orEmpty(),
                stringResource(R.string.delete_location),
                { picker = null },
            ) {
                if (flexible) FlexibleStore.delete(context, id)
                else ScheduleStore.delete(context, id)
                model.changed(model.scheduled)
                model.back()
            }
        null -> Unit
    }
}

@Composable
private fun SwitchModes(first: Int, second: Int, on: Boolean, change: (Boolean) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(!on, { change(false) }, label = { Text(stringResource(first)) })
        FilterChip(on, { change(true) }, label = { Text(stringResource(second)) })
    }
}

@Composable
private fun Percent(title: String, number: Int, change: (Int) -> Unit) {
    Heading(title)
    IntegerSlider(number, 0..100, Modifier.semantics { contentDescription = title }, change)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(minutes: Int, dismiss: () -> Unit, save: (Int) -> Unit) {
    val state =
        rememberTimePickerState(
            minutes / 60,
            minutes % 60,
            android.text.format.DateFormat.is24HourFormat(LocalContext.current),
        )
    var typing by rememberSaveable { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(
        dismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.padding(12.dp).imePadding(),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (typing) TimeInput(state)
                else TimePicker(state, layoutType = TimePickerLayoutType.Vertical)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ typing = !typing }) { Text(if (typing) "Clock" else "Keyboard") }
                    TextButton(dismiss) { Text(stringResource(android.R.string.cancel)) }
                    Button({ save(state.hour * 60 + state.minute) }) {
                        Text(stringResource(android.R.string.ok))
                    }
                }
            }
        }
    }
}

private data class Preview(
    val neighbors: AdjacentStops.Neighbors,
    val problem: FlexibleSchedule.Problem?,
    val partial: Boolean,
)

@Composable
private fun NeighborPreview(
    model: AppModel,
    fixed: Fixed?,
    visit: Visit?,
    home: String?,
    day: LocalDate?,
    zone: ZoneId?,
    roads: Int,
    extend: (Int) -> Unit,
) {
    val context = LocalContext.current
    val ready = fixed != null || visit != null && home != null
    val result by
        produceState<Preview?>(null, fixed, visit, home, day, zone, roads, model.revision) {
            value = null
            if (!ready) return@produceState
            delay(280)
            value =
                runInterruptible(Dispatchers.Default) {
                    val plan = ScheduleStore.previewPlan(context, fixed, visit, home, day)
                    val now = Instant.now()
                    val focus =
                        if (fixed != null) {
                            val end =
                                fixed.endMinute +
                                    if (fixed.endMinute < fixed.startMinute) 1440 else 0
                            AdjacentStops.Focus(
                                fixed.id,
                                day,
                                fixed.zone,
                                fixed.startMinute,
                                end,
                                fixed.days,
                            )
                        } else {
                            requireNotNull(visit)
                            val end =
                                visit.latest +
                                    visit.minimum +
                                    if (visit.latest < visit.earliest) 1440 else 0
                            val local =
                                plan.flexible()?.visitZone(visit.location)
                                    ?: zone
                                    ?: plan.calendarZone(now)
                            AdjacentStops.Focus(
                                visit.id,
                                day,
                                local,
                                visit.earliest,
                                end,
                                visit.days,
                            )
                        }
                    val neighbors =
                        AdjacentStops.calculate(plan, focus, now, ScheduleStore.workdays(context))
                    val id = requireNotNull(focus.rule)
                    Preview(
                        neighbors,
                        plan.flexible()?.problem(neighbors.date, id),
                        plan.flexible()?.partialTrip(neighbors.date, id) == true,
                    )
                }
        }
    Panel {
        Heading(stringResource(R.string.schedule_adjacent_title))
        val preview = result
        if (preview == null)
            Detail(
                stringResource(
                    if (ready) R.string.schedule_adjacent_calculating
                    else R.string.schedule_adjacent_choose
                )
            )
        else {
            val stops = preview.neighbors
            Detail(
                stringResource(
                    if (stops.current == null) R.string.schedule_adjacent_unplanned
                    else R.string.schedule_adjacent_date,
                    stops.date.display(),
                )
            )
            @Composable
            fun stop(label: String, row: AdjacentStops.Stop) {
                HorizontalDivider()
                Text("$label · ${row.name}", fontWeight = FontWeight.Medium)
                Detail(
                    "${context.timeAt(row.from,row.zone,true)} – ${context.timeAt(row.to,row.zone,row.from.atZone(row.zone).toLocalDate()!=row.to.atZone(row.zone).toLocalDate())} · ${row.zone.id}"
                )
                if (row.inboundMillis > 0)
                    Detail(
                        stringResource(
                            R.string.group_trip_drive,
                            (row.inboundMillis + 59999) / 60000,
                        )
                    )
                val rule = row.rule
                if (rule != null) {
                    val visitRule =
                        remember(rule, row.day, model.revision) {
                            DayChanges.load(context).get(row.day, rule)?.visit
                                ?: FlexibleStore.visits(context).firstOrNull { it.id == rule }
                        }
                    if (visitRule != null)
                        Detail(
                            context.visitSummary(
                                if (visitRule.id == visit?.id) visit else visitRule
                            )
                        )
                }
            }
            stops.previous?.let { stop("Previous", it) }
                ?: Detail(stringResource(R.string.schedule_adjacent_no_previous))
            if (stops.trip.isEmpty()) stops.current?.let { stop("This stop", it) }
            else stops.trip.forEachIndexed { i, row -> stop("Stop ${i+1}", row) }
            stops.next?.let { stop("Next", it) }
                ?: Detail(stringResource(R.string.schedule_adjacent_no_next))
            if (preview.partial) Detail(stringResource(R.string.group_trip_pending), color = Amber)
            val problem = preview.problem
            if (stops.current == null && problem != null) {
                Detail(context.describe(problem), color = Amber)
                if (visit != null && problem.reason == FlexibleSchedule.Reason.LATE) {
                    val extra = (problem.ready + problem.travel - problem.latest + 59999) / 60000
                    if (extra > 0 && (visit.latest - visit.earliest).mod(1440) + extra < 1440) {
                        val proposed = (visit.latest + extra).mod(1440)
                        val text = context.clock(proposed)
                        TextButton({ extend(proposed) }) {
                            Text(
                                stringResource(
                                    R.string.extend_arrival,
                                    if (proposed < visit.earliest)
                                        stringResource(R.string.arrival_tomorrow, text)
                                    else text,
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}
