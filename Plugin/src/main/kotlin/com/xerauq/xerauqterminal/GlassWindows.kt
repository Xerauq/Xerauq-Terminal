package com.xerauq.xerauqterminal

import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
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

@Composable
internal fun TerminalWindowDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    stableKeyboardLayout: Boolean = false,
    dismissButton: (@Composable () -> Unit)? = null,
    floatingActions: Boolean = false,
    properties: DialogProperties = DialogProperties()
) {
    val context = LocalContext.current
    val appearance by remember(context) { TerminalAppearanceStore.state(context) }
    val hostView = LocalView.current
    var nativeFailed by remember(hostView, appearance.glassEnabled) { mutableStateOf(false) }
    if (!appearance.glassEnabled || nativeFailed) {

        if (stableKeyboardLayout || floatingActions) {
            RemoteRegularDialog(
                onDismissRequest,
                title,
                text,
                confirmButton,
                dismissButton,
                compactFooter = floatingActions,
                properties = properties
            )
        } else {
            AlertDialog(
                onDismissRequest = onDismissRequest, confirmButton = confirmButton,
                dismissButton = dismissButton, title = title, text = text,
                properties = properties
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
    val currentProperties by rememberUpdatedState(properties)
    val widthPx = ((LocalConfiguration.current.screenWidthDp - 48).coerceIn(160, 480) *
        hostView.resources.displayMetrics.density).roundToInt()

    DisposableEffect(
        hostView, parent, widthPx, stableKeyboardLayout,
        floatingActions
    ) {
        val dialog = object : ComponentDialog(
            hostView.context,
            android.R.style.Theme_Material_Panel
        ) {
            // Like Compose Dialog, dismissal is a request. Busy operations can veto it.
            override fun cancel() {
                currentDismiss()
            }
        }

        val backCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentProperties.dismissOnBackPress) {
                    currentDismiss()
                }
            }
        }

        dialog.onBackPressedDispatcher.addCallback(backCallback)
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

        @Suppress("DEPRECATION")
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        val hostFlags = (hostView.rootView.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
        val hostSecure = hostFlags and WindowManager.LayoutParams.FLAG_SECURE != 0

        fun updateSecurePolicy(policy: SecureFlagPolicy) {
            val secureWindow =
            hostSecure ||
            policy == SecureFlagPolicy.SecureOn

            val currentlySecure =
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

            if (secureWindow != currentlySecure) {
                if (secureWindow) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }

        updateSecurePolicy(currentProperties.securePolicy)

        fun updateDismissPolicy() {
            dialog.setCanceledOnTouchOutside(
                currentProperties.dismissOnClickOutside
            )

            dialog.setCancelable(
                currentProperties.dismissOnBackPress ||
                currentProperties.dismissOnClickOutside
            )
        }

        updateDismissPolicy()

        // The backdrop captures only the underlying host, never this dialog.
        val localBackdrop = GlassLocalBackdrop(hostView, hostSecure)
        val composeView = GlassComposeView(hostView.context, window).apply {
            id = View.generateViewId()
            setViewTreeLifecycleOwner(hostView.findViewTreeLifecycleOwner())
            setViewTreeViewModelStoreOwner(hostView.findViewTreeViewModelStoreOwner())
            setViewTreeSavedStateRegistryOwner(hostView.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(parent)
            setContent {
                val securePolicy = currentProperties.securePolicy

                SideEffect {
                    updateDismissPolicy()
                    updateSecurePolicy(securePolicy)
                }

                val mode = GlassWindowEffect(window, backdrop, localBackdrop, currentAppearance, stableKeyboardLayout)
                CompositionLocalProvider(LocalGlassBlurMode provides mode) {
                    GlassDialogContent(
                        currentTitle, currentText, currentConfirm, currentCancel,
                        transparentFooter = stableKeyboardLayout || floatingActions,
                        compactFooter = floatingActions
                    )
                }
            }
        }
        try {

            val layers = object : FrameLayout(hostView.context) {
                private var resizePosted = false

                private var requestedHeightMode =
                WindowManager.LayoutParams.WRAP_CONTENT

                private fun requestHeightMode(mode: Int) {
                    requestedHeightMode = mode

                    if (resizePosted ||
                        window.attributes.height == mode
                    ) {
                        return
                    }

                    resizePosted = true

                    postOnAnimation {
                        resizePosted = false

                        if (!isAttachedToWindow) {
                            return@postOnAnimation
                        }

                        val target = requestedHeightMode

                        if (window.attributes.height != target) {
                            window.setLayout(widthPx, target)
                        }
                    }
                }

                override fun onMeasure(
                    widthMeasureSpec: Int,
                    heightMeasureSpec: Int
                ) {
                    val incomingHeight =
                    View.MeasureSpec.getSize(heightMeasureSpec)

                    val heightMode =
                    View.MeasureSpec.getMode(heightMeasureSpec)

                    var availableHeight = incomingHeight

                    if (stableKeyboardLayout &&
                        Build.VERSION.SDK_INT >= 30
                    ) {
                        val metrics =
                        window.windowManager.currentWindowMetrics

                        val insets =
                        metrics.windowInsets.getInsets(
                            WindowInsets.Type.systemBars() or
                            WindowInsets.Type.displayCutout() or
                            WindowInsets.Type.ime()
                        )

                        availableHeight =
                        (
                            metrics.bounds.height() -
                            insets.top -
                            insets.bottom
                        ).coerceAtLeast(1)
                    }

                    val desiredHeightSpec =
                    if (stableKeyboardLayout &&
                        availableHeight > 0
                    ) {
                        View.MeasureSpec.makeMeasureSpec(
                            availableHeight,
                            View.MeasureSpec.AT_MOST
                        )
                    } else {
                        heightMeasureSpec
                    }

                    composeView.measure(
                        widthMeasureSpec,
                        desiredHeightSpec
                    )

                    val desiredWidth =
                    composeView.measuredWidth

                    val desiredHeight =
                    composeView.measuredHeight

                    val imeVisible =
                    ViewCompat.getRootWindowInsets(this)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true

                    if (stableKeyboardLayout &&
                        Build.VERSION.SDK_INT >= 30
                    ) {
                        val fillsAvailableHeight =
                        desiredHeight >= availableHeight

                        val fillsKeyboardViewport =
                        imeVisible &&
                        incomingHeight > 0 &&
                        desiredHeight >= incomingHeight

                        requestHeightMode(
                            if (fillsAvailableHeight ||
                                fillsKeyboardViewport
                            ) {
                                WindowManager.LayoutParams.MATCH_PARENT
                            } else {
                                WindowManager.LayoutParams.WRAP_CONTENT
                            }
                        )
                    }

                    val w = View.resolveSize(
                        desiredWidth,
                        widthMeasureSpec
                    )

                    val h = when (heightMode) {
                        View.MeasureSpec.EXACTLY ->
                        incomingHeight

                        View.MeasureSpec.AT_MOST ->
                        minOf(
                            desiredHeight,
                            incomingHeight
                        )

                        else ->
                        desiredHeight
                    }

                    setMeasuredDimension(w, h)

                    val viewportHeight =
                    if (stableKeyboardLayout &&
                        availableHeight > 0
                    ) {
                        minOf(h, availableHeight)
                    } else {
                        h
                    }

                    val childWidthSpec =
                    View.MeasureSpec.makeMeasureSpec(
                        w,
                        View.MeasureSpec.EXACTLY
                    )

                    val childHeightSpec =
                    View.MeasureSpec.makeMeasureSpec(
                        viewportHeight,
                        View.MeasureSpec.EXACTLY
                    )

                    composeView.measure(
                        childWidthSpec,
                        childHeightSpec
                    )

                    localBackdrop.measure(
                        childWidthSpec,
                        childHeightSpec
                    )
                }

                override fun onLayout(
                    changed: Boolean,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int
                ) {
                    val w = right - left
                    val h = bottom - top

                    val widthSpec =
                    View.MeasureSpec.makeMeasureSpec(
                        w,
                        View.MeasureSpec.EXACTLY
                    )

                    val heightSpec =
                    View.MeasureSpec.makeMeasureSpec(
                        h,
                        View.MeasureSpec.EXACTLY
                    )

                    composeView.measure(
                        widthSpec,
                        heightSpec
                    )

                    localBackdrop.measure(
                        widthSpec,
                        heightSpec
                    )

                    localBackdrop.layout(0, 0, w, h)
                    composeView.layout(0, 0, w, h)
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

            dialog.show()

            window.setLayout(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT
            )

        } catch (_: WindowManager.BadTokenException) {
            nativeFailed = true
        }
        onDispose {
            backCallback.remove()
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
    transparentFooter: Boolean = false,
    compactFooter: Boolean = false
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
                gap = if (compactFooter) 8.dp else 20.dp,
                bottomInset = if (compactFooter) 4.dp else 24.dp,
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
    dismissButton: (@Composable () -> Unit)?,
    compactFooter: Boolean = false,
    properties: DialogProperties = DialogProperties()
) {
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = properties.dismissOnBackPress,
            dismissOnClickOutside = properties.dismissOnClickOutside,
            securePolicy = properties.securePolicy,
            usePlatformDefaultWidth = properties.usePlatformDefaultWidth,
            decorFitsSystemWindows = false
        ),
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
                    gap = if (compactFooter) 8.dp else 24.dp,
                    bottomInset = if (compactFooter) 4.dp else 24.dp,
                    textColor = AlertDialogDefaults.textContentColor,
                    text = text, confirmButton = confirmButton, dismissButton = dismissButton
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TerminalFloatingWindowBody(
    spacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val footer = LocalRemoteFooterSpace.current
    val footerPixels = with(LocalDensity.current) {
        footer.toPx()
    }

    val original = LocalBringIntoViewSpec.current

    val adjusted = remember(original, footerPixels) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float
            ): Float {
                val available =
                (containerSize - footerPixels).coerceAtLeast(1f)

                return original.calculateScrollDistance(
                    offset,
                    size,
                    available
                )
            }
        }
    }

    val scroll = rememberScrollState()

    CompositionLocalProvider(
        LocalBringIntoViewSpec provides adjusted
    ) {
        Column(
            Modifier.fillMaxWidth()
            .verticalScroll(scroll)
            .padding(bottom = footer),
            verticalArrangement = Arrangement.spacedBy(spacing)
        ) {
            val columnScope = this

            CompositionLocalProvider(
                LocalBringIntoViewSpec provides original
            ) {
                columnScope.content()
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
