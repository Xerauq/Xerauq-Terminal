package com.xerauq.xerauqterminal

import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.function.Consumer
import kotlin.math.roundToInt

internal enum class GlassBlurMode { NATIVE, LOCAL, PREPARING, UNAVAILABLE }

internal val LocalGlassBlurMode = compositionLocalOf { GlassBlurMode.UNAVAILABLE }

// Only SSH/SFTP provide a nonzero value, measured from the actual action row.
internal val LocalRemoteFooterSpace = compositionLocalOf { 0.dp }

private class GlassComposeView(context: Context, override val window: Window) :
    AbstractComposeView(context), DialogWindowProvider {
    private var body by mutableStateOf<@Composable () -> Unit>({})
    @Composable
    override fun Content() {
        body()
    }

    fun setContent(content: @Composable () -> Unit) {
        body = content
    }
}

private class RemoteMeasureGuard {
    private var laidOutHeight = 0
    private var laidOutWidth = 0
    private var laidOutIme = false
    private var laidOutFrame = Rect()

    fun recordLayout(width: Int, height: Int, ime: Boolean, frame: Rect) {
        laidOutWidth = width
        laidOutHeight = height
        laidOutIme = ime
        laidOutFrame.set(frame)
    }

    fun cap(width: Int, proposedHeight: Int, ime: Boolean, frame: Rect): Int {

        return if (ime && laidOutIme && laidOutHeight > 0 && width == laidOutWidth &&
            frame == laidOutFrame
        ) minOf(proposedHeight, laidOutHeight) else proposedHeight
    }
}

