package app.minimalshell

import androidx.compose.ui.platform.LocalConfiguration
import kotlin.math.hypot
import kotlin.math.cos
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.os.SystemClock
import kotlinx.coroutines.delay

/** Coming back to Home within this long counts as "just stepped out" and gets the quick entrance. */
private const val QUICK_RETURN_MS = 30_000L

/** Space the long-press menu leaves for the dock so the two never overlap. */
private val DOCK_CLEARANCE = 80.dp

/**
 * Home is built from two axes that meet in an L-shaped corner above the dock:
 *   - the HORIZON (x axis) is today: the dot is where you are between 00:00 and 24:00
 *   - the SPINE (y axis) is the battery, filling from the horizon upward
 * Everything above the clock is bare wallpaper.
 */
@Composable
fun Home(
    apps: List<AppEntry>,
    state: ShellViewModel,
    accent: Color,
    tick: Tick,
    appsLoaded: Boolean,
    drawer: DrawerState,
    onLongPress: () -> Unit,
) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val shadeThreshold = with(LocalDensity.current) { 80.dp.toPx() }
    val netDrag = remember { FloatArray(1) } // finger travel of the current swipe; positive = down
    val dock = state.pinned.mapNotNull { k -> apps.firstOrNull { it.key == k } }.take(MAX_PINNED)

    // a short staggered entrance every time Home comes back on screen
    val scope = rememberCoroutineScope()
    val entrance = remember { Entrance(scope) }
    var isDefault by remember { mutableStateOf(isDefaultHome(ctx)) }
    val alive = rememberAliveMotion(state.livingMotion)
    val compact = LocalConfiguration.current.screenHeightDp < 480 // a phone on its side
    // the room left of the first pinned app, so the search pill never runs under it (same geometry as ShellDock)
    val screenW = LocalConfiguration.current.screenWidthDp.dp
    val bottomInset = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
    val dockRadius = GROWTH_STEP * 3
    val firstPinLeft = screenW - dockRadius * cos(dockStartAngle(bottomInset, dockRadius)).toFloat() - SHELL_TILE / 2
    val pillWidth = (firstPinLeft - 24.dp - 10.dp).coerceIn(40.dp, 156.dp)
    val leftAt = remember { longArrayOf(0L) } // when Home last went off screen; 0 = first start
    LifecycleResumeEffect(alive) {
        isDefault = isDefaultHome(ctx) // re-check on return from the system dialog
        // back within moments: a quick entrance, so switching between apps never feels slow
        val quick = leftAt[0] != 0L && SystemClock.elapsedRealtime() - leftAt[0] < QUICK_RETURN_MS
        entrance.play(quick, alive)
        onPauseOrDispose {
            leftAt[0] = SystemClock.elapsedRealtime()
            entrance.cancel()
        }
    }
    LaunchedEffect(Unit) {
        delay(2500)
        entrance.showNow() // only does anything if the entrance somehow never started
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    // does nothing unless the optional lock service is switched on in Shell's settings
                    onDoubleTap = { ShellAccessibilityService.lockScreen() },
                    onLongPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongPress()
                    },
                )
            }
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { dy ->
                    netDrag[0] += dy
                    // swiping up pulls the drawer up under the finger; a net downward pull is left alone (shade)
                    if (netDrag[0] < 0f || drawer.progress > 0f) drawer.dragBy(dy)
                },
                onDragStarted = { netDrag[0] = 0f },
                onDragStopped = { velocity ->
                    val pulledDrawer = drawer.progress > 0f
                    drawer.settle(velocity)
                    if (!pulledDrawer && netDrag[0] > shadeThreshold) expandShade(ctx) // swipe down: notifications
                },
            )
    ) {
        // The only scrim: a soft fade over the bottom third, behind the clock and dock.
        // The top two thirds of the wallpaper are untouched.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.38f)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Sea.copy(0.6f))))
        )

        // the wave: every so often a ring of light sweeps out from the corner along the growth lines.
        // It is read while drawing, so it never recomposes anything, and it draws nothing while it rests.
        Canvas(Modifier.fillMaxSize()) {
            val p = entrance.ping.value
            if (p < 1f) {
                val fade = (1f - p) * (1f - p)
                val r = p * hypot(size.width, size.height)
                val corner = Offset(size.width, size.height)
                drawCircle(accent.copy(alpha = 0.10f * fade), r, corner, style = Stroke(16.dp.toPx()))
                drawCircle(accent.copy(alpha = 0.55f * fade), r, corner, style = Stroke(1.5.dp.toPx()))
            }
        }

        // the pinned apps: on a growth line fanning up from the bottom-right corner, where the thumb rests
        ShellDock(keys = dock.map { it.key }, slots = MAX_PINNED, entrance = entrance) { i ->
            val app = dock[i]
            var menu by remember { mutableStateOf(false) }
            Box {
                ShellIcon(
                    app, SHELL_TILE,
                    Modifier.pressable(onClick = { state.launch(app) }, onLongClick = { menu = true }),
                )
                AppMenu(app, state, menu) { menu = false }
            }
        }

        // everything else sits at the top left: the clock is the hero
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().entrance(entrance, 0),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(tick.date.uppercase(), style = ink(11.sp, mono = true, tracking = 1.5.sp))
                Text(
                    (if (tick.charging) "+" else "") + "${tick.battery}%",
                    style = ink(12.sp, accent, mono = true, tracking = 1.sp),
                )
            }

            StackedClock(
                tick.time, accent,
                Modifier.padding(top = 18.dp).entrance(entrance, 100).pressable(onClick = { openClock(ctx, apps) }),
                compact = compact,
            )
            Text(
                tick.dayName, style = ink(17.sp),
                modifier = Modifier.padding(top = 8.dp, start = 4.dp).entrance(entrance, 180),
            )
            DayLine(
                tick.dayFraction, accent,
                Modifier.padding(top = 12.dp, start = 4.dp).entrance(entrance, 200),
            )
            tick.alarm?.let {
                Text(
                    it.uppercase(), style = ink(11.sp, accent, mono = true, tracking = 1.sp),
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp).entrance(entrance, 220).pressable(onClick = { openClock(ctx, apps) }),
                )
            }
            Text(
                "${tick.timeLeft} left today".uppercase(),
                style = ink(11.sp, Dim, mono = true, tracking = 1.sp),
                modifier = Modifier.padding(top = 4.dp, start = 4.dp).entrance(entrance, 260),
            )

            // until Shell is the home app, the Home button won't bring the user here
            if (!isDefault) {
                Text(
                    "tap to make shell your home app",
                    style = ink(12.sp, accent, mono = true),
                    modifier = Modifier
                        .padding(top = 16.dp, start = 4.dp, end = 120.dp)
                        .pressable(onClick = { requestDefaultHome(ctx) }),
                )
            }

            // only suggest pinning once we know there really are no pins, not while apps are still loading
            if (appsLoaded && state.pinned.isEmpty()) {
                Text(
                    "long-press an app in the drawer to pin it",
                    style = ink(11.sp, Dim, mono = true),
                    modifier = Modifier.padding(top = 16.dp, start = 4.dp, end = 120.dp),
                )
            }

            Spacer(Modifier.weight(1f))

            // the search pill: tap it (or swipe up anywhere) to open the drawer; tapping it also brings the keyboard up.
            // It is as wide as the space left of the first pinned app allows, so the two never overlap.
            SearchPill(
                pillWidth, accent,
                onClick = { drawer.open(focusSearch = true) },
                modifier = Modifier.entrance(entrance, 320),
            )
        }
    }
}


