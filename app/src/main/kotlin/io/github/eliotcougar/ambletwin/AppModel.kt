package io.github.eliotcougar.ambletwin

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.text.format.DateFormat
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

typealias SavedPlace = LocationLibrary.Entry

typealias Fixed = SchedulePlan.Entry

typealias Visit = FlexibleStore.Visit

enum class PlaceType {
    POINT,
    RADIUS,
    ROUTE,
    GROUP,
}

val SavedPlace.type
    get() =
        when {
            group != null -> PlaceType.GROUP
            concrete.route != null -> PlaceType.ROUTE
            concrete.isRadius() -> PlaceType.RADIUS
            else -> PlaceType.POINT
        }

sealed interface Screen {
    data object Map : Screen

    data object Library : Screen

    data object Schedule : Screen

    data object Backup : Screen

    data class Group(val id: String?) : Screen

    data class Pin(
        val type: PlaceType,
        val id: String? = null,
        val initial: MockTarget? = null,
        val select: Boolean = false,
    ) : Screen

    data class Stop(
        val flexible: Boolean,
        val id: String? = null,
        val day: LocalDate? = null,
        val destination: String? = null,
    ) : Screen

    data object Drives : Screen
}

data class Playback(
    val state: MockLocationService.State,
    val error: Int,
    val fix: MockLocationService.PublishedFix?,
) {
    val active
        get() = state == MockLocationService.State.ACTIVE

    val busy
        get() =
            state == MockLocationService.State.STARTING ||
                state == MockLocationService.State.STOPPING
}

data class Progress(
    val working: Boolean = FlexibleRoads.preparing(),
    val failed: Boolean = FlexibleRoads.failed(),
    val done: Int = FlexibleRoads.completed(),
    val total: Int = FlexibleRoads.total(),
    val revision: Int = FlexibleRoads.version(),
)

class AppModel(application: Application) : AndroidViewModel(application) {
    val app: Context
        get() = getApplication<Application>()

    val prefs
        get() = Place.preferences(app)

    private val stack = mutableStateListOf<Screen>(Screen.Map)
    val screen
        get() = stack.last()

    val depth
        get() = stack.lastIndex

    var camera: Bundle? = null

    fun push(page: Screen) {
        stack.add(page)
    }

    var draft: PinDraft? = null

    fun back() {
        if (screen is Screen.Pin) draft = null
        if (depth > 0) stack.removeAt(depth)
    }

    fun map() {
        while (depth > 0) back()
    }

    val playback = MockLocationService.playback

    val progress =
        callbackFlow {
                val observer = Runnable { trySend(Progress()) }
                FlexibleRoads.observe(observer)
                observer.run()
                awaitClose { FlexibleRoads.removeObserver(observer) }
            }
            .conflate()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Progress())

    var locations by mutableStateOf(emptyMap<String, SavedPlace>())
        private set

    var manual by mutableStateOf<MockTarget?>(null)
        private set

    var selection by mutableStateOf<String?>(null)
        private set

    var scheduled by mutableStateOf(false)
        private set

    var showWeek by mutableStateOf(false)
        private set

    var revision by mutableIntStateOf(0)
        private set

    var preview by mutableStateOf<ConfigurationBackup?>(null)
    var activityLabel by mutableIntStateOf(0)
    var importing by mutableStateOf(false)
    var startRequested by mutableStateOf(false)
    var manualRequest by mutableStateOf<ManualChoice?>(null)
    var centerRequest by mutableIntStateOf(0)
    var message by mutableStateOf<String?>(null)

    data class ManualChoice(val pin: MockTarget, val id: String?)

    init {
        refresh()
    }

    fun refresh() {
        locations = LocationLibrary.entries(app).associateBy { it.id }
        selection = LocationLibrary.selectedId(app)
        manual = MockTarget.load(app)
        scheduled = ScheduleStore.enabled(app)
        showWeek = prefs.getBoolean(WeekRoutes.ENABLED, false)
        revision++
    }

    fun changed(affectsPlayback: Boolean = true) {
        refresh()
        FlexibleRoads.prepare(app, false)
        if (affectsPlayback && MockLocationService.isRunning()) {
            if (scheduled && ScheduleStore.loadPlan(app).isEmpty()) MockLocationService.stop(app)
            else MockLocationService.apply(app)
        }
    }

    fun week(show: Boolean) {
        showWeek = show
        prefs.edit { putBoolean(WeekRoutes.ENABLED, show) }
    }

    fun mode(useSchedule: Boolean): Boolean {
        if (useSchedule && ScheduleStore.loadPlan(app).isEmpty()) {
            message = app.getString(R.string.schedule_add_to_start)
            if (screen == Screen.Map) push(Screen.Schedule)
            return false
        }
        if (!useSchedule && manual == null) {
            message = app.getString(R.string.manual_choose_pin)
            return false
        }
        if (scheduled != useSchedule) {
            ScheduleStore.setEnabled(app, useSchedule)
            changed()
            centerRequest++
        }
        return true
    }

    fun choose(entry: SavedPlace) {
        val member =
            if (entry.group == null) entry
            else {
                val candidates = entry.members(locations)
                if (candidates.isEmpty()) {
                    message = app.getString(R.string.flex_visit_empty)
                    return
                }
                LocationLibrary.manualPick(app, entry, candidates)
            }
        choose(ManualChoice(member.concrete, member.id))
    }

    fun choose(choice: ManualChoice) {
        if (scheduled && MockLocationService.isRunning()) manualRequest = choice else select(choice)
    }

    fun select(choice: ManualChoice) {
        manualRequest = null
        LocationLibrary.select(app, choice.pin, choice.id)
        changed()
        map()
        centerRequest++
    }
}

fun Context.zoneFor(place: Place): ZoneId? =
    try {
        TimeZoneLookup.forPlace(assets, place)?.let(ZoneId::of)
    } catch (_: java.io.IOException) {
        null
    } catch (_: DateTimeException) {
        null
    }

fun Context.clock(minute: Int): String =
    LocalTime.ofSecondOfDay(minute.mod(1440) * 60L)
        .format(
            DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a")
        )

fun Context.timeAt(
    whenAt: Instant,
    zone: ZoneId,
    date: Boolean = false,
    seconds: Boolean = false,
): String {
    val pattern =
        (if (date) "EEE, MMM d · " else "") +
            (if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm") +
            (if (seconds) ":ss" else "") +
            (if (DateFormat.is24HourFormat(this)) "" else " a")
    return whenAt.atZone(zone).format(DateTimeFormatter.ofPattern(pattern))
}

fun LocalDate.display(): String = format(DateTimeFormatter.ofPattern("EEE, MMM d"))

fun DayOfWeek.short() = getDisplayName(TextStyle.SHORT, Locale.getDefault())

fun dayText(mask: Int) =
    DayOfWeek.entries
        .filter { mask and ScheduleDays.bit(it) != 0 }
        .joinToString(", ") { it.short() }

fun Context.daysText(days: ScheduleDays) =
    when (days.kind) {
        ScheduleDays.Kind.WORKDAYS -> getString(R.string.schedule_workdays)
        ScheduleDays.Kind.WEEKENDS -> getString(R.string.schedule_weekends)
        ScheduleDays.Kind.SPECIFIC ->
            if (days.mask == ScheduleDays.ALL) getString(R.string.schedule_every_day)
            else dayText(days.mask)
    }

fun RoadRoute.description() =
    "%.1f km · %d min".format(lengthMeters() / 1000, (durationMillis + 59999) / 60000)
