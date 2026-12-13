package io.github.eliotcougar.ambletwin

import android.content.ComponentCallbacks2
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.*
import kotlinx.coroutines.*

private data class Forecast(val match: SchedulePlan.Match?, val next: SchedulePlan.Upcoming?)

@Composable
fun MapScreen(model: AppModel, playback: Playback, roads: Progress) {
    val context = LocalContext.current
    var dialog by rememberSaveable { mutableIntStateOf(0) }
    var hits by remember { mutableStateOf(emptyList<String>()) }
    val lifecycle = LocalLifecycleOwner.current
    val prediction by
        produceState<Forecast?>(null, model.revision, roads.revision, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val plan = withContext(Dispatchers.Default) { ScheduleStore.loadPlan(context) }
                while (isActive) {
                    val now = Instant.now()
                    val boundary =
                        withContext(Dispatchers.Default) {
                            val match = plan.targetAt(now)
                            Forecast(match, plan.nextStartAfter(now)) to
                                plan.nextBoundaryAfter(now, match)
                        }
                    value = boundary.first
                    delay(
                        (boundary.second?.let { Duration.between(Instant.now(), it).toMillis() }
                                ?: 60000L)
                            .coerceIn(500L, 60000L)
                    )
                }
            }
        }
    val current = if (model.scheduled) playback.fix?.scheduled ?: prediction?.match else null
    val pin = current?.slot?.target ?: model.manual
    val activeId = current?.displayedLocationId() ?: model.selection
    val live =
        playback.fix?.takeIf {
            playback.active &&
                it.target.sameArea(pin) &&
                (it.target.isRadius() || it.target.route != null)
        }
    MapCanvas(
        model,
        pin,
        { model.choose(AppModel.ManualChoice(MockTarget(it, 0), null)) },
        {
            hits = it
            true
        },
        main = true,
        top = { picker ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 12.dp),
            ) {
                Box(Modifier.size(32.dp)) {
                    Image(painterResource(R.drawable.ic_trails_background), null)
                    Image(painterResource(R.drawable.ic_twin_trails), null)
                }
                Text(
                    stringResource(R.string.app_name),
                    Modifier.weight(1f).padding(start = 8.dp),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Action(Icons.AutoMirrored.Filled.List, stringResource(R.string.location_library)) {
                    model.push(Screen.Library)
                }
                Action(Icons.Default.DateRange, stringResource(R.string.schedule)) {
                    model.push(Screen.Schedule)
                }
                MenuButton(
                    stringResource(R.string.menu),
                    Icons.Default.Menu,
                    listOf(
                        stringResource(R.string.location_library) to { model.push(Screen.Library) },
                        stringResource(R.string.schedule) to { model.push(Screen.Schedule) },
                        ((if (model.showWeek) "✓ " else "") +
                            stringResource(R.string.week_routes)) to
                            {
                                model.week(!model.showWeek)
                            },
                        stringResource(R.string.settings) to { dialog = R.string.settings },
                        stringResource(R.string.configuration) to { model.push(Screen.Backup) },
                        stringResource(R.string.setup) to { dialog = R.string.setup },
                        stringResource(R.string.credits_title) to
                            {
                                dialog = R.string.credits_title
                            },
                    ),
                )
            }
            if (model.showWeek) WeekBar(picker, model, roads)
            LaunchedEffect(picker, model.showWeek) {
                if (!model.showWeek) picker.showWeek(null, false)
            }
            LaunchedEffect(
                picker,
                model.centerRequest,
                pin?.center,
                pin?.route?.id,
                pin?.radiusMeters,
            ) {
                picker.select(
                    pin,
                    (!model.showWeek && model.camera == null) || model.centerRequest > 0,
                )
            }
            LaunchedEffect(picker, live) { picker.showMockPoint(live?.point, live?.radiusPath) }
            LaunchedEffect(picker, activeId) { picker.setDisplayedLocationId(activeId) }
        },
        bottom = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        pin?.center?.title(context) ?: stringResource(R.string.choose_location),
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (pin == null) Detail(stringResource(R.string.choose_location_hint))
                    else {
                        val info =
                            when {
                                current != null ->
                                    listOfNotNull(
                                            stringResource(
                                                if (!playback.active) R.string.schedule_paused
                                                else if (current.inInterval)
                                                    R.string.schedule_active_description
                                                else R.string.schedule_held_description
                                            ),
                                            if (pin.isRadius())
                                                stringResource(
                                                    R.string.radius_description,
                                                    pin.radiusMeters.toString(),
                                                )
                                            else pin.route?.description(),
                                        )
                                        .joinToString(" · ")
                                pin.route != null -> pin.route.description()
                                pin.isRadius() ->
                                    stringResource(
                                        R.string.radius_description,
                                        pin.radiusMeters.toString(),
                                    )
                                else -> null
                            }
                        if (info != null) Detail(info)
                        LocalClock(pin.center)
                    }
                }
                if (pin != null && current == null) {
                    val saved = model.locations[model.selection]
                    TextButton(
                        onClick = {
                            if (saved != null)
                                model.push(Screen.Pin(saved.type, saved.id, pin, true))
                            else
                                model.push(
                                    Screen.Pin(
                                        if (pin.isRadius()) PlaceType.RADIUS else PlaceType.POINT,
                                        initial = pin,
                                        select = true,
                                    )
                                )
                        }
                    ) {
                        Text(
                            stringResource(
                                if (saved != null) R.string.edit_location_short
                                else R.string.save_location
                            )
                        )
                    }
                }
            }
            prediction?.next?.let { next ->
                val entry = next.slot.entry
                Column(Modifier.fillMaxWidth().clickable { model.push(Screen.Schedule) }) {
                    Text(
                        stringResource(R.string.next_schedule_location, next.slot.name()),
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Detail(
                        stringResource(
                            R.string.next_schedule_start,
                            context.timeAt(next.start, entry.zone, date = true),
                        )
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    !model.scheduled,
                    { model.mode(false) },
                    label = { Text(stringResource(R.string.manual_mode)) },
                )
                FilterChip(
                    model.scheduled,
                    { if (model.scheduled) model.push(Screen.Schedule) else model.mode(true) },
                    label = { Text(stringResource(R.string.schedule)) },
                )
                Spacer(Modifier.weight(1f))
                val desc =
                    stringResource(
                        if (model.scheduled) R.string.mock_schedule else R.string.mock_location
                    )
                Text(
                    stringResource(
                        when (playback.state) {
                            MockLocationService.State.ACTIVE -> R.string.status_on
                            MockLocationService.State.OFF -> R.string.status_off
                            MockLocationService.State.STARTING -> R.string.status_starting
                            MockLocationService.State.STOPPING -> R.string.status_stopping
                        }
                    ),
                    color = if (playback.active) Pine else Muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
                Switch(
                    playback.active || playback.state == MockLocationService.State.STARTING,
                    { if (it) model.startRequested = true else MockLocationService.stop(context) },
                    Modifier.semantics { contentDescription = desc },
                    enabled = !playback.busy,
                )
            }
        },
    )
    if (hits.isNotEmpty()) MarkerActions(model, hits) { hits = emptyList() }
    when (dialog) {
        R.string.settings -> SettingsSheet(model) { dialog = 0 }
        R.string.setup ->
            Confirm(
                stringResource(dialog),
                stringResource(R.string.setup_body),
                stringResource(R.string.open_developer_options),
                { dialog = 0 },
            ) {
                dialog = 0
                context.openSettings(true)
            }
        R.string.credits_title -> Credits { dialog = 0 }
    }
}

