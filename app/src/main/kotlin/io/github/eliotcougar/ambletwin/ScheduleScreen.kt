package io.github.eliotcougar.ambletwin

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.*
import kotlinx.coroutines.*

private enum class ViewMode(val label: Int, val count: Int) {
    DAY(R.string.schedule_day_plan, 1),
    WEEK(R.string.schedule_week, 7),
    RULES(R.string.schedule_edit_stops, 0),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(model: AppModel, playback: Playback, roads: Progress) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(ViewMode.DAY) }
    var date by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var filter by rememberSaveable { mutableIntStateOf(-1) }
    var dialog by rememberSaveable { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<Occurrence?>(null) }
    var drive by remember { mutableStateOf<SchedulePlan.Drive?>(null) }
    val list = rememberLazyListState()
    val work = remember(model.revision) { ScheduleStore.workdays(context) }
    val filters =
        listOf(
            stringResource(R.string.schedule_all_days),
            stringResource(R.string.schedule_workdays),
            stringResource(R.string.schedule_weekends),
        ) + DayOfWeek.entries.map { it.short() }
    val mask =
        when (filter) {
            -1,
            0 -> ScheduleDays.ALL
            1 -> work
            2 -> ScheduleDays.ALL xor work
            else -> 1 shl (filter - 3)
        }
    val state by
        produceState<Itinerary?>(null, model.revision, roads.revision, tab, date, filter, owner) {
            val target = date
            val count = tab.count
            val locations = model.locations
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    value =
                        runInterruptible(Dispatchers.Default) {
                            context.itinerary(target, count, mask, locations)
                        }
                    delay(30000)
                }
            }
        }
    val plan = state
    val today = plan?.today ?: LocalDate.now()
    val first = date ?: today
    fun go(day: LocalDate?, view: ViewMode = tab) {
        date = day
        tab = view
        scope.launch { list.scrollToItem(0) }
    }
    fun add(flex: Boolean) {
        if (model.locations.isEmpty()) {
            model.message = resources.getString(R.string.schedule_empty_library)
            model.push(Screen.Library)
        } else model.push(Screen.Stop(flex))
    }
    Page(
        stringResource(R.string.schedule),
        model::back,
        actions = {
            MenuButton(
                stringResource(R.string.library_add),
                options =
                    listOf(
                        stringResource(R.string.schedule_add_visit) to { add(true) },
                        stringResource(R.string.schedule_add_fixed) to { add(false) },
                    ),
            )
            MenuButton(
                stringResource(R.string.schedule_actions),
                Icons.Default.MoreVert,
                buildList {
                    add(
                        resources.getString(R.string.flex_choose_home) to
                            {
                                dialog = R.string.flex_choose_home
                            }
                    )
                    add(
                        resources.getString(R.string.schedule_generate_drive) to
                            {
                                model.push(Screen.Drives)
                            }
                    )
                    if (tab != ViewMode.RULES)
                        add(
                            resources.getString(R.string.day_roll) to { dialog = R.string.day_roll }
                        )
                    add(
                        resources.getString(R.string.flex_roads_retry) to
                            {
                                FlexibleRoads.prepare(context, true)
                            }
                    )
                    if (model.scheduled)
                        add(
                            resources.getString(R.string.schedule_manual_mode) to
                                {
                                    model.mode(false)
                                }
                        )
                    add(
                        resources.getString(R.string.location_library) to
                            {
                                model.push(Screen.Library)
                            }
                    )
                },
            )
        },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Detail(
                    stringResource(
                        when {
                            !playback.active -> R.string.schedule_paused
                            model.scheduled -> R.string.schedule_playing
                            else -> R.string.schedule_manual_active
                        }
                    ),
                    color = Pine,
                )
                val home = remember(model.revision) { model.locations[FlexibleStore.home(context)] }
                Text(
                    home?.let {
                        if (it.name().equals("Home", true)) it.name()
                        else stringResource(R.string.flex_home_name, it.name())
                    } ?: stringResource(R.string.flex_choose_home),
                    Modifier.clickable { dialog = R.string.flex_choose_home }
                        .padding(vertical = 6.dp),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val active = playback.active && model.scheduled
            FilledTonalButton(
                onClick = {
                    if (active) MockLocationService.stop(context)
                    else if (model.mode(true) && !playback.active) model.startRequested = true
                },
                enabled = !playback.busy,
            ) {
                Text(
                    stringResource(
                        if (active) R.string.schedule_stop_playback
                        else R.string.schedule_start_playback
                    )
                )
            }
        }
        PrimaryTabRow(tab.ordinal, containerColor = Paper) {
            ViewMode.entries.forEach { view ->
                Tab(
                    tab == view,
                    { go(date, view) },
                    text = { Text(stringResource(view.label), maxLines = 1) },
                )
            }
        }
        if (tab == ViewMode.RULES) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                MenuButton(
                    stringResource(R.string.schedule_show_days, filters[filter.coerceAtLeast(0)]),
                    options =
                        filters.mapIndexed { i, name ->
                            name to
                                {
                                    filter = i
                                    scope.launch { list.scrollToItem(0) }
                                }
                        },
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Action(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    stringResource(R.string.schedule_previous_day),
                ) {
                    go(first.minusDays(tab.count.toLong()))
                }
                TextButton({ dialog = R.string.schedule_choose_date }) {
                    Text(
                        if (first == today)
                            stringResource(R.string.schedule_today_date, first.display())
                        else first.display(),
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (date != null) TextButton({ go(null) }) { Text("Today") }
                Action(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    stringResource(R.string.schedule_next_day),
                ) {
                    go(first.plusDays(tab.count.toLong()))
                }
            }
        }
        if (plan == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            if (tab == ViewMode.WEEK) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    plan.days.forEachIndexed { index, day ->
                        val offset = plan.days.take(index).sumOf { 1 + maxOf(1, it.rows.size) }
                        Box(
                            Modifier.weight(1f)
                                .clickable { scope.launch { list.scrollToItem(offset) } }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                day.date.dayOfWeek.short() + (if (day.conflict) "!" else ""),
                                fontSize = 13.sp,
                                color = if (day.conflict) Amber else Pine,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
            RoadStatus(model, roads, plan.pending, plan.plan.driveTooLong)
            ScrollList(Modifier.weight(1f), list) {
                if (tab == ViewMode.RULES) {
                    if (plan.rules.isEmpty())
                        item {
                            Detail(
                                stringResource(
                                    if (filter <= 0) R.string.schedule_empty
                                    else R.string.schedule_filter_empty
                                ),
                                Modifier.padding(14.dp),
                            )
                        }
                    items(plan.rules) { rule ->
                        Surface(shape = RoundedCornerShape(16.dp)) {
                            Box(Modifier.padding(6.dp)) {
                                Choice(
                                    rule.label,
                                    rule.details,
                                    when {
                                        rule.drive != null -> Icons.Default.PlayArrow
                                        rule.flexible -> Icons.Default.Star
                                        else -> Icons.Default.DateRange
                                    },
                                ) {
                                    if (rule.drive != null) drive = rule.drive
                                    else model.push(Screen.Stop(rule.flexible, rule.id))
                                }
                            }
                        }
                    }
                } else
                    plan.days.forEach { day ->
                        if (tab == ViewMode.WEEK)
                            item {
                                Heading(
                                    day.date.display(),
                                    Modifier.fillMaxWidth()
                                        .clickable { go(day.date, ViewMode.DAY) }
                                        .padding(vertical = 10.dp),
                                )
                            }
                        if (day.rows.isEmpty())
                            item {
                                Detail(
                                    stringResource(R.string.schedule_timeline_empty),
                                    Modifier.padding(12.dp),
                                )
                            }
                        items(day.rows) { row ->
                            val action = row.drive != null || row.stop != null
                            Surface(
                                color =
                                    when {
                                        row.warning -> Color(0xFFFFEBDD)
                                        row.now -> Mint
                                        else -> Color.White
                                    },
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable(enabled = action) {
                                            drive = row.drive?.let { plan.plan.drives()[it] }
                                            picked = row.stop
                                        }
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        (if (row.now)
                                            stringResource(R.string.schedule_timeline_now) + " · "
                                        else "") + row.time,
                                        color = if (row.warning) Amber else Pine,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                    )
                                    Heading(row.title)
                                    Detail(row.details)
                                }
                            }
                        }
                    }
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button({ add(true) }, Modifier.weight(1f)) {
                            Text(stringResource(R.string.schedule_add_visit))
                        }
                        OutlinedButton({ add(false) }, Modifier.weight(1f)) {
                            Text(stringResource(R.string.schedule_add_fixed))
                        }
                    }
                }
            }
            picked?.let { stop -> StopActions(model, plan, stop) { picked = null } }
        }
    }
    drive?.let { d ->
        Confirm(
            stringResource(R.string.schedule_drive_remove),
            stringResource(
                if (d.hasVariants()) R.string.group_drive_remove_help
                else R.string.schedule_drive_remove_help
            ),
            stringResource(R.string.schedule_drive_remove_action),
            { drive = null },
        ) {
            ScheduleStore.removeDrive(context, d.id())
            model.changed(model.scheduled)
            drive = null
        }
    }
    when (dialog) {
        R.string.flex_choose_home ->
            ChooseLocation(
                stringResource(dialog),
                model.locations.values.filter(FlexibleStore::isHome),
                { dialog = 0 },
            ) {
                FlexibleStore.setHome(context, it.id)
                model.changed(model.scheduled)
                dialog = 0
            }
        R.string.day_roll ->
            Confirm(
                stringResource(dialog),
                stringResource(R.string.roll_message, first.display()),
                stringResource(dialog),
                { dialog = 0 },
            ) {
                val now = Instant.now()
                val fresh = ScheduleStore.loadPlan(context)
                fresh.flexible()?.freeze(first, now)
                fresh.groupPicks().remember(context, fresh.settledPicks(first, now), now)
                DayChanges.regenerate(context, first, now)
                dialog = 0
                model.changed(model.scheduled)
                model.message = resources.getString(R.string.roll_done)
            }
        R.string.schedule_choose_date -> {
            val calendar =
                rememberDatePickerState(
                    first.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
                )
            DatePickerDialog(
                onDismissRequest = { dialog = 0 },
                confirmButton = {
                    TextButton({
                        calendar.selectedDateMillis?.let {
                            go(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
                        }
                        dialog = 0
                    }) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
                dismissButton = {
                    TextButton({ dialog = 0 }) { Text(stringResource(android.R.string.cancel)) }
                },
            ) {
                DatePicker(calendar, showModeToggle = true)
            }
        }
    }
}

@Composable
private fun RoadStatus(model: AppModel, progress: Progress, pending: Boolean, tooLong: Boolean) {
    if (tooLong)
        Detail(
            stringResource(R.string.drive_impossible),
            Modifier.padding(horizontal = 16.dp),
            Amber,
        )
    if (progress.working) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Detail(
            if (progress.total == 0) stringResource(R.string.flex_roads_preparing)
            else stringResource(R.string.flex_roads_progress, progress.done, progress.total),
            Modifier.padding(8.dp),
        )
    } else if (progress.failed || pending) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Detail(
                stringResource(
                    if (progress.failed) R.string.flex_roads_failed else R.string.flex_roads_needed
                ),
                Modifier.weight(1f),
                Amber,
            )
            TextButton({ FlexibleRoads.prepare(model.app, true) }) {
                Text(stringResource(R.string.flex_roads_retry))
            }
        }
    }
}