@Composable
internal fun TerminalWindowDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    stableKeyboardLayout: Boolean = false,
    dismissButton: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val appearance by remember(context) { TerminalAppearanceStore.state(context) }
    val hostView = LocalView.current
    var nativeFailed by remember(hostView, appearance.glassEnabled) { mutableStateOf(false) }
    if (!appearance.glassEnabled || nativeFailed) {

        if (stableKeyboardLayout) {
            RemoteRegularDialog(onDismissRequest, title, text, confirmButton, dismissButton)
        } else {
            AlertDialog(
                onDismissRequest = onDismissRequest, confirmButton = confirmButton,
                dismissButton = dismissButton, title = title, text = text
            )
        }
        return
    }

    val parent = rememberCompositionContext()
    val currentAppearance by rememberUpdatedState(appearance)
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val currentTitle by rememberUpdatedState(title)
    val currentText by rememberUpdatedState(text)
    val currentConfirm by rememberUpdatedState(confirmButton)
    val currentCancel by rememberUpdatedState(dismissButton)
    val widthPx = ((LocalConfiguration.current.screenWidthDp - 48).coerceIn(160, 480) *
            hostView.resources.displayMetrics.density).roundToInt()

    DisposableEffect(hostView, parent, widthPx, stableKeyboardLayout) {
        val dialog = object : Dialog(hostView.context, android.R.style.Theme_Material_Panel) {
            // Like Compose Dialog, dismissal is a request. Busy ADB/Logcat can veto it.
            override fun cancel() {
                currentDismiss()
            }
        }
        val window = checkNotNull(dialog.window)
        val density = hostView.resources.displayMetrics.density
        val backdrop = GradientDrawable().apply {
            cornerRadius = 28f * density
            setColor(terminalPalette(currentAppearance).surface.toArgb())
        }
        window.setBackgroundDrawable(backdrop)
        window.setGravity(Gravity.CENTER)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.16f)

        if (!stableKeyboardLayout || Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val hostFlags = (hostView.rootView.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
        if (hostFlags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        val localBackdrop = GlassLocalBackdrop(hostView, hostFlags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        val composeView = GlassComposeView(hostView.context, window).apply {
            id = View.generateViewId()
            setViewTreeLifecycleOwner(hostView.findViewTreeLifecycleOwner())
            setViewTreeViewModelStoreOwner(hostView.findViewTreeViewModelStoreOwner())
            setViewTreeSavedStateRegistryOwner(hostView.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(parent)
            setContent {
                val mode = GlassWindowEffect(window, backdrop, localBackdrop, currentAppearance, stableKeyboardLayout)
                CompositionLocalProvider(LocalGlassBlurMode provides mode) {
                    GlassDialogContent(
                        currentTitle, currentText, currentConfirm, currentCancel,
                        transparentFooter = stableKeyboardLayout
                    )
                }
            }
        }
        try {

            val layers = object : FrameLayout(hostView.context) {
                private val guard = RemoteMeasureGuard()
                private val visibleFrame = Rect()
                private var lastMeasureLog = ""
                private var measureLogCount = 0

                private fun keyboardVisible(): Boolean =
                    ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    var effectiveHeightSpec = heightMeasureSpec
                    if (stableKeyboardLayout) {
                        getWindowVisibleDisplayFrame(visibleFrame)
                        val ime = keyboardVisible()
                        val incoming = View.MeasureSpec.getSize(heightMeasureSpec)
                        val mode = View.MeasureSpec.getMode(heightMeasureSpec)
                        if (mode != View.MeasureSpec.UNSPECIFIED) {
                            val cap = guard.cap(
                                View.MeasureSpec.getSize(widthMeasureSpec),
                                incoming, ime, visibleFrame
                            )
                            if (cap < incoming) {
                                effectiveHeightSpec = View.MeasureSpec.makeMeasureSpec(cap, mode)
                            }
                        }

                        val message = "measure ime=$ime rawH=$incoming effectiveH=" +
                                "${View.MeasureSpec.getSize(effectiveHeightSpec)} laidOutH=$height mode=$mode " +
                                "frame=${visibleFrame.toShortString()}"
                        if (message != lastMeasureLog && measureLogCount < 100) {
                            lastMeasureLog = message
                            measureLogCount++
                            Log.i("XerauqRemoteInput", message)
                        }
                    }

                    composeView.measure(widthMeasureSpec, effectiveHeightSpec)
                    val w = composeView.measuredWidth
                    val h = composeView.measuredHeight
                    setMeasuredDimension(w, h)
                    localBackdrop.measure(
                        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                    )
                }

                override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                    super.onLayout(changed, left, top, right, bottom)
                    if (stableKeyboardLayout) {
                        getWindowVisibleDisplayFrame(visibleFrame)
                        guard.recordLayout(right - left, bottom - top, keyboardVisible(), visibleFrame)
                    }
                }
            }.apply {
                addView(
                    localBackdrop, FrameLayout.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT
                    )
                )
                addView(
                    composeView, FrameLayout.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            dialog.setContentView(layers)
            if (stableKeyboardLayout && Build.VERSION.SDK_INT >= 30) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                window.attributes = window.attributes.apply {
                    setFitInsetsTypes(
                        WindowInsets.Type.systemBars() or
                                WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
                    )
                    setFitInsetsIgnoringVisibility(false)
                }
            }
            dialog.show()
            window.setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)

        } catch (_: WindowManager.BadTokenException) {
            nativeFailed = true
        }
        onDispose {
            dialog.dismiss()
            composeView.disposeComposition()
            localBackdrop.release()
        }
    }
}

