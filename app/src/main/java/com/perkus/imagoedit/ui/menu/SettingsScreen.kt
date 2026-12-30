package com.perkus.imagoedit.ui.menu

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perkus.imagoedit.BuildConfig
import com.perkus.imagoedit.R
import com.perkus.imagoedit.data.AppSettings
import com.perkus.imagoedit.data.Feedback
import com.perkus.imagoedit.data.IntOption
import com.perkus.imagoedit.ui.common.AppDialog
import com.perkus.imagoedit.ui.common.AppIcons
import com.perkus.imagoedit.ui.common.AppSlider
import com.perkus.imagoedit.ui.common.AppSwitch
import com.perkus.imagoedit.ui.common.AppTitle
import com.perkus.imagoedit.ui.common.Bar
import com.perkus.imagoedit.ui.common.CenteredDialog
import com.perkus.imagoedit.ui.common.DialogButton
import com.perkus.imagoedit.ui.common.DialogCard
import com.perkus.imagoedit.ui.common.IconBtn
import com.perkus.imagoedit.ui.common.LocalFrame
import com.perkus.imagoedit.ui.common.MenuItem
import com.perkus.imagoedit.ui.common.MenuList
import com.perkus.imagoedit.ui.common.Popover
import com.perkus.imagoedit.ui.common.anchored
import com.perkus.imagoedit.ui.common.dismissOnPress
import com.perkus.imagoedit.ui.common.doubleTapped
import com.perkus.imagoedit.ui.common.rememberBounds
import com.perkus.imagoedit.ui.common.trackBounds
import com.perkus.imagoedit.ui.theme.BtnGray
import com.perkus.imagoedit.ui.theme.LinkBlue
import com.perkus.imagoedit.ui.theme.ScreenBg
import com.perkus.imagoedit.ui.theme.SideBarBg
import com.perkus.imagoedit.ui.theme.SmallShape

private const val GITHUB_URL = "https://github.com/Perkus007/ImagoEdit"
private const val TELEGRAM_URL = "https://t.me/Perkus_Live"
private val DONATIONS = listOf(
    "Bitcoin (BTC)" to "bc1q7wvwc7hdw4qhnj0xfxach7hp5d6mls7q885mm4",
    "Ethereum" to "0x6B1F94654724e8472c8ACd08C0fF48C5bD8ac540",
    "GRAM (TON)" to "UQDcPWrL3_jEEYQV_4SVRmfvHchsmIoC8pIDJ-CSTy5_6h5T",
    "SOL (Solana)" to "5VatikQKyBaRyYcQQQGPKwtoB4nkfoxf7MWxNWyBn58J",
    "USDT (TON)" to "UQDcPWrL3_jEEYQV_4SVRmfvHchsmIoC8pIDJ-CSTy5_6h5T",
    "USDT (TRX)" to "TJR4DT2fvfZfms9kg8u1Ci7xUXdpVtLzkd",
    "BNB (BSC)" to "0x6B1F94654724e8472c8ACd08C0fF48C5bD8ac540",
    "TRON (TRX)" to "TJR4DT2fvfZfms9kg8u1Ci7xUXdpVtLzkd"
)

private const val COPYRIGHT = "© 2026 Perkus"
private const val LICENSE_NAME = "GPL-3.0-or-later"
private const val LICENSE_URL = "https://www.gnu.org/licenses/gpl-3.0.html"

// Third-party code, fonts and icons in the APK: their notices ship with the binary (texts: res/values/licenses.xml)
private val NOTICES = listOf(
    "libjpeg-turbo" to R.string.notice_libjpeg_turbo,
    "libwebp, libyuv" to R.string.notice_bsd3,
    "libavif" to R.string.notice_libavif,
    "dav1d" to R.string.notice_dav1d,
    "avif-coder" to R.string.notice_avif_coder,
    "Eigen" to R.string.notice_eigen,
    "Fonts: Caveat, Handjet, Tiny5" to R.string.notice_ofl,
    "Icons: Lucide, Feather" to R.string.notice_lucide,
    "AndroidX, Jetpack Compose, Kotlin, kotlinx.coroutines; Rust: std, tealdust, maroontree, hpvca, hpvcd, pic-scale, yuv, moxcms, gainforge, bytemuck, num-traits, thiserror, anyhow, libc, log, jni, ndk-sys; font: Roboto Slab" to R.string.notice_apache
)

