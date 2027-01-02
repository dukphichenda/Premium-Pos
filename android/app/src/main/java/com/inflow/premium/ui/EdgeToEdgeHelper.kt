package com.inflow.premium.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.inflow.premium.R
import kotlin.math.max
import kotlin.math.min

object EdgeToEdgeHelper {

    fun apply(
        activity: AppCompatActivity,
        rootView: View,
        topContentView: View?,
        topScrimView: View?,
        bottomNavContainer: View?,
        bottomScrimView: View?,
        scrollableView: View? = null,
        fabView: View? = null,
        extraTopDp: Int = 8,
        extraBottomScrollDp: Int = 100,
        keepBottomDockAboveIme: Boolean = false
    ) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        val isDark = ThemeHelper.isNightMode(activity)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val initialScrollPadTop = scrollableView?.paddingTop ?: 0
        val initialScrollBottomMargin = (scrollableView?.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        var lastTopInset = 0
        var lastImeBottom = 0

        fun scrollFocusedIntoView(sv: View) {
            val focused = activity.currentFocus ?: return
            if (!focused.isAttachedToWindow) return
            val svLoc = IntArray(2)
            val fLoc = IntArray(2)
            sv.getLocationOnScreen(svLoc)
            focused.getLocationOnScreen(fLoc)
            val dockClearance = if (keepBottomDockAboveIme && lastImeBottom > 0) {
                val dock = bottomNavContainer
                val dockVisibleH = if (dock != null && dock.height > 0) (dock.height - dock.paddingBottom).coerceAtLeast(dp(84)) else dp(104)
                dockVisibleH + dp(12)
            } else {
                dp(18)
            }
            val visibleBottom = svLoc[1] + sv.height - dockClearance
            val visibleTop = svLoc[1] + sv.paddingTop + dp(12)
            val focusedBottom = fLoc[1] + focused.height
            val focusedTop = fLoc[1]
            val deltaY = when {
                focusedBottom > visibleBottom -> focusedBottom - visibleBottom + dp(16)
                focusedTop < visibleTop -> focusedTop - visibleTop - dp(12)
                else -> 0
            }
            if (deltaY != 0) {
                when (sv) {
                    is androidx.core.widget.NestedScrollView -> sv.smoothScrollBy(0, deltaY)
                    is android.widget.ScrollView -> sv.smoothScrollBy(0, deltaY)
                    else -> {
                        val rect = Rect(0, 0, focused.width, focused.height + dp(28))
                        focused.requestRectangleOnScreen(rect, false)
                    }
                }
            }
        }

        if (scrollableView != null) {
            rootView.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
                if (newFocus != null && lastImeBottom > 0) {
                    scrollableView.postDelayed({ scrollFocusedIntoView(scrollableView) }, 80)
                }
            }
        }