@Composable
private fun LocalClock(place: Place) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val loading = stringResource(R.string.time_zone_loading)
    val unavailable = stringResource(R.string.local_time_unavailable)
    val text by
        produceState(loading, place, lifecycle, unavailable) {
            val zone = withContext(Dispatchers.IO) { context.zoneFor(place) }
            if (zone == null) {
                value = unavailable
                return@produceState
            }
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    value =
                        context.timeAt(Instant.now(), zone, seconds = false) +
                            " · " +
                            ZonedDateTime.now(zone)
                                .format(java.time.format.DateTimeFormatter.ofPattern("z"))
                    delay(60000 - System.currentTimeMillis().mod(60000L))
                }
            }
        }
    Text(
        stringResource(R.string.local_time) + "  " + text,
        color = Pine,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
fun MapCanvas(
    model: AppModel,
    initial: MockTarget?,
    pick: (Place) -> Unit,
    marker: (List<String>) -> Boolean = { false },
    main: Boolean = false,
    top: @Composable ColumnScope.(MapPicker) -> Unit,
    bottom: @Composable ColumnScope.(MapPicker) -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val onPick by rememberUpdatedState(pick)
    val onMarker by rememberUpdatedState(marker)
    var failed by remember { mutableStateOf(false) }
    var credits by remember { mutableStateOf(false) }
    val picker =
        remember(context) {
            MapPicker(
                context,
                if (main) model.camera else null,
                initial,
                { onPick(it) },
                { onMarker(it) },
            ) {
                failed = it
            }
        }
    DisposableEffect(owner, picker) {
        val map = picker.view
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    map.onStart()
                    started = true
                }
                Lifecycle.Event.ON_RESUME -> {
                    map.onResume()
                    resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    map.onPause()
                    resumed = false
                }
                Lifecycle.Event.ON_STOP -> {
                    map.onStop()
                    started = false
                }
                else -> Unit
            }
        }
        val callbacks =
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}

                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) map.onLowMemory()
                }

                @Deprecated("Legacy Android callback. Use onTrimMemory for memory pressure.")
                override fun onLowMemory() {
                    map.onLowMemory()
                }
            }
        context.registerComponentCallbacks(callbacks)
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            context.unregisterComponentCallbacks(callbacks)
            if (main) model.camera = Bundle().also(map::onSaveInstanceState)
            if (resumed) map.onPause()
            if (started) map.onStop()
            map.onDestroy()
        }
    }
    LaunchedEffect(picker, model.locations) {
        picker.showSavedLocations(model.locations.values.toList())
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth > maxHeight
        val h = maxHeight
        AndroidView(factory = { picker }, modifier = Modifier.fillMaxSize())
        Surface(
            Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
            shape = RoundedCornerShape(22.dp),
            shadowElevation = 3.dp,
        ) {
            Column {
                Action(Icons.Default.Add, stringResource(R.string.zoom_in)) { picker.zoom(true) }
                IconButton({ picker.zoom(false) }) {
                    val out = stringResource(R.string.zoom_out)
                    Text(
                        "−",
                        Modifier.semantics { contentDescription = out },
                        fontSize = 25.sp,
                        color = Pine,
                    )
                }
                Action(Icons.Default.LocationOn, stringResource(R.string.recenter)) {
                    picker.recenter()
                }
            }
        }
        val card =
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                .widthIn(max = if (wide) maxWidth * .47f else 520.dp)
                .fillMaxWidth()
        Column(
            card.align(if (wide) Alignment.BottomStart else Alignment.BottomCenter),
            horizontalAlignment = Alignment.Start,
        ) {
            Surface(
                onClick = { credits = true },
                shape = RoundedCornerShape(8.dp),
                color = Color.White.copy(.88f),
            ) {
                Text(
                    stringResource(R.string.route_map_credits),
                    Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    fontSize = 10.sp,
                    color = Ink,
                    lineHeight = 13.sp,
                )
            }
            Spacer(Modifier.height(4.dp))
            Surface(shape = RoundedCornerShape(20.dp), shadowElevation = 5.dp) {
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = h * (if (wide) .87f else .46f))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    bottom(picker)
                }
            }
        }
        Surface(
            card.align(if (wide) Alignment.TopEnd else Alignment.TopCenter),
            shape = RoundedCornerShape(20.dp),
            shadowElevation = 5.dp,
        ) {
            Column {
                top(picker)
                MapSearch { onPick(it) }
                if (failed)
                    TextButton({ picker.loadStyle { failed = it } }) {
                        Text(stringResource(R.string.map_unavailable), color = Amber)
                    }
            }
        }
    }
    if (credits) Credits { credits = false }
}

