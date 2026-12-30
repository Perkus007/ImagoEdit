package com.perkus.imagoedit.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.AppFont
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.EnumOption
import com.perkus.imagoedit.data.Fonts
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.BAR_ROOM
import com.perkus.imagoedit.ui.common.InfoDialog
import com.perkus.imagoedit.ui.common.POPOVER_SHAPE
import com.perkus.imagoedit.ui.common.coloredStringResource
import com.perkus.imagoedit.ui.common.consumeTaps
import com.perkus.imagoedit.ui.common.plainClickable
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.scrollbar
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BarBg
import com.perkus.imagoedit.ui.theme.Grey
import com.perkus.imagoedit.ui.theme.SmallShape
import com.perkus.imagoedit.ui.theme.Yellow

private val FONT_LIST_MAX = 500.dp
private val PAD = 8.dp
private val TAB_PAD = 4.dp
private val ITEM_PAD = 4.dp
private val TAB_STYLE = TextStyle(fontSize = 14.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
private val NAME_SP = 16.sp
private val INFO_ICON = 20.dp
private val FONT_ROW_H = 40.dp // одной высоты: на этом стоит полоса прокрутки

/** name is persisted */
enum class FontTab(val title: Int) { System(R.string.fonts_system), User(R.string.fonts_user), Favorites(R.string.fonts_favorites) }

@Stable
class FontPickerState(settings: AppSettings) {
    val tab = EnumOption(settings, "text.tab", FontTab.entries)
    val scroll = FontTab.entries.map { LazyListState() }
}

@Composable
internal fun FontField(s: TextState, onPopup: (OpenPopup?) -> Unit, modifier: Modifier) {
    val bounds = rememberBounds()
    Row(
        modifier.trackBounds(bounds).textPanelField(s) {
            onPopup(slidingPopup(ToolPopup.Font, bounds.rect) { FontPicker(s, it) { onPopup(null) } })
        }.padding(start = 8.dp, end = 4.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterVertically
    ) {
        Text(s.content.font.name, Modifier.weight(1f), Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(AppIcons.ChevronUp, null, Modifier.size(24.dp), Color.White)
    }
}

/** The whole screen's height; slides by [shown] */
@Composable
private fun FontPicker(s: TextState, shown: MutableTransitionState<Boolean>, onDismiss: () -> Unit) {
    val o = s.options
    val tab = o.picker.tab.value
    var info by remember { mutableStateOf(false) }
    val list = when (tab) {
        FontTab.System -> s.fonts.system
        FontTab.User -> s.fonts.user
        FontTab.Favorites -> o.favorites.mapNotNull(s.fonts::byKey)
    }
    AnimatedVisibility(shown, Modifier.fillMaxSize().padding(PANEL_GAP).wrapContentSize(Alignment.Center), PANEL_IN, PANEL_OUT) {
        val [width, tabWidths] = rememberPickerWidths(s.fonts)
        Column(Modifier.width(width).clip(POPOVER_SHAPE).background(BarBg).consumeTaps().padding(vertical = PAD), Arrangement.spacedBy(PAD)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = PAD), Arrangement.spacedBy(PAD)) {
                FontTab.entries.forEach { t ->
                    FontTabBtn(t, t == tab, Modifier.weight(tabWidths[t.ordinal].value), onInfo = { info = true }) { o.picker.tab.value = t }
                }
            }
            val scroll = o.picker.scroll[tab.ordinal]
            LazyColumn(Modifier.weight(1f, fill = false).scrollbar(scroll), scroll, PaddingValues(horizontal = BAR_ROOM)) {
                items(list, { it.key }) { f -> FontItem(f, f.key == s.content.font.key, tab, o) { s.setFont(f); onDismiss() } }
            }
        }
    }
    if (info && shown.targetState) InfoDialog(coloredStringResource(R.string.fonts_user_hint), TextAlign.Center) { info = false }
}

@Composable
private fun FontTabBtn(t: FontTab, on: Boolean, modifier: Modifier, onInfo: () -> Unit, onClick: () -> Unit) = Row(
    modifier.fillMaxHeight().clip(SmallShape)
        .then(if (on) Modifier.background(Color.White) else Modifier.border(1.dp, Grey, SmallShape))
        .plainClickable(onClick).padding(horizontal = if (t == FontTab.User) PAD else TAB_PAD, vertical = TAB_PAD),
    Arrangement.spacedBy(PAD, if (t == FontTab.User) Alignment.End else Alignment.CenterHorizontally), Alignment.CenterVertically
) {
    val color = if (on) Color.Black else Color.White
    Text(stringResource(t.title), Modifier.weight(1f, fill = false), color, style = LocalTextStyle.current.merge(TAB_STYLE))
    if (t == FontTab.User) {
        Icon(AppIcons.Info, null, Modifier.size(INFO_ICON).plainClickable(onInfo), color)
    }
}

@Composable
private fun FontItem(f: AppFont, chosen: Boolean, tab: FontTab, o: TextOptions, onPick: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(FONT_ROW_H).clip(SmallShape)
        .then(if (chosen) Modifier.background(Color.White) else Modifier).plainClickable(onPick).padding(horizontal = ITEM_PAD),
    Arrangement.spacedBy(PAD), Alignment.CenterVertically
) {
    val delete = tab == FontTab.Favorites
    val color = if (chosen) Color.Black else Color.White
    ToolBtn(
        if (delete) AppIcons.Delete else AppIcons.StarFilled,
        tint = if (delete) color else if (f.key in o.favorites) Yellow else Grey,
        indication = null
    ) { o.toggleFavorite(f.key) }
    Text(f.name, Modifier.weight(1f), color, fontSize = NAME_SP,
        fontFamily = remember(f) { f.family() }, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private fun AppFont.family() = FontFamily(Typeface(typeface))

/** A lazy list can't report its width: measured with the Texts' style. All fonts: no jump on another tab */
@Composable
private fun rememberPickerWidths(fonts: Fonts): Pair<Dp, List<Dp>> {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current
    val density = LocalDensity.current
    val titles = FontTab.entries.map { stringResource(it.title) }
    return remember(fonts, titles, style, density) {
        with(density) {
            fun width(text: String, s: TextStyle) = measurer.measure(text, s, softWrap = false).size.width.toDp()
            val tabStyle = style.merge(TAB_STYLE)
            val tabs = FontTab.entries.map { t ->
                val extra = if (t == FontTab.User) PAD * 3 + INFO_ICON else TAB_PAD * 2
                width(titles[t.ordinal], tabStyle) + extra + 1.dp
            }
            val header = tabs.reduce { a, b -> a + b } + PAD * (tabs.size + 1)
            val name = (fonts.system + fonts.user).maxOf { f -> width(f.name, style.copy(fontSize = NAME_SP, fontFamily = f.family())) }
            val list = name + ITEM_PAD * 2 + PANEL_BUTTON_SIZE + PAD + BAR_ROOM * 2 + 1.dp
            maxOf(header, list.coerceAtMost(FONT_LIST_MAX)) to tabs
        }
    }
}