/** Long-press on empty home space: a bare text list, no card. */
@Composable
fun HomeMenu(accent: Color, onShellSettings: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Sea.copy(0.78f))))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
            .windowInsetsPadding(WindowInsets.systemBars),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(Modifier.padding(start = 24.dp, bottom = DOCK_CLEARANCE)) {
            MenuRow("wallpaper", accent) { pickWallpaper(ctx); onDismiss() }
            MenuRow("shell settings", accent) { onShellSettings() }
            MenuRow("system settings", accent) { openSystemSettings(ctx); onDismiss() }
        }
    }
}

@Composable
private fun MenuRow(label: String, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier.pressableRow(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("›", style = ink(18.sp, accent, mono = true))
        Spacer(Modifier.width(12.dp))
        Text(label, style = ink(21.sp))
    }
}


/** Today as a thin line, with a dot where you are between 00:00 and 24:00. Drawn once a minute, no animation. */
@Composable
private fun DayLine(fraction: Float, accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.width(180.dp).height(12.dp)) {
        val y = size.height / 2f
        val x = size.width * fraction.coerceIn(0f, 1f)
        drawLine(Sand.copy(alpha = 0.18f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        drawLine(accent, Offset(0f, y), Offset(x, y), strokeWidth = 1.5.dp.toPx())
        drawCircle(accent, radius = 3.5.dp.toPx(), center = Offset(x, y))
    }
}

/**
 * The way into search from Home: the same › prompt the drawer's search line starts with, so the two read as one
 * thing. The label gives way to a prompt with a cursor when there is little room.
 */
@Composable
private fun SearchPill(width: Dp, accent: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    val label = when {
        width >= 150.dp -> "type to search"
        width >= 84.dp -> "search"
        else -> null
    }
    Box(modifier.height(44.dp), contentAlignment = Alignment.CenterStart) {
        Row(
            Modifier
                .width(width)
                .height(40.dp)
                .clip(shape)
                .background(Sand.copy(alpha = 0.07f))
                .border(1.dp, Hair, shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "Search apps",
                    onClick = onClick,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (label == null) Arrangement.Center else Arrangement.Start,
        ) {
            if (label != null) Spacer(Modifier.width(14.dp))
            Text("\u203A", style = ink(16.sp, accent, mono = true))
            if (label != null) {
                Spacer(Modifier.width(6.dp))
                Text(label, style = ink(11.sp, Dim, mono = true), maxLines = 1)
            } else {
                // no room for a word: the prompt and a cursor still say "type here"
                Spacer(Modifier.width(4.dp))
                Box(Modifier.width(1.5.dp).height(16.dp).background(accent.copy(alpha = 0.8f)))
            }
        }
    }
}
