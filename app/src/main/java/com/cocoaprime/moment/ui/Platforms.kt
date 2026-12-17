package com.cocoaprime.moment.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.state.GridStep
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.PlatformCard

// Draw-phase motion keeps layout, the active ID and hit targets independent of the animation clock.
@Composable
internal fun Modifier.lift(focused: Boolean): Modifier {
    val zoom by animateFloatAsState(if (focused) 1.024f else 1f, tween(112), label = "focus")
    return graphicsLayer { scaleX = zoom; scaleY = zoom }
}

@Composable
internal fun Modifier.arrive(target: Any?, section: Any? = null, step: GridStep? = GridStep.DOWN): Modifier {
    val direction = remember(target, section) { step }
    val progress = remember(target, section) { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(140)) }
    return graphicsLayer {
        val remaining = 1f - progress.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
        alpha = 1f - .16f * remaining
        val distance = 16.dp.toPx() * remaining
        when (direction) {
            GridStep.DOWN -> translationY = distance
            GridStep.UP -> translationY = -distance
            GridStep.RIGHT, GridStep.NEXT -> translationX = distance
            GridStep.LEFT, GridStep.PREVIOUS -> translationX = -distance
            null -> Unit
        }
    }
}

private val palette = listOf(
    Color(0xFF94ADFF), Color(0xFFFFAA91), Color(0xFFC5A5FF), Color(0xFF86DFFF),
    Color(0xFFFFD582), Color(0xFF71DECB), Color(0xFFFFA5CA),
)

private val PlatformCard.tint get() = if (key == "all") Seafoam
    else palette[Math.floorMod(platform?.ordinal ?: key.hashCode(), palette.size)]

@Composable
internal fun PlatformTile(card: PlatformCard, focused: Boolean, enabled: Boolean, modifier: Modifier, tap: () -> Unit) {
    val tone = card.tint
    val edge = RoundedCornerShape(14.dp)
    Box(modifier.lift(focused).semantics { selected = focused }
        .then(if (focused) Modifier.border(3.dp, Seafoam, edge) else Modifier)
        .padding(5.dp).clip(RoundedCornerShape(10.dp))
        .background(Brush.linearGradient(listOf(Graphite, tone.copy(alpha = .24f))))
        .clickable(enabled = enabled, role = Role.Button, onClick = tap)) {
        Canvas(Modifier.matchParentSize()) {
            val origin = Offset(size.width * .96f, size.height * .13f)
            val radius = size.minDimension * .52f
            repeat(5) { ring ->
                drawCircle(tone.copy(alpha = .24f - .034f * ring), radius * (.4f + .18f * ring),
                    origin, style = Stroke(radius * .09f))
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 10.dp)) {
            Text(card.platform?.short ?: if (card.serverId == null) "ALL" else "RoMM",
                Modifier.weight(1f), fontWeight = FontWeight.Black, color = tone,
                fontSize = 28.sp, lineHeight = 30.sp, letterSpacing = (-1).sp, maxLines = 1)
            Text(card.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 18.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (card.remote > 0) "${card.local} local · ${card.remote} RoMM"
                else if (card.local == 1) "1 game" else "${card.local} games",
                color = Silver, fontSize = 11.5.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun PlatformPreview(model: MomentViewModel, card: PlatformCard, open: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 330.dp * LocalDensity.current.fontScale
        val panel = if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(panel.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box((if (compact) Modifier.height(105.dp) else Modifier.weight(1f)).fillMaxWidth()
                .arrive(model.homeIndex, step = LocalMenu.current.navigator.grid?.movement).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(
                    card.tint.copy(alpha = .27f), Graphite, Ink))), contentAlignment = Alignment.Center) {
                val spread = (card.samples.size - 1) / 2f
                card.samples.forEachIndexed { i, id ->
                    val game = model.localAt(id)
                    val record = if (game == null) model.sampleRemote(id) else null
                    val offset = i - spread
                    key(id) {
                        Box(Modifier.fillMaxHeight(.76f).aspectRatio(.72f).graphicsLayer {
                            translationX = offset * size.width * .81f
                            rotationZ = offset * 7f
                        }.clip(RoundedCornerShape(7.dp)).background(Graphite)) {
                            Cover(model, game, record, game?.title ?: record?.title.orEmpty(), card.title, true)
                        }
                    }
                }
            }
            Text(card.title, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 31.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(when {
                model.browser?.online == true -> "${card.local} local   ·   ${card.remote} on RoMM"
                card.remote > 0 -> "${card.local} local   ·   ${card.remote} cached"
                else -> "${card.local} on device"
            }, color = Silver)
            Button(open, enabled = model.gridEnabled, shape = RoundedCornerShape(9.dp),
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Open library", fontWeight = FontWeight.Bold) }
        }
    }
}