// Тег (= R.string.language_tag его папки), флаг, название на самом языке; "en" — по умолчанию (values/). Индонезийский: папка values-in (её ищет Android)
private val LANGUAGES = listOf(
    Triple("en", "🇬🇧", "English"), Triple("id", "🇮🇩", "Bahasa Indonesia"), Triple("ms", "🇲🇾", "Bahasa Melayu"), Triple("de", "🇩🇪", "Deutsch"),
    Triple("es", "🇪🇸", "Español"), Triple("fr", "🇫🇷", "Français"), Triple("pl", "🇵🇱", "Polski"), Triple("pt-BR", "🇧🇷", "Português (Brasil)"),
    Triple("pt-PT", "🇵🇹", "Português (Portugal)"), Triple("tr", "🇹🇷", "Türkçe"), Triple("kk", "🇰🇿", "Қазақ тілі"), Triple("ru", "🇷🇺", "Русский"),
    Triple("uk", "🇺🇦", "Українська"), Triple("hi", "🇮🇳", "हिन्दी"), Triple("ja", "🇯🇵", "日本語"), Triple("zh-CN", "🇨🇳", "简体中文"), Triple("ko", "🇰🇷", "한국어")
)

private val TICKER_W = 100.dp // адреса начинаются с одной линии
private val LinkStyles = TextLinkStyles(SpanStyle(color = LinkBlue))

/** Over the menu: the grid scroll is kept */
@Composable
fun SettingsScreen(uiTextSize: IntOption, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val settings = remember(context) { AppSettings(context) }
    var vibration by remember(settings) { mutableStateOf(settings.vibration) }
    var sounds by remember { mutableStateOf(Feedback.sounds) }
    var showLicense by remember { mutableStateOf(false) }
    var showNotices by remember { mutableStateOf(false) }
    var languageMenu by remember { mutableStateOf<Rect?>(null) } // opener's bounds while open
    BackHandler(languageMenu != null) { languageMenu = null }

    // Own Box: Surface's propagates min constraints, the popover would stretch to the screen
    Surface(Modifier.fillMaxSize()) {
        Box {
            // The strings in use, not the locale: Android may resolve a locale to another folder (zh-TW → values/, pt-AO → values-pt-rPT)
            val language = stringResource(R.string.language_tag).let { tag -> LANGUAGES.firstOrNull { it.first == tag } } ?: LANGUAGES.first()
            Column(Modifier.fillMaxSize()) {
                Bar {
                    IconBtn(AppIcons.Cancel, onClick = onClose)
                    AppTitle()
                    AppTitle(text = "${BuildConfig.VERSION_NAME} · $COPYRIGHT")
                }
                // No stretch overscroll: it resamples the layer, text pixels shift
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState(), overscrollEffect = null).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        LinkText(LinkAnnotation.Url(GITHUB_URL, LinkStyles), "GitHub")
                        LinkText(LinkAnnotation.Url(TELEGRAM_URL, LinkStyles), "Telegram")
                        val languageBounds = rememberBounds()
                        Text(stringResource(R.string.language), Modifier.weight(1f), fontSize = 16.sp, textAlign = TextAlign.End)
                        DialogButton("${language.second} ${language.third}", BtnGray, Modifier.trackBounds(languageBounds)) { languageMenu = languageBounds.rect }
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_text_size), Modifier.doubleTapped(uiTextSize) { uiTextSize.value = uiTextSize.default }, fontSize = 16.sp)
                        // Keep pointer input stable while the surrounding font scale changes.
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density)) {
                            AppSlider(
                                uiTextSize.value,
                                { if (it != uiTextSize.value) uiTextSize.value = it },
                                uiTextSize.range,
                                Modifier.weight(1f).height(32.dp)
                            )
                        }
                        SwitchRow(stringResource(R.string.vibration), vibration) { vibration = it; settings.vibration = it }
                        SwitchRow(stringResource(R.string.sounds), sounds) { sounds = it; Feedback.sounds = it }
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        LinkText(LinkAnnotation.Clickable("license", LinkStyles) { showLicense = true }, LICENSE_NAME, "${stringResource(R.string.license)} ")
                        LinkText(LinkAnnotation.Clickable("notices", LinkStyles) { showNotices = true }, stringResource(R.string.third_party))
                    }
                    HorizontalDivider()
                    var expanded by remember { mutableStateOf(false) }
                    val angle = animateFloatAsState(if (expanded) 0f else 180f, label = "supportChevron")
                    Row(
                        Modifier.align(Alignment.CenterHorizontally).clickable(interactionSource = null, indication = null) { expanded = !expanded }.padding(8.dp),
                        Arrangement.spacedBy(8.dp), Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.support_developer), fontSize = 16.sp)
                        Icon(AppIcons.ChevronUp, null, Modifier.size(24.dp).graphicsLayer { rotationZ = angle.value })
                    }
                    AnimatedVisibility(expanded) {
                        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                            DONATIONS.forEach { [ticker, address] -> CoinRow(ticker, address) { context.copyToClipboard(ticker, address) } }
                        }
                    }
                }
            }
            // Popover's press-outside layer, permanent (see dismissOnPress)
            Box(Modifier.fillMaxSize().dismissOnPress { languageMenu = null })
            val anchor = languageMenu
            if (anchor != null) LanguageMenu(anchor, language.first, settings, LocalActivity.current) { languageMenu = null }
        }
    }

    if (showLicense) AppDialog(LICENSE_NAME, { showLicense = false }, borderColor = SideBarBg) {
        Text(stringResource(R.string.license_desc), fontSize = 14.sp, textAlign = TextAlign.Center)
        LinkText(LinkAnnotation.Url(LICENSE_URL, LinkStyles), "gnu.org/licenses/gpl-3.0")
    }

    // Lazy by paragraph: the whole text is a long layout on a budget device
    if (showNotices) CenteredDialog({ showNotices = false }) {
        DialogCard(stringResource(R.string.info_title), Modifier.fillMaxWidth(), borderColor = SideBarBg) {
            val res = LocalResources.current
            val notices = remember(LocalConfiguration.current) { NOTICES.map { [name, id] -> name to res.getString(id).split("\n\n") } }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp), overscrollEffect = null) {
                notices.forEach { [name, paragraphs] ->
                    item { Text(name, Modifier.padding(top = 8.dp), fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                    items(paragraphs) { Text(it, fontSize = 12.sp) }
                }
            }
        }
    }
}