@Composable
private fun StopActions(model: AppModel, state: Itinerary, stop: Occurrence, dismiss: () -> Unit) {
    val (id, day) = stop
    val plan = state.plan
    val change = plan.exceptions().get(day, id)
    val visit = state.visits[id]
    val fixed = state.fixed[id]
    val item =
        change?.visit?.location ?: change?.fixed?.locationId ?: visit?.location ?: fixed?.locationId
    val locked = remember(plan, stop) { model.app.started(plan, stop, Instant.now()) }
    Sheet(model.locations[item]?.name() ?: day.display(), dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Detail(day.display())
            if (locked) Detail(stringResource(R.string.date_locked), color = Amber)
            else {
                if (change != null)
                    Choice(stringResource(R.string.date_restore)) {
                        model.changeDate(stop, null)
                        dismiss()
                    }
                if (visit != null && plan.flexible()?.omittedOn(day)?.contains(id) == true)
                    Choice(stringResource(R.string.date_include)) {
                        model.changeDate(
                            stop,
                            DayChanges.Change(
                                null,
                                visit.copy(chance = 100, savedAt = System.currentTimeMillis()),
                            ),
                        )
                        dismiss()
                    }
                if (change?.skipped() != true) {
                    Choice(stringResource(R.string.date_edit), icon = Icons.Default.DateRange) {
                        dismiss()
                        model.push(Screen.Stop(visit != null, id, day))
                    }
                    Choice(stringResource(R.string.date_skip)) {
                        model.changeDate(stop, DayChanges.Change(null, null))
                        dismiss()
                    }
                }
            }
            Choice(stringResource(R.string.date_repeat), icon = Icons.Default.Edit) {
                dismiss()
                model.push(Screen.Stop(visit != null, id))
            }
        }
    }
}