        fun syncFloatingTopMetrics(topInset: Int) {
            val headerBottom = topContentView?.height?.takeIf { it > 0 } ?: 0
            topScrimView?.let { v ->
                val lp = v.layoutParams
                val targetH = if (topContentView != null) {
                    max(topInset + dp(52), headerBottom + dp(10))
                } else {
                    topInset + dp(22)
                }
                if (lp.height != targetH) {
                    lp.height = targetH
                    v.layoutParams = lp
                }
            }
            if (topContentView != null && scrollableView != null && headerBottom > 0) {
                val desiredTop = max(initialScrollPadTop, headerBottom + dp(6))
                if (scrollableView.paddingTop != desiredTop) {
                    scrollableView.setPadding(
                        scrollableView.paddingLeft,
                        desiredTop,
                        scrollableView.paddingRight,
                        scrollableView.paddingBottom
                    )
                }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, windowInsets ->
            val sysBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())

            val topInset = sysBars.top
            val bottomInset = navBars.bottom
            val imeBottom = imeInsets.bottom
            val isImeVisible = imeBottom > 0
            lastTopInset = topInset
            lastImeBottom = imeBottom

            topContentView?.setPadding(
                topContentView.paddingLeft,
                topInset + dp(extraTopDp),
                topContentView.paddingRight,
                topContentView.paddingBottom
            )

            bottomNavContainer?.let { dock ->
                if (keepBottomDockAboveIme) {
                    dock.visibility = View.VISIBLE
                    dock.setPadding(
                        dock.paddingLeft,
                        dock.paddingTop,
                        dock.paddingRight,
                        if (isImeVisible) imeBottom + dp(6) else (bottomInset * 0.85f).toInt() + dp(12)
                    )
                } else {
                    dock.visibility = if (isImeVisible) View.GONE else View.VISIBLE
                    dock.setPadding(
                        dock.paddingLeft,
                        dock.paddingTop,
                        dock.paddingRight,
                        (bottomInset * 0.85f).toInt() + dp(12)
                    )
                }
            }

            bottomScrimView?.let { v ->
                if (keepBottomDockAboveIme) {
                    v.visibility = View.VISIBLE
                    val lp = v.layoutParams
                    val dockVisibleH = bottomNavContainer?.let { d ->
                        if (d.height > 0) (d.height - d.paddingBottom).coerceAtLeast(dp(84)) else dp(104)
                    } ?: dp(104)
                    val targetH = if (isImeVisible) {
                        imeBottom + dockVisibleH + dp(18)
                    } else {
                        bottomInset + dp(104)
                    }
                    if (lp.height != targetH) {
                        lp.height = targetH
                        v.layoutParams = lp
                    }
                } else {
                    v.visibility = if (isImeVisible) View.GONE else View.VISIBLE
                    val lp = v.layoutParams
                    val targetH = bottomInset + dp(104)
                    if (lp.height != targetH) {
                        lp.height = targetH
                        v.layoutParams = lp
                    }
                }
            }

            scrollableView?.let { sv ->
                val lp = sv.layoutParams as? ViewGroup.MarginLayoutParams
                val targetMarginBottom = if (isImeVisible) imeBottom else initialScrollBottomMargin
                if (lp != null && lp.bottomMargin != targetMarginBottom) {
                    lp.bottomMargin = targetMarginBottom
                    sv.layoutParams = lp
                }
                val targetScrollPadBottom = if (isImeVisible) {
                    if (keepBottomDockAboveIme) {
                        val dockVisibleH = bottomNavContainer?.let { d ->
                            if (d.height > 0) (d.height - d.paddingBottom).coerceAtLeast(dp(84)) else dp(104)
                        } ?: dp(104)
                        dockVisibleH + dp(16)
                    } else {
                        dp(24)
                    }
                } else {
                    bottomInset + dp(extraBottomScrollDp)
                }
                sv.setPadding(
                    sv.paddingLeft,
                    if (topContentView == null) topInset + dp(extraTopDp) else sv.paddingTop,
                    sv.paddingRight,
                    targetScrollPadBottom
                )
                if (isImeVisible) {
                    sv.postDelayed({ scrollFocusedIntoView(sv) }, 90)
                }
            }

            syncFloatingTopMetrics(topInset)

            fabView?.let { fab ->
                val lp = fab.layoutParams as? ViewGroup.MarginLayoutParams
                val targetMargin = bottomInset + dp(96)
                if (lp != null && lp.bottomMargin != targetMargin) {
                    lp.bottomMargin = targetMargin
                    fab.layoutParams = lp
                }
            }

            windowInsets
        }
        topContentView?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncFloatingTopMetrics(lastTopInset)
        }
        ViewCompat.requestApplyInsets(rootView)

        if (topScrimView != null && scrollableView != null) {
            installTopStatusBlur(topScrimView, scrollableView)
        }
        if (bottomNavContainer != null && scrollableView != null) {
            val navCapsule = bottomNavContainer.findViewById<View>(R.id.navCapsulePill)
            val navBlurBackdrop = bottomNavContainer.findViewById<View>(R.id.navBlurBackdrop)
            if (navCapsule != null && navBlurBackdrop != null) {
                installBottomNavBlur(navCapsule, navBlurBackdrop, scrollableView)
            }
        }
    }

    private fun currentScrollOffset(v: View): Int {
        return if (v is androidx.recyclerview.widget.RecyclerView) {
            v.computeVerticalScrollOffset()
        } else {
            v.scrollY
        }
    }

    private fun isDescendantOf(possibleChild: View, ancestor: View): Boolean {
        var cur: android.view.ViewParent? = possibleChild.parent
        while (cur is View) {
            if (cur === ancestor) return true
            cur = cur.getParent()
        }
        return false
    }

    private fun resolveCaptureTarget(scrollableView: View): View {
        // ScrollView / NestedScrollView store scroll offset in mScrollY without shifting child.top,
        // so View.draw(canvas) would otherwise render scrollY=0; drawing child(0) with its window
        // location reflects the exact scrolled content underneath the overlay.
        if ((scrollableView is android.widget.ScrollView || scrollableView is androidx.core.widget.NestedScrollView) &&
            scrollableView is ViewGroup &&
            scrollableView.childCount > 0
        ) {
            return scrollableView.getChildAt(0)
        }
        return scrollableView
    }

    /**
     * Real-time frosted glass blur behind the floating bottom navigation capsule.
     * On Android 12+ (API 31+), uses a zero-CPU, hardware-accelerated GPU RenderNode +
     * RenderEffect.createBlurEffect() updated every scroll frame at 60/120 FPS.
     * Falls back to an ultra-light single-pass software blur on API 24–30.
     */
    private fun installBottomNavBlur(navCapsule: View, blurBackdrop: View, scrollableView: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            installGpuBlurOverlay(
                overlayView = blurBackdrop,
                scrollableView = scrollableView,
                layoutWatchView = navCapsule,
                isPill = true,
                blurRadiusHalfRes = 12f
            )
            return
        }
        val scale = 0.125f
        var needsBlur = true
        var lastScrollY = Int.MIN_VALUE
        var lastBlurMs = 0L
        var smallBmp: Bitmap? = null
        var outBmp: Bitmap? = null
        var outDrawable: BitmapDrawable? = null
        var cachedTintSh = -1
        var cachedTintDark: Boolean? = null
        var smallPixels: IntArray? = null
        var tempPixels: IntArray? = null
        val settleRunnable = Runnable {
            if (blurBackdrop.isAttachedToWindow && blurBackdrop.isShown) {
                needsBlur = true
                blurBackdrop.postInvalidateOnAnimation()
            }
        }

        val shapeMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }
        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        }
        val pillRect = RectF()
        val backdropLoc = IntArray(2)
        val targetLoc = IntArray(2)

        fun updateNavBlurDrawable() {
            val w = blurBackdrop.width
            val h = blurBackdrop.height
            if (w <= 0 || h <= 0 || scrollableView.width <= 0 || scrollableView.height <= 0) return

            val sw = max(10, (w * scale).toInt())
            val sh = max(8, (h * scale).toInt())

            val sb = smallBmp?.takeIf { it.width == sw && it.height == sh }
                ?: Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { smallBmp = it }
            val ob = outBmp?.takeIf { it.width == sw && it.height == sh }
                ?: Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { outBmp = it }

            val target = resolveCaptureTarget(scrollableView)
            blurBackdrop.getLocationInWindow(backdropLoc)
            target.getLocationInWindow(targetLoc)
            val dx = (targetLoc[0] - backdropLoc[0]).toFloat()
            val dy = (targetLoc[1] - backdropLoc[1]).toFloat()

            val isDark = ThemeHelper.isNightMode(blurBackdrop.context)
            val c = Canvas(sb)
            c.drawColor(Color.parseColor(if (isDark) "#0B1220" else "#F8FAFC"))
            c.save()
            c.scale(scale, scale)
            c.translate(dx, dy)
            c.clipRect(-dx, -dy, -dx + w, -dy + h)
            target.draw(c)
            c.restore()

            val len = sw * sh
            val pix = smallPixels?.takeIf { it.size == len } ?: IntArray(len).also { smallPixels = it }
            val tmp = tempPixels?.takeIf { it.size == len } ?: IntArray(len).also { tempPixels = it }
            sb.getPixels(pix, 0, sw, 0, 0, sw, sh)
            boxBlurPass(pix, tmp, sw, sh, radius = 3)
            sb.setPixels(pix, 0, sw, 0, 0, sw, sh)

            val outCanvas = Canvas(ob)
            outCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            pillRect.set(0f, 0f, sw.toFloat(), sh.toFloat())
            outCanvas.drawRoundRect(pillRect, sh / 2f, sh / 2f, shapeMaskPaint)
            outCanvas.drawBitmap(sb, 0f, 0f, filterPaint)

            if (cachedTintSh != sh || cachedTintDark != isDark) {
                cachedTintSh = sh
                cachedTintDark = isDark
                tintPaint.shader = if (isDark) {
                    LinearGradient(
                        0f, 0f, 0f, sh.toFloat(),
                        intArrayOf(
                            Color.argb(144, 22, 32, 48),
                            Color.argb(122, 15, 23, 36)
                        ),
                        null,
                        Shader.TileMode.CLAMP
                    )
                } else {
                    LinearGradient(
                        0f, 0f, 0f, sh.toFloat(),
                        intArrayOf(
                            Color.argb(136, 255, 255, 255),
                            Color.argb(110, 246, 248, 252)
                        ),
                        null,
                        Shader.TileMode.CLAMP
                    )
                }
            }
            outCanvas.drawRect(0f, 0f, sw.toFloat(), sh.toFloat(), tintPaint)

            val existing = outDrawable
            if (existing == null || existing.bitmap !== ob) {
                val created = BitmapDrawable(blurBackdrop.resources, ob)
                outDrawable = created
                blurBackdrop.background = created
            } else {
                blurBackdrop.invalidate()
            }
        }

        scrollableView.viewTreeObserver.addOnScrollChangedListener {
            val curY = currentScrollOffset(scrollableView)
            if (curY != lastScrollY) {
                lastScrollY = curY
                needsBlur = true
                blurBackdrop.removeCallbacks(settleRunnable)
                blurBackdrop.postDelayed(settleRunnable, 150L)
                blurBackdrop.postInvalidateOnAnimation()
            }
        }
        scrollableView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> needsBlur = true }
        navCapsule.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> needsBlur = true }
        blurBackdrop.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> needsBlur = true }

        blurBackdrop.viewTreeObserver.addOnPreDrawListener {
            if (needsBlur && blurBackdrop.isAttachedToWindow && blurBackdrop.isShown) {
                val now = SystemClock.uptimeMillis()
                if (now - lastBlurMs >= 140L) {
                    needsBlur = false
                    lastBlurMs = now
                    try {
                        updateNavBlurDrawable()
                    } catch (_: Throwable) {
                    }
                }
            }
            true
        }
    }

    /**
     * Real-time frosted blur across the status bar region.
     * Uses GPU RenderNode + RenderEffect on API 31+ for silky-smooth 60/120 FPS scrolling.
     */
    private fun installTopStatusBlur(topScrimView: View, scrollableView: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            installGpuBlurOverlay(
                overlayView = topScrimView,
                scrollableView = scrollableView,
                layoutWatchView = null,
                isPill = false,
                blurRadiusHalfRes = 10f
            )
            return
        }
        val scale = 0.125f
        var needsBlur = true
        var lastScrollY = Int.MIN_VALUE
        var lastBlurMs = 0L
        var smallBmp: Bitmap? = null
        var outBmp: Bitmap? = null
        var outDrawable: BitmapDrawable? = null
        var cachedTintSh = -1
        var cachedTintDark: Boolean? = null
        var cachedMaskSh = -1
        var smallPixels: IntArray? = null
        var tempPixels: IntArray? = null
        val settleRunnable = Runnable {
            if (topScrimView.isAttachedToWindow && topScrimView.isShown) {
                needsBlur = true
                topScrimView.postInvalidateOnAnimation()
            }
        }

        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val tintPaint = Paint()
        val maskPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        val scrimLoc = IntArray(2)
        val targetLoc = IntArray(2)

        fun updateBlurDrawable() {
            val w = topScrimView.width
            val h = topScrimView.height
            if (w <= 0 || h <= 0 || scrollableView.width <= 0 || scrollableView.height <= 0) return

            val sw = max(6, (w * scale).toInt())
            val sh = max(6, (h * scale).toInt())

            val sb = smallBmp?.takeIf { it.width == sw && it.height == sh }
                ?: Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { smallBmp = it }
            val ob = outBmp?.takeIf { it.width == sw && it.height == sh }
                ?: Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { outBmp = it }

            val target = resolveCaptureTarget(scrollableView)
            topScrimView.getLocationInWindow(scrimLoc)
            target.getLocationInWindow(targetLoc)
            val dx = (targetLoc[0] - scrimLoc[0]).toFloat()
            val dy = (targetLoc[1] - scrimLoc[1]).toFloat()

            val isDark = ThemeHelper.isNightMode(topScrimView.context)
            val c = Canvas(sb)
            c.drawColor(Color.parseColor(if (isDark) "#0B1220" else "#F8FAFC"))
            c.save()
            c.scale(scale, scale)
            c.translate(dx, dy)
            c.clipRect(-dx, -dy, -dx + w, -dy + h)
            target.draw(c)
            c.restore()

            val len = sw * sh
            val pix = smallPixels?.takeIf { it.size == len } ?: IntArray(len).also { smallPixels = it }
            val tmp = tempPixels?.takeIf { it.size == len } ?: IntArray(len).also { tempPixels = it }
            sb.getPixels(pix, 0, sw, 0, 0, sw, sh)
            boxBlurPass(pix, tmp, sw, sh, radius = 3)
            sb.setPixels(pix, 0, sw, 0, 0, sw, sh)

            val outCanvas = Canvas(ob)
            outCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            outCanvas.drawBitmap(sb, 0f, 0f, filterPaint)

            if (cachedTintSh != sh || cachedTintDark != isDark) {
                cachedTintSh = sh
                cachedTintDark = isDark
                val r = if (isDark) 11 else 248
                val g = if (isDark) 18 else 250
                val b = if (isDark) 32 else 252
                tintPaint.shader = LinearGradient(
                    0f, 0f, 0f, sh.toFloat(),
                    intArrayOf(
                        Color.argb(216, r, g, b),
                        Color.argb(165, r, g, b),
                        Color.argb(72, r, g, b),
                        Color.argb(0, r, g, b)
                    ),
                    floatArrayOf(0f, 0.42f, 0.76f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            outCanvas.drawRect(0f, 0f, sw.toFloat(), sh.toFloat(), tintPaint)

            if (cachedMaskSh != sh) {
                cachedMaskSh = sh
                maskPaint.shader = LinearGradient(
                    0f, 0f, 0f, sh.toFloat(),
                    intArrayOf(
                        Color.argb(252, 0, 0, 0),
                        Color.argb(215, 0, 0, 0),
                        Color.argb(138, 0, 0, 0),
                        Color.argb(62, 0, 0, 0),
                        Color.argb(16, 0, 0, 0),
                        Color.argb(0, 0, 0, 0)
                    ),
                    floatArrayOf(0f, 0.28f, 0.52f, 0.74f, 0.90f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            outCanvas.drawRect(0f, 0f, sw.toFloat(), sh.toFloat(), maskPaint)

            val existing = outDrawable
            if (existing == null || existing.bitmap !== ob) {
                val created = BitmapDrawable(topScrimView.resources, ob)
                outDrawable = created
                topScrimView.background = created
            } else {
                topScrimView.invalidate()
            }
        }

        scrollableView.viewTreeObserver.addOnScrollChangedListener {
            val curY = currentScrollOffset(scrollableView)
            if (curY != lastScrollY) {
                lastScrollY = curY
                needsBlur = true
                topScrimView.removeCallbacks(settleRunnable)
                topScrimView.postDelayed(settleRunnable, 150L)
                topScrimView.postInvalidateOnAnimation()
            }
        }
        scrollableView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            needsBlur = true
        }
        topScrimView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            needsBlur = true
        }

        topScrimView.viewTreeObserver.addOnPreDrawListener {
            if (needsBlur && topScrimView.isAttachedToWindow && topScrimView.isShown) {
                val now = SystemClock.uptimeMillis()
                if (now - lastBlurMs >= 140L) {
                    needsBlur = false
                    lastBlurMs = now
                    try {
                        updateBlurDrawable()
                    } catch (_: Throwable) {
                    }
                }
            }
            true
        }
    }

    /**
     * Hardware-accelerated 60/120 FPS frosted backdrop blur using RenderNode + RenderEffect (API 31+).
     * Zero CPU pixel readback, zero box-blur loops, half-resolution GPU shader with full clipRect culling.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun installGpuBlurOverlay(
        overlayView: View,
        scrollableView: View,
        layoutWatchView: View?,
        isPill: Boolean,
        blurRadiusHalfRes: Float
    ) {
        if (isDescendantOf(overlayView, scrollableView)) return

        val scale = 0.5f
        val pad = 18
        val blurNode = RenderNode(if (isPill) "NavCapsuleGpuBlur" else "TopStatusGpuBlur").apply {
            setClipToBounds(true)
            setRenderEffect(
                RenderEffect.createBlurEffect(
                    blurRadiusHalfRes,
                    blurRadiusHalfRes,
                    Shader.TileMode.CLAMP
                )
            )
        }

        var needsRecord = true
        var isRecording = false
        var lastNodeW = -1
        var lastNodeH = -1
        var lastScrollY = Int.MIN_VALUE
        var cachedH = -1
        var cachedDark: Boolean? = null
        val overlayLoc = IntArray(2)
        val targetLoc = IntArray(2)

        val glazePaint = Paint()
        val maskPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }

        if (isPill) {
            overlayView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width > 0 && view.height > 0) {
                        outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                    }
                }
            }
            overlayView.clipToOutline = true
        }

        fun ensureShaders(h: Int, isDark: Boolean) {
            if (cachedH == h && cachedDark == isDark) return
            cachedH = h
            cachedDark = isDark
            if (isPill) {
                glazePaint.shader = if (isDark) {
                    LinearGradient(
                        0f, 0f, 0f, h.toFloat(),
                        intArrayOf(
                            Color.argb(144, 22, 32, 48),
                            Color.argb(122, 15, 23, 36)
                        ),
                        null,
                        Shader.TileMode.CLAMP
                    )
                } else {
                    LinearGradient(
                        0f, 0f, 0f, h.toFloat(),
                        intArrayOf(
                            Color.argb(136, 255, 255, 255),
                            Color.argb(110, 246, 248, 252)
                        ),
                        null,
                        Shader.TileMode.CLAMP
                    )
                }
            } else {
                val r = if (isDark) 11 else 248
                val g = if (isDark) 18 else 250
                val b = if (isDark) 32 else 252
                glazePaint.shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(
                        Color.argb(216, r, g, b),
                        Color.argb(165, r, g, b),
                        Color.argb(72, r, g, b),
                        Color.argb(0, r, g, b)
                    ),
                    floatArrayOf(0f, 0.42f, 0.76f, 1f),
                    Shader.TileMode.CLAMP
                )
                maskPaint.shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(
                        Color.argb(252, 0, 0, 0),
                        Color.argb(215, 0, 0, 0),
                        Color.argb(138, 0, 0, 0),
                        Color.argb(62, 0, 0, 0),
                        Color.argb(16, 0, 0, 0),
                        Color.argb(0, 0, 0, 0)
                    ),
                    floatArrayOf(0f, 0.28f, 0.52f, 0.74f, 0.90f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        val blurDrawable = object : Drawable() {
            override fun draw(canvas: Canvas) {
                val w = bounds.width()
                val h = bounds.height()
                if (w <= 0 || h <= 0) return
                val isDark = ThemeHelper.isNightMode(overlayView.context)
                ensureShaders(h, isDark)

                if (!canvas.isHardwareAccelerated || !blurNode.hasDisplayList()) {
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glazePaint)
                    return
                }

                if (isPill) {
                    canvas.save()
                    canvas.scale(1f / scale, 1f / scale)
                    canvas.translate(-pad.toFloat(), -pad.toFloat())
                    canvas.drawRenderNode(blurNode)
                    canvas.restore()
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glazePaint)
                } else {
                    val saved = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
                    canvas.save()
                    canvas.scale(1f / scale, 1f / scale)
                    canvas.translate(-pad.toFloat(), -pad.toFloat())
                    canvas.drawRenderNode(blurNode)
                    canvas.restore()
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glazePaint)
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
                    canvas.restoreToCount(saved)
                }
            }

            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(colorFilter: ColorFilter?) {}
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
        overlayView.background = blurDrawable

        fun recordBlurNode() {
            if (isRecording) return
            val w = overlayView.width
            val h = overlayView.height
            if (w <= 0 || h <= 0 || scrollableView.width <= 0 || scrollableView.height <= 0) return
            if (!overlayView.isHardwareAccelerated) return

            val nodeW = max(12, (w * scale).toInt() + pad * 2)
            val nodeH = max(12, (h * scale).toInt() + pad * 2)
            if (lastNodeW != nodeW || lastNodeH != nodeH) {
                lastNodeW = nodeW
                lastNodeH = nodeH
                blurNode.setPosition(0, 0, nodeW, nodeH)
            }

            val target = resolveCaptureTarget(scrollableView)
            overlayView.getLocationInWindow(overlayLoc)
            target.getLocationInWindow(targetLoc)
            val dx = (targetLoc[0] - overlayLoc[0]).toFloat()
            val dy = (targetLoc[1] - overlayLoc[1]).toFloat()
            val isDark = ThemeHelper.isNightMode(overlayView.context)
            val baseBg = if (isDark) 0xFF0B1220.toInt() else 0xFFF8FAFC.toInt()
            val padFull = pad / scale

            isRecording = true
            try {
                val rc = blurNode.beginRecording(nodeW, nodeH)
                try {
                    rc.drawColor(baseBg)
                    rc.save()
                    rc.translate(pad.toFloat(), pad.toFloat())
                    rc.scale(scale, scale)
                    rc.translate(dx, dy)
                    rc.clipRect(-dx - padFull, -dy - padFull, -dx + w + padFull, -dy + h + padFull)
                    target.draw(rc)
                    rc.restore()
                } finally {
                    blurNode.endRecording()
                }
            } catch (_: Throwable) {
                // Keep previous valid display list on any transient layout frame
            } finally {
                isRecording = false
            }
        }

        val markDirty = Runnable {
            needsRecord = true
            overlayView.invalidate()
        }

        val scrollListener = ViewTreeObserver.OnScrollChangedListener {
            val curY = currentScrollOffset(scrollableView)
            if (curY != lastScrollY) {
                lastScrollY = curY
                needsRecord = true
                overlayView.invalidate()
            }
        }

        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (overlayView.isAttachedToWindow && overlayView.isShown && !isRecording) {
                if (needsRecord || scrollableView.isDirty) {
                    needsRecord = false
                    recordBlurNode()
                }
            }
            true
        }

        scrollableView.viewTreeObserver.addOnScrollChangedListener(scrollListener)
        scrollableView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> markDirty.run() }
        layoutWatchView?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> markDirty.run() }
        overlayView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> markDirty.run() }
        overlayView.viewTreeObserver.addOnPreDrawListener(preDrawListener)

        overlayView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                needsRecord = true
                v.invalidate()
            }

            override fun onViewDetachedFromWindow(v: View) {
                blurNode.discardDisplayList()
            }
        })
    }

    private fun boxBlurPass(pix: IntArray, tmp: IntArray, w: Int, h: Int, radius: Int) {
        if (radius <= 0 || w <= 1 || h <= 1) return
        val div = radius * 2 + 1
        // Horizontal pass
        for (y in 0 until h) {
            val rowOff = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -radius..radius) {
                val c = pix[rowOff + min(w - 1, max(0, k))]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            for (x in 0 until w) {
                tmp[rowOff + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val addIdx = min(w - 1, x + radius + 1)
                val remIdx = max(0, x - radius)
                val cAdd = pix[rowOff + addIdx]
                val cRem = pix[rowOff + remIdx]
                rSum += ((cAdd ushr 16) and 0xFF) - ((cRem ushr 16) and 0xFF)
                gSum += ((cAdd ushr 8) and 0xFF) - ((cRem ushr 8) and 0xFF)
                bSum += (cAdd and 0xFF) - (cRem and 0xFF)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -radius..radius) {
                val c = tmp[min(h - 1, max(0, k)) * w + x]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            for (y in 0 until h) {
                pix[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val addIdx = min(h - 1, y + radius + 1)
                val remIdx = max(0, y - radius)
                val cAdd = tmp[addIdx * w + x]
                val cRem = tmp[remIdx * w + x]
                rSum += ((cAdd ushr 16) and 0xFF) - ((cRem ushr 16) and 0xFF)
                gSum += ((cAdd ushr 8) and 0xFF) - ((cRem ushr 8) and 0xFF)
                bSum += (cAdd and 0xFF) - (cRem and 0xFF)
            }
        }
    }

    fun applySimpleLightStatus(activity: AppCompatActivity, rootView: View) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        val isDark = ThemeHelper.isNightMode(activity)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }
}