@Composable
private fun GlassWindowEffect(
    window: Window,
    backdrop: GradientDrawable,
    localBackdrop: GlassLocalBackdrop,
    appearance: TerminalAppearance,
    stableKeyboardLayout: Boolean
): GlassBlurMode {
    val available = remember(window) { mutableStateOf(false) }
    DisposableEffect(window) {
        if (Build.VERSION.SDK_INT >= 31) {
            val manager = window.windowManager
            val listener = Consumer<Boolean> { available.value = it }
            available.value = manager.isCrossWindowBlurEnabled
            manager.addCrossWindowBlurEnabledListener(listener)
            onDispose { manager.removeCrossWindowBlurEnabledListener(listener) }
        } else {
            onDispose { }
        }
    }
    val enabled = available.value
    val requested = appearance.glassBlurRadius.coerceIn(0, 150)
    val transparency = appearance.glassTransparency.coerceIn(0, 70)
    val alpha = ((100 - transparency) * 255 / 100f).roundToInt()
    val tintColor = terminalPalette(appearance).surface.toArgb()
    val useLocal = !enabled && requested > 0
    val localReady = useLocal && localBackdrop.ready
    val failed = localBackdrop.failed
    val updateWindow: () -> Unit = {
        localBackdrop.update(if (useLocal) requested else 0, alpha, tintColor, appearance.theme)
        backdrop.setColor((tintColor and 0x00FFFFFF) or ((if (useLocal && localBackdrop.ready) 0 else alpha) shl 24))
        window.setDimAmount(0.16f)
        if (Build.VERSION.SDK_INT >= 31) {
            window.setBackgroundBlurRadius(if (enabled) requested else 0)
        }
    }
    if (stableKeyboardLayout) {
        DisposableEffect(window, requested, alpha, tintColor, useLocal, localReady, enabled, appearance.theme) {
            updateWindow()
            onDispose { }
        }
    } else {
        SideEffect { updateWindow() }
    }
    return when {
        enabled -> GlassBlurMode.NATIVE
        localReady -> GlassBlurMode.LOCAL
        useLocal && !failed -> GlassBlurMode.PREPARING
        else -> GlassBlurMode.UNAVAILABLE
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlassDialogContent(
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)?,
    transparentFooter: Boolean = false
) {

    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxWidth()
            .then(if (transparentFooter) Modifier.clip(shape) else Modifier)
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f), shape)
            .padding(
                start = 24.dp, top = 24.dp, end = 24.dp,
                bottom = if (transparentFooter) 0.dp else 24.dp
            )
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
        }
        Spacer(Modifier.height(16.dp))
        if (transparentFooter) {
            RemoteTransparentActions(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                gap = 20.dp,
                bottomInset = 24.dp,
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = text, confirmButton = confirmButton, dismissButton = dismissButton
            )
        } else {
            Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
                }
            }
            Spacer(Modifier.height(20.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)
            ) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteRegularDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)?
) {
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding()
    ) {
        Surface(
            shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, top = 24.dp, end = 24.dp)) {
                CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                    ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                }
                Spacer(Modifier.height(16.dp))
                RemoteTransparentActions(
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                    gap = 24.dp,
                    bottomInset = 24.dp,
                    textColor = AlertDialogDefaults.textContentColor,
                    text = text, confirmButton = confirmButton, dismissButton = dismissButton
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteTransparentActions(
    modifier: Modifier,
    gap: Dp,
    bottomInset: Dp,
    textColor: androidx.compose.ui.graphics.Color,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)?
) {
    SubcomposeLayout(modifier) { constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val insetPx = bottomInset.roundToPx().coerceIn(0, childConstraints.maxHeight)
        val actionConstraints = childConstraints.copy(
            maxHeight = if (childConstraints.hasBoundedHeight)
                childConstraints.maxHeight - insetPx else childConstraints.maxHeight
        )
        val actions = subcompose("actions") {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                dismissButton?.invoke()
                confirmButton()
            }
        }.single().measure(actionConstraints)
        val reserve = (actions.height + insetPx).toDp() + gap
        val body = subcompose("form") {
            CompositionLocalProvider(
                LocalRemoteFooterSpace provides reserve,
                LocalContentColor provides textColor
            ) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
            }
        }.single().measure(childConstraints)
        val width = maxOf(body.width, actions.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = maxOf(body.height, actions.height + insetPx).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            body.placeRelative(0, 0)
            actions.placeRelative(width - actions.width, height - actions.height - insetPx)
        }
    }
}