@Composable
fun DriveScreen(model: AppModel, progress: Progress) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val plan by
        produceState<SchedulePlan?>(null, model.revision, progress.revision) {
            value = withContext(Dispatchers.Default) { ScheduleStore.loadFixedPlan(context) }
        }
    val options =
        remember(plan) {
            val loaded = plan ?: return@remember emptyList()
            loaded.adjacentPoints(Instant.now()).values.filter {
                ScheduleStore.needsDrive(it, loaded.drives()[it.id()])
            }
        }
    fun generate(pair: SchedulePlan.AdjacentPoints) {
        busy = true
        status = resources.getString(R.string.route_generating)
        scope.launch {
            try {
                val group = pair.from.isGroup() || pair.to.isGroup()
                val existing = plan?.drives()?.get(pair.id())
                val routes =
                    if (group) existing?.variants.orEmpty().toMutableList() else mutableListOf()
                val segments =
                    pair.from
                        .options()
                        .flatMap { a ->
                            pair.to.options().map { b ->
                                SchedulePlan.departurePoint(a) to b.center
                            }
                        }
                        .filterNot { (a, b) ->
                            a.sameCoordinates(b) || (group && existing?.path(a, b) != null)
                        }
                        .distinctBy { (a, b) ->
                            listOf(a.latitude, a.longitude, b.latitude, b.longitude)
                        }
                for ((i, segment) in segments.withIndex()) {
                    status =
                        resources.getString(R.string.group_drive_progress, i + 1, segments.size)
                    val road =
                        runInterruptible(Dispatchers.IO) {
                            RoadRouter.generate(segment.first, segment.second)
                        }
                    if (road == null) {
                        status =
                            resources.getString(
                                if (group) R.string.group_drive_no_route
                                else R.string.route_not_found
                            )
                        return@launch
                    }
                    routes += road
                }
                val result =
                    when {
                        routes.isEmpty() -> R.string.schedule_drive_changed
                        group -> ScheduleStore.addGroupDrive(context, pair, routes)
                        else -> ScheduleStore.addDrive(context, pair, routes.first())
                    }
                if (result == 0) {
                    model.changed(model.scheduled)
                    model.back()
                } else status = resources.getString(result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = resources.getString(R.string.route_failed)
            } finally {
                busy = false
            }
        }
    }
    Page(stringResource(R.string.schedule_drive_choose), model::back) {
        if (busy || plan == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Detail(status, Modifier.padding(14.dp), if (busy) Pine else Amber)
        if (options.isEmpty() && plan != null)
            Detail(stringResource(R.string.schedule_drive_no_occurrences), Modifier.padding(16.dp))
        ScrollList(Modifier.weight(1f)) {
            items(options) { pair ->
                Surface(shape = RoundedCornerShape(14.dp)) {
                    Choice(
                        "${pair.from.name()} → ${pair.to.name()}",
                        "${context.clock(pair.from.entry.endMinute)} · ${context.clock(pair.to.entry.startMinute)}\n${dayText(pair.startDays)}",
                        Icons.Default.PlayArrow,
                    ) {
                        if (!busy) generate(pair)
                    }
                }
            }
        }
    }
}
