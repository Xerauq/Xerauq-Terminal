package com.xerauq.xerauqterminal

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.PopupProperties


@Composable
internal fun TerminalDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    pageKey: Any? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val context = LocalContext.current
    val appearance by remember(context) { TerminalAppearanceStore.state(context) }
    val menuScroll = remember(expanded, pageKey) { ScrollState(0) }
    val glassScroll = remember(expanded, pageKey) { ScrollState(0) }
    if (!appearance.glassEnabled) {
        DropdownMenu(
            expanded = expanded, onDismissRequest = onDismissRequest,
            modifier = modifier, scrollState = menuScroll
        ) {
            key(pageKey) { content() }
        }
        return
    }
    if (!expanded) return


    val host = LocalView.current
    val palette = terminalPalette(appearance)
    val flags = (host.rootView.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
    val secure = flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    val backdrop = remember(host, secure) { GlassLocalBackdrop(host, secure, cornerDp = 8f, dimAlpha = 0) }
    DisposableEffect(backdrop) { onDispose { backdrop.release() } }
    val shape = RoundedCornerShape(8.dp)
    val maxHeight = (LocalConfiguration.current.screenHeightDp - 32).coerceIn(100, 400).dp
    val maxWidth = (LocalConfiguration.current.screenWidthDp - 16).coerceIn(112, 320).dp
    val opacity = (100 - appearance.glassTransparency.coerceIn(0, 70)) / 100f

    DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(max = maxWidth).heightIn(max = maxHeight),
        scrollState = menuScroll, shape = shape, containerColor = Color.Transparent,
        tonalElevation = 0.dp, shadowElevation = 0.dp,
        properties = PopupProperties(
            focusable = true, dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        CompositionLocalProvider(LocalContentColor provides palette.text) {
            Box(
                Modifier.widthIn(max = maxWidth).heightIn(max = (maxHeight - 16.dp).coerceAtLeast(84.dp))
                    .clip(shape).border(1.dp, palette.text.copy(alpha = 0.18f), shape)
            ) {
                AndroidView(
                    factory = { backdrop }, modifier = Modifier.matchParentSize(),
                    update = { it.update(appearance.glassBlurRadius, 0, palette.surface.toArgb(), appearance.theme) })
                Box(Modifier.matchParentSize().background(palette.surface.copy(alpha = opacity)))
                Column(
                    Modifier.widthIn(min = 112.dp).width(IntrinsicSize.Max)
                        .verticalScroll(glassScroll)
                ) {
                    key(pageKey) { content() }
                }
            }
        }
    }
}