@Composable
private fun MapSearch(pick: (Place) -> Unit) {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var results by remember { mutableStateOf(emptyList<AddressSearch.Result>()) }
    var status by remember { mutableIntStateOf(0) }
    fun clear() {
        job?.cancel()
        results = emptyList()
        status = 0
    }
    fun select(place: Place) {
        clear()
        query = ""
        focus.clearFocus()
        pick(place)
    }
    fun search() {
        clear()
        val q = query.trim()
        if (q.isEmpty()) return
        focus.clearFocus()
        val place =
            try {
                AddressSearch.parseCoordinates(q)
            } catch (_: IllegalArgumentException) {
                status = R.string.invalid_coordinates
                return
            }
        if (place != null) {
            select(place)
            return
        }
        status = R.string.searching
        job =
            scope.launch {
                try {
                    results = runInterruptible(Dispatchers.IO) { AddressSearch.lookup(q) }
                    status = if (results.isEmpty()) R.string.search_empty else 0
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = R.string.search_failed
                }
            }
    }
    BackHandler(results.isNotEmpty() || status != 0) { clear() }
    TextField(
        query,
        {
            clear()
            query = it
        },
        Modifier.fillMaxWidth(),
        placeholder = {
            Text(
                stringResource(R.string.search_hint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Action(Icons.Default.Search, stringResource(R.string.search)) { search() }
        },
        trailingIcon = {
            if (query.isNotEmpty())
                Action(Icons.Default.Close, stringResource(R.string.clear_search)) {
                    clear()
                    query = ""
                }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }),
        singleLine = true,
        colors =
            TextFieldDefaults.colors(
                unfocusedContainerColor = Paper,
                focusedContainerColor = Paper,
                unfocusedIndicatorColor = Color.Transparent,
            ),
    )
    if (status != 0) Detail(stringResource(status), Modifier.padding(12.dp))
    if (results.isNotEmpty())
        LazyColumn(Modifier.heightIn(max = 310.dp)) {
            items(results) { result ->
                Choice(result.place.label, result.details, Icons.Default.LocationOn) {
                    select(result.place)
                }
            }
        }
}

@Composable
private fun WeekBar(picker: MapPicker, model: AppModel, roads: Progress) {
    val context = LocalContext.current
    var day by rememberSaveable { mutableIntStateOf(-1) }
    var fit by remember { mutableStateOf(true) }
    val owner = LocalLifecycleOwner.current
    val week by
        produceState<WeekRoutes?>(null, model.revision, roads.revision, owner) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val result =
                        withContext(Dispatchers.Default) {
                            WeekRoutes.collect(ScheduleStore.loadPlan(context), Instant.now())
                        }
                    value = result
                    delay(
                        Duration.between(Instant.now(), result.refreshAt)
                            .toMillis()
                            .coerceIn(1000L, 86_400_000L)
                    )
                }
            }
        }
    val drives = week?.let { if (day < 0) it.all else it.days.getOrNull(day) }
    LaunchedEffect(drives, day) {
        val paths =
            withContext(Dispatchers.Default) { drives?.let { MapPicker.WeekPaths.build(it.paths) } }
        picker.showWeek(paths, fit)
        if (paths != null) fit = false
    }
    Row(
        Modifier.fillMaxWidth().background(Purple.copy(.08f)).padding(start = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val titles =
            listOf(stringResource(R.string.week_routes_all)) +
                (0 until WeekRoutes.DAYS).map {
                    week?.today?.plusDays(it.toLong())?.display().orEmpty()
                }
        MenuButton(
            titles[day + 1],
            options =
                titles.mapIndexed { i, title ->
                    title to
                        {
                            if (day == i - 1) picker.fitWeek()
                            else {
                                fit = true
                                day = i - 1
                            }
                        }
                },
        )
        Detail(
            when {
                drives == null -> stringResource(R.string.week_routes_loading)
                drives.count == 0 -> stringResource(R.string.week_routes_empty)
                else -> pluralStringResource(R.plurals.week_route_count, drives.count, drives.count)
            },
            Modifier.weight(1f),
            Purple,
        )
        val fitDescription = stringResource(R.string.week_routes_fit_description)
        TextButton(
            { picker.fitWeek() },
            enabled = drives != null && drives.count > 0,
            modifier = Modifier.semantics { contentDescription = fitDescription },
        ) {
            Text(stringResource(R.string.week_routes_fit))
        }
        Action(Icons.Default.Close, stringResource(R.string.week_routes_hide)) { model.week(false) }
    }
}

