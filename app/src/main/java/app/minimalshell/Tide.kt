package app.minimalshell

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Row
import android.os.PowerManager
import android.content.Context
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearOutSlowInEasing
import kotlinx.coroutines.delay
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// "Pearls": the clock is the hero on the left; pinned apps are strung like pearls on a wavy thread down the right
// edge, where the thumb rests. The thread is also the day: it fills with colour from the top (midnight) down to
// the current time, with a small bead where you are. Everything is drawn once and then sits still. The only motion
// is a short entrance each time Home comes back on screen, so it costs no battery while you look at it.

// ---------- entrance ----------

private const val ENTRANCE_MS = 1000

/** The same choreography, played faster when you only stepped out for a moment. */
private const val QUICK_ENTRANCE_MS = 450

// The wave: a ring of light sweeping out from the bottom-right corner along the growth lines, then a long rest.
private const val PING_FIRST_MS = 350L
private const val PING_MS = 2600
private const val PING_GAP_MS = 13_000L

/**
 * One short staggered entrance for the whole Home screen. A single animation drives every element; each element
 * picks its own slice of it with [phase], so adding an element costs nothing extra.
 */
@Stable
class Entrance(private val scope: CoroutineScope) {
    private val progress = Animatable(0f)
    private var job: Job? = null

    /** The wave: 0 = just born at the corner, 1 = gone. It rests at 1, so nothing is drawn while it is idle. */
    val ping = Animatable(1f)

    /** Plays the entrance from the start. Call it whenever Home becomes visible. */
    fun play(quick: Boolean = false, alive: Boolean = false) {
        job?.cancel()
        job = scope.launch {
            // a child of this job, so it stops with it the moment Home leaves the screen
            if (alive) launch { pingLoop() }
            progress.snapTo(0f)
            progress.animateTo(1f, tween(if (quick) QUICK_ENTRANCE_MS else ENTRANCE_MS, easing = LinearEasing))
        }
    }

    fun cancel() {
        job?.cancel()
        scope.launch { ping.snapTo(1f) } // never leave a half-drawn ring frozen on screen
    }

    private suspend fun pingLoop() {
        delay(PING_FIRST_MS)
        while (true) {
            ping.snapTo(0f)
            ping.animateTo(1f, tween(PING_MS, easing = LinearOutSlowInEasing))
            delay(PING_GAP_MS)
        }
    }

    /** Safety net: if [play] never ran, show everything instead of leaving the screen blank. */
    fun showNow() {
        if (job == null) scope.launch { progress.snapTo(1f) }
    }

    /** 0..1 for an element that starts [delayMs] into the entrance and takes [durationMs] to arrive. */
    fun phase(delayMs: Int, durationMs: Int = 380): Float =
        FastOutSlowInEasing.transform(((progress.value * ENTRANCE_MS - delayMs) / durationMs).coerceIn(0f, 1f))
}

/** Fades the element in while it rises a few dp into place. The animation is read while drawing, so nothing recomposes. */
fun Modifier.entrance(entrance: Entrance, delayMs: Int, rise: Dp = 14.dp): Modifier =
    graphicsLayer {
        val p = entrance.phase(delayMs)
        alpha = p
        translationY = (1f - p) * rise.toPx()
    }

/**
 * Whether ambient motion may run right now: the user left it on, battery saver is off, and the system's
 * "remove animations" (animator duration scale 0) is not set. Re-checked each time Home comes back.
 */
@Composable
fun rememberAliveMotion(enabled: Boolean): Boolean {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(motionAllowed(ctx)) }
    LifecycleResumeEffect(Unit) {
        allowed = motionAllowed(ctx)
        onPauseOrDispose { }
    }
    return enabled && allowed
}

private fun motionAllowed(ctx: Context): Boolean {
    val saver = ctx.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    val scale = android.provider.Settings.Global.getFloat(
        ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
    )
    return !saver && scale > 0f
}

// ---------- the clock ----------

/**
 * The time as a pair of huge, thin numbers: the hour in the foreground colour on top, the minutes below in the accent.
 * The hour is always two digits ("09") so the pair keeps the same shape all day.
 */
@Composable
fun StackedClock(time: String, accent: Color, modifier: Modifier = Modifier, compact: Boolean = false) {
    val hours = time.substringBefore(':').padStart(2, '0')
    val minutes = time.substringAfter(':')
    // TalkBack reads the time as one thing ("10:45"), not as two separate numbers
    val spoken = modifier.clearAndSetSemantics { contentDescription = time }
    if (compact) {
        // short screens (a phone on its side): one line, so the clock never crowds the rest of Home
        val small = ink(64.sp, weight = FontWeight.Light, tracking = (-2).sp)
        Row(spoken, verticalAlignment = Alignment.CenterVertically) {
            RollingText(hours, small)
            Text(":", style = small.copy(color = accent))
            RollingText(minutes, small.copy(color = accent))
        }
    } else {
        val style = ink(120.sp, weight = FontWeight.Light, tracking = (-5).sp).copy(
            lineHeight = 100.sp,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        )
        Column(spoken) {
            RollingText(hours, style)
            RollingText(minutes, style.copy(color = accent))
        }
    }
}

/** When the value changes, the old digits roll up and away while the new ones rise into place. */
@Composable
private fun RollingText(value: String, style: TextStyle) {
    AnimatedContent(
        targetState = value,
        transitionSpec = {
            (slideInVertically(tween(420, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(300)))
                .togetherWith(slideOutVertically(tween(320, easing = FastOutSlowInEasing)) { -it / 2 } + fadeOut(tween(200)))
                // no clipping: the big thin digits are taller than their line box
                .using(SizeTransform(clip = false))
        },
        label = "digits",
    ) { v -> Text(v, style = style, maxLines = 1, softWrap = false) }
}
