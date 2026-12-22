package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.SmallShape
import com.perkus.imagoedit.ui.theme.TranslucentGray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val CAROUSEL_H = 128.dp
private val GAP = 8.dp
private val TILE_W = 136.dp
private val IMAGE_H = 84.dp // картинка плитки: 408×252 px в drawable-xxhdpi
private val LABEL_H = CAROUSEL_H - GAP * 2 - IMAGE_H // подпись в одну строку: картинка видна целиком
private val LABEL_PAD = 4.dp

/** Of [tiles] (corrections, effects): full-width, slides in from the bottom; [onPick] — a tile tapped. Keep it composed: images are decoded off the main thread at
the first opening and kept, so opening and scrolling don't stutter; the scroll position is kept too */
@Composable
internal fun <T> ToolCarousel(
    shown: Boolean, tiles: List<T>, modifier: Modifier,
    title: (T) -> Int, image: (T) -> Int, onPick: (T) -> Unit, changed: (T) -> Boolean = { false }
) {
    val res = LocalResources.current
    var images by remember { mutableStateOf<List<ImageBitmap>?>(null) }
    val scroll = rememberLazyListState()
    if (shown && images == null) LaunchedEffect(Unit) { images = withContext(Dispatchers.IO) { tiles.map { ImageBitmap.imageResource(res, image(it)) } } }
    AnimatedVisibility(shown, modifier, PANEL_IN, PANEL_OUT) {
        val pulse = if (tiles.any(changed)) rememberInfiniteTransition(label = "Corrections").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "Glow"
        ) else null
        // Its scrolling takes the presses: they don't reach the press-outside layer under it
        LazyRow(Modifier.toolPanel().fillMaxWidth().height(CAROUSEL_H).background(BarBg), scroll, PaddingValues(GAP), horizontalArrangement = Arrangement.spacedBy(GAP),
            overscrollEffect = null) {
            itemsIndexed(tiles) { i, t -> CarouselTile(title(t), images?.get(i), pulse?.takeIf { changed(t) }) { onPick(t) } }
        }
    }
}

/** A two-line title takes the image's bottom: the image keeps its scale, cut below */
@Composable
private fun CarouselTile(title: Int, image: ImageBitmap?, pulse: State<Float>?, onClick: () -> Unit) =
    Column(Modifier.width(TILE_W).fillMaxHeight().clip(SmallShape).border(1.dp, TranslucentGray, SmallShape).plainClickable(onClick)) {
        val base = Modifier.fillMaxWidth().weight(1f)
        val area = if (pulse == null) base else base.drawWithCache {
            val radius = 12.dp.toPx()
            val center = Offset(size.width - radius, radius)
            val amber = Color(0xFFFFC52E)
            val glow = Brush.radialGradient(
                0f to Color(0xFFFFE990), 0.5f to amber, 0.68f to amber.copy(alpha = 0.18f),
                1f to amber.copy(alpha = 0f), center = center, radius = radius
            )
            onDrawWithContent {
                drawContent()
                val strength = pulse.value
                scale(0.7f + 0.3f * strength, pivot = center) {
                    drawCircle(glow, radius, center, alpha = 0.8f + 0.2f * strength)
                }
            }
        }
        if (image != null) Image(image, null, area, alignment = Alignment.TopCenter, contentScale = ContentScale.Crop) else Spacer(area)
        TileTitle(stringResource(title), Modifier.fillMaxWidth().heightIn(min = LABEL_H).padding(LABEL_PAD))
    }

/** Up to two lines, each centered, 1 dp apart, broken only at spaces: the first takes the most words that fit; a line too wide ends in an ellipsis */
@Composable
private fun TileTitle(text: String, modifier: Modifier) {
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = 13.sp, lineHeight = 16.sp))
    val measurer = rememberTextMeasurer()
    val width = with(LocalDensity.current) { (TILE_W - LABEL_PAD * 2).roundToPx() }
    val lines = remember(text, style, width) {
        val words = text.split(' ')
        var k = words.size
        while (k > 1 && measurer.measure(words.take(k).joinToString(" "), style).size.width > width) k--
        listOf(words.take(k), words.drop(k)).filter { it.isNotEmpty() }.map { it.joinToString(" ") }
    }
    Column(modifier, Arrangement.spacedBy(1.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        lines.forEach { Text(it, color = Color.White, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style) }
    }
}