private const val ODBL_LICENSE_URL = "https://opendatacommons.org/licenses/odbl/1-0/"

@Composable
private fun Credits(close: () -> Unit) {
    Sheet(stringResource(R.string.credits_title), close) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            listOf(
                    stringResource(R.string.credits_body, ODBL_LICENSE_URL),
                    stringResource(R.string.route_credits_body),
                    stringResource(R.string.elevation_credits_body),
                )
                .forEach { Text(AnnotatedString.fromHtml(it), Modifier.padding(vertical = 6.dp)) }
        }
    }
}

@Composable
private fun SettingsSheet(model: AppModel, close: () -> Unit) {
    val context = LocalContext.current
    var minutes by rememberSaveable {
        mutableStateOf(LocationLibrary.radiusIntervalMinutes(context).toString())
    }
    var mask by rememberSaveable { mutableIntStateOf(ScheduleStore.workdays(context)) }
    Sheet(stringResource(R.string.settings), close) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NumberField(
                stringResource(R.string.radius_minutes),
                minutes,
                { minutes = it },
                Modifier.fillMaxWidth(),
            )
            Detail(
                stringResource(
                    if ((minutes.toIntOrNull() ?: 0) > 0) R.string.radius_interval_help
                    else R.string.radius_interval_invalid
                )
            )
            Heading(stringResource(R.string.settings_choose_workdays))
            DayPicker(mask) { mask = it }
            Detail(stringResource(R.string.settings_workdays_help))
            Button(
                onClick = {
                    LocationLibrary.setRadiusIntervalMinutes(context, minutes.toInt())
                    ScheduleStore.setWorkdays(context, mask)
                    model.changed()
                    close()
                },
                enabled = (minutes.toIntOrNull() ?: 0) > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.save_location))
            }
        }
    }
}
