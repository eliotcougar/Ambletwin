package io.github.eliotcougar.ambletwin

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.*
import kotlin.math.roundToInt
import kotlinx.coroutines.*

val Pine = Color(0xFF14654D)
val Ink = Color(0xFF132F26)
val Muted = Color(0xFF53675E)
val Mint = Color(0xFFD8F2E4)
val Paper = Color(0xFFF4F7F3)
val Amber = Color(0xFFA2491A)
val Purple = Color(0xFF5541B6)

@Composable
fun IntegerSlider(
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    val state =
        remember(range) {
            SliderState(
                value = value.toFloat(),
                steps = range.last - range.first - 1,
                trackRange = range.first.toFloat()..range.last.toFloat(),
            )
        }
    state.value = value.toFloat()
    Slider(state = state, onValueChange = { onChange(it.roundToInt()) }, modifier = modifier)
}

@Composable
fun Action(icon: ImageVector, description: String, enabled: Boolean = true, tap: () -> Unit) {
    IconButton(onClick = tap, enabled = enabled) {
        Icon(icon, description, tint = if (enabled) Pine else Muted.copy(alpha = .5f))
    }
}

@Composable
fun Heading(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun Detail(label: String, modifier: Modifier = Modifier, color: Color = Muted) {
    Text(label, modifier, color = color, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun Page(
    title: String,
    back: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(end = 8.dp).heightIn(min = 60.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(
                Icons.AutoMirrored.Filled.ArrowBack,
                stringResource(android.R.string.cancel),
                tap = back,
            )
            Text(
                title,
                Modifier.weight(1f),
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            actions()
        }
        content()
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = Color.White) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun Form(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun Choice(
    title: String,
    description: String? = null,
    icon: ImageVector? = null,
    selected: Boolean = false,
    tap: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = tap)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = Pine)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, color = if (selected) Pine else Ink)
            if (!description.isNullOrEmpty()) Detail(description)
        }
        if (selected) Icon(Icons.Default.Check, null, tint = Pine)
    }
}

@Composable
fun MenuButton(label: String, icon: ImageVector? = null, options: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        if (icon != null) Action(icon, label) { open = true }
        else
            TextButton({ open = true }) {
                Text(label)
                Icon(Icons.Default.ArrowDropDown, null)
            }
        DropdownMenu(open, { open = false }) {
            options.forEach { (name, action) ->
                DropdownMenuItem(
                    { Text(name) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
        }
    }
}

@Composable
fun Confirm(title: String, text: String, ok: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(confirm) { Text(ok) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
fun Sheet(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(16.dp).imePadding(),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Heading(title, Modifier.weight(1f))
                    Action(Icons.Default.Close, stringResource(R.string.close), tap = dismiss)
                }
                content()
            }
        }
    }
}

@Composable
fun NumberField(
    label: String,
    text: String,
    change: (String) -> Unit,
    modifier: Modifier = Modifier,
    bad: Boolean = false,
) {
    OutlinedTextField(
        text,
        { if (it.length <= 9 && it.all(Char::isDigit)) change(it) },
        modifier,
        label = { Text(label) },
        isError = bad,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = RoundedCornerShape(13.dp),
    )
}

@Composable
fun DayPicker(mask: Int, change: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DayOfWeek.entries.forEach { day ->
            val bit = ScheduleDays.bit(day)
            FilterChip(mask and bit != 0, { change(mask xor bit) }, label = { Text(day.short()) })
        }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { change(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change)
    }
}

@Composable
fun ScrollList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
        val canScroll by
            remember(state) {
                derivedStateOf {
                    state.layoutInfo.totalItemsCount > 10 &&
                        (state.canScrollForward || state.canScrollBackward)
                }
            }
        if (canScroll) {
            Canvas(
                Modifier.align(Alignment.CenterEnd).width(18.dp).fillMaxHeight().pointerInput(
                    state
                ) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val total = state.layoutInfo.totalItemsCount
                        val index =
                            ((change.position.y / size.height) * total)
                                .toInt()
                                .coerceIn(0, maxOf(total - 1, 0))
                        scope.launch { state.scrollToItem(index) }
                    }
                }
            ) {
                val h = minOf(56.dp.toPx(), size.height)
                val end =
                    maxOf(
                        1,
                        state.layoutInfo.totalItemsCount - state.layoutInfo.visibleItemsInfo.size,
                    )
                val y =
                    (size.height - h) *
                        (state.firstVisibleItemIndex.toFloat() / end).coerceIn(0f, 1f)
                drawRoundRect(
                    Pine.copy(.55f),
                    androidx.compose.ui.geometry.Offset(9.dp.toPx(), y),
                    androidx.compose.ui.geometry.Size(5.dp.toPx(), h),
                    androidx.compose.ui.geometry.CornerRadius(9f),
                )
            }
        }
    }
}