@Composable
private fun LanguageMenu(anchor: Rect, selectedTag: String, settings: AppSettings, activity: Activity?, onDismiss: () -> Unit) {
    Popover(anchor, onDismiss, Modifier.anchored(anchor, LocalFrame.current) { a, w, _ -> Offset(a.right - w, 0f) }) {
        MenuList(Modifier.fillMaxHeight()) {
            LANGUAGES.forEach { [tag, flag, name] ->
                MenuItem(name, tag == selectedTag, onClick = {
                    onDismiss()
                    // Applied on Activity creation (withAppLanguage)
                    if (tag != selectedTag) { settings.language = tag; activity?.recreate() }
                }) { Text(flag, fontSize = 20.sp) }
            }
        }
    }
}

@Composable
private fun CoinRow(ticker: String, address: String, onCopy: () -> Unit) =
    Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
        Text(ticker, Modifier.width(TICKER_W).fillMaxHeight().border(1.5.dp, BtnGray, SmallShape).wrapContentHeight(Alignment.CenterVertically).padding(vertical = 4.dp), fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(address, Modifier.weight(1f).fillMaxHeight().background(ScreenBg, SmallShape).clickable(onClick = onCopy).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    }

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.toggleable(checked, onValueChange = onChange), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Text(label, fontSize = 16.sp)
        AppSwitch(checked)
    }

@Composable
private fun LinkText(link: LinkAnnotation, text: String, prefix: String = "") =
    Text(buildAnnotatedString { append(prefix); withLink(link) { append(text) } }, fontSize = 14.sp)

/** Android 13+ confirms the copy itself; before — a toast */
@Suppress("UsePropertyAccessSyntax")
internal fun Context.copyToClipboard(label: String, text: String, showToast: Boolean = true, feedback: Boolean = true) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    if (feedback) Feedback.tap()
    if (showToast && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
}
