package com.inflow.premium.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.inflow.premium.R

object BottomNavHelper {

    enum class NavTab {
        SETTINGS, REPORT, HOME, SO, PRODUCT
    }

    private var pendingAnimateTab: NavTab? = null
    private var lastTabIndex: Int = NavTab.HOME.ordinal

    private fun outlineResFor(tab: NavTab): Int = when (tab) {
        NavTab.SETTINGS -> R.drawable.ic_nav_settings_outline
        NavTab.REPORT -> R.drawable.ic_nav_report_outline
        NavTab.HOME -> R.drawable.ic_nav_home_outline
        NavTab.SO -> R.drawable.ic_nav_so_outline
        NavTab.PRODUCT -> R.drawable.ic_nav_product_outline
    }

    private fun filledResFor(tab: NavTab): Int = when (tab) {
        NavTab.SETTINGS -> R.drawable.ic_nav_settings
        NavTab.REPORT -> R.drawable.ic_nav_report
        NavTab.HOME -> R.drawable.ic_nav_home
        NavTab.SO -> R.drawable.ic_nav_so
        NavTab.PRODUCT -> R.drawable.ic_nav_product
    }

    private class LiquidPillDrawable(
        fillColor: Int,
        strokeColor: Int,
        private val strokeWidthPx: Float
    ) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
        }
        private val rect = RectF()
        private var pillLeft = 0f
        private var pillRight = 0f
        private var pulseScaleX = 1f
        private var pulseScaleY = 1f

        fun setEdges(left: Float, right: Float) {
            if (pillLeft != left || pillRight != right) {
                pillLeft = left
                pillRight = right
                invalidateSelf()
            }
        }

        fun setPulseScale(sx: Float, sy: Float) {
            if (pulseScaleX != sx || pulseScaleY != sy) {
                pulseScaleX = sx
                pulseScaleY = sy
                invalidateSelf()
            }
        }

        override fun draw(canvas: Canvas) {
            val h = bounds.height().toFloat()
            if (h <= 0f || pillRight <= pillLeft) return
            val radius = h / 2f
            val cx = (pillLeft + pillRight) / 2f
            val cy = h / 2f
            val needScale = pulseScaleX != 1f || pulseScaleY != 1f
            if (needScale) {
                canvas.save()
                canvas.scale(pulseScaleX, pulseScaleY, cx, cy)
            }
            rect.set(pillLeft, 0f, pillRight, h)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            val half = strokeWidthPx / 2f
            rect.set(pillLeft + half, half, pillRight - half, h - half)
            canvas.drawRoundRect(rect, (radius - half).coerceAtLeast(0f), (radius - half).coerceAtLeast(0f), strokePaint)
            if (needScale) {
                canvas.restore()
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    fun setup(activity: Activity, navRoot: View, activeTab: NavTab) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && pendingAnimateTab == activeTab) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
        }

        val activeColor = ContextCompat.getColor(activity, R.color.nav_active_tint)
        val inactiveColor = ContextCompat.getColor(activity, R.color.nav_inactive_tint)
        val isDark = ThemeHelper.isNightMode(activity)
        val density = activity.resources.displayMetrics.density

        val capsule = navRoot.findViewById<View>(R.id.navCapsulePill)
        val tabsRow = navRoot.findViewById<View>(R.id.navTabsRow)
        val glassPill = navRoot.findViewById<View>(R.id.navGlassPill)
        val pillDrawable = LiquidPillDrawable(
            fillColor = if (isDark) Color.parseColor("#28FFFFFF") else Color.parseColor("#150F172A"),
            strokeColor = if (isDark) Color.parseColor("#22FFFFFF") else Color.parseColor("#66FFFFFF"),
            strokeWidthPx = 0.75f * density
        )
        glassPill?.background = pillDrawable

        var isAnimatingPill = false
        var activePillAnimator: ValueAnimator? = null
        var activeBounceAnimator: ValueAnimator? = null
        var pendingGlideRunnable: Runnable? = null
        var queuedFromIdx: Int? = null
        var curPillLeft = 0f
        var curPillRight = 0f
        val leadEase = PathInterpolator(0.14f, 1.0f, 0.22f, 1.0f)
        val trailEase = PathInterpolator(0.38f, 0.0f, 0.16f, 1.0f)

        fun tabWidth(): Float {
            val rowW = tabsRow?.width ?: 0
            return if (rowW > 0) rowW / 5f else 0f
        }

        fun applyPillEdges(left: Float, right: Float) {
            curPillLeft = left
            curPillRight = right
            pillDrawable.setEdges(left, right)
        }

        fun snapGlassPill(index: Int) {
            if (glassPill == null) return
            val tabW = tabWidth()
            if (tabW <= 0f) return
            activePillAnimator?.cancel()
            activePillAnimator = null
            isAnimatingPill = false
            pillDrawable.setPulseScale(1f, 1f)
            val left = index * tabW
            applyPillEdges(left, left + tabW)
        }

        fun animateGlassPill(fromIndex: Int, toIndex: Int) {
            if (glassPill == null) return
            val tabW = tabWidth()
            if (tabW <= 0f) return
            val targetLeft = toIndex * tabW
            val targetRight = targetLeft + tabW
            if (fromIndex == toIndex) {
                snapGlassPill(toIndex)
                return
            }
            val startLeft = if (isAnimatingPill && curPillRight > curPillLeft) curPillLeft else fromIndex * tabW
            val startRight = if (isAnimatingPill && curPillRight > curPillLeft) curPillRight else startLeft + tabW
            activePillAnimator?.cancel()
            activeBounceAnimator?.cancel()
            pillDrawable.setPulseScale(1f, 1f)
            isAnimatingPill = true
            val movingRight = targetLeft > startLeft
            val distance = kotlin.math.abs(toIndex - fromIndex).coerceAtLeast(1)
            val durationMs = (300L + (distance - 1) * 40L).coerceAtMost(420L)

            // True liquid-droplet physics rendered directly on canvas: ZERO layout passes, 120 FPS!
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { va ->
                    val u = va.animatedFraction
                    val leadT = leadEase.getInterpolation((u * 1.18f).coerceIn(0f, 1f))
                    val trailT = trailEase.getInterpolation(((u - 0.14f) / 0.86f).coerceIn(0f, 1f))
                    val left = if (movingRight) {
                        startLeft + (targetLeft - startLeft) * trailT
                    } else {
                        startLeft + (targetLeft - startLeft) * leadT
                    }
                    val right = if (movingRight) {
                        startRight + (targetRight - startRight) * leadT
                    } else {
                        startRight + (targetRight - startRight) * trailT
                    }
                    applyPillEdges(left, right)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        isAnimatingPill = false
                        activePillAnimator = null
                        applyPillEdges(targetLeft, targetRight)
                    }
                    override fun onAnimationCancel(animation: Animator) {
                        isAnimatingPill = false
                        activePillAnimator = null
                    }
                })
            }
            activePillAnimator = anim
            anim.start()
        }

        fun syncLandscapeSize() {
            if (capsule == null) return
            val dm = activity.resources.displayMetrics
            val isLandscape = dm.widthPixels > dm.heightPixels
            val targetW = if (isLandscape) {
                (minOf(dm.widthPixels, dm.heightPixels) - (28 * dm.density).toInt())
                    .coerceAtLeast((300 * dm.density).toInt())
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
            val lp = capsule.layoutParams
            if (lp.width != targetW) {
                lp.width = targetW
                capsule.layoutParams = lp
            }
            if (!isAnimatingPill) {
                val snapIdx = queuedFromIdx
                    ?: if (pendingAnimateTab == activeTab) lastTabIndex else activeTab.ordinal
                snapGlassPill(snapIdx)
            }
        }
        syncLandscapeSize()
        navRoot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncLandscapeSize() }
        tabsRow?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!isAnimatingPill) {
                val snapIdx = queuedFromIdx
                    ?: if (pendingAnimateTab == activeTab) lastTabIndex else activeTab.ordinal
                snapGlassPill(snapIdx)
            }
        }

        val tabSettings = navRoot.findViewById<View>(R.id.navTabSettings)
        val ivSettings = navRoot.findViewById<ImageView>(R.id.ivNavSettings)
        val tvSettings = navRoot.findViewById<TextView>(R.id.tvNavSettings)

        val tabReport = navRoot.findViewById<View>(R.id.navTabReport)
        val ivReport = navRoot.findViewById<ImageView>(R.id.ivNavReport)
        val tvReport = navRoot.findViewById<TextView>(R.id.tvNavReport)

        val tabHome = navRoot.findViewById<View>(R.id.navTabHome)
        val ivHome = navRoot.findViewById<ImageView>(R.id.ivNavHome)
        val tvHome = navRoot.findViewById<TextView>(R.id.tvNavHome)

        val tabSo = navRoot.findViewById<View>(R.id.navTabSo)
        val ivSo = navRoot.findViewById<ImageView>(R.id.ivNavSo)
        val tvSo = navRoot.findViewById<TextView>(R.id.tvNavSo)

        val tabProduct = navRoot.findViewById<View>(R.id.navTabProduct)
        val ivProduct = navRoot.findViewById<ImageView>(R.id.ivNavProduct)
        val tvProduct = navRoot.findViewById<TextView>(R.id.tvNavProduct)

        fun styleItem(tab: NavTab, container: View, iv: ImageView, tv: TextView, isActive: Boolean) {
            val c = if (isActive) activeColor else inactiveColor
            container.background = null
            if (isActive) {
                iv.setImageResource(filledResFor(tab))
            } else {
                iv.setImageResource(outlineResFor(tab))
            }
            iv.imageTintList = ColorStateList.valueOf(c)
            tv.setTextColor(c)
            tv.setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
        }

        fun targetViewsFor(tab: NavTab): Triple<View, ImageView, TextView> = when (tab) {
            NavTab.SETTINGS -> Triple(tabSettings, ivSettings, tvSettings)
            NavTab.REPORT -> Triple(tabReport, ivReport, tvReport)
            NavTab.HOME -> Triple(tabHome, ivHome, tvHome)
            NavTab.SO -> Triple(tabSo, ivSo, tvSo)
            NavTab.PRODUCT -> Triple(tabProduct, ivProduct, tvProduct)
        }

        fun applyVisualActiveTab(visualActive: NavTab) {
            for (t in NavTab.values()) {
                val (c, iv, tv) = targetViewsFor(t)
                styleItem(t, c, iv, tv, t == visualActive)
            }
        }

        // If arriving via a nav bar tap, initially render the previous tab as active so frame 0
        // matches the departing screen seamlessly before the pill glides over.
        val initialVisualTab = if (pendingAnimateTab == activeTab && lastTabIndex in NavTab.values().indices) {
            NavTab.values()[lastTabIndex]
        } else {
            activeTab
        }
        applyVisualActiveTab(initialVisualTab)

        fun startArrivalGlide(fromIdx: Int) {
            pendingGlideRunnable?.let { navRoot.removeCallbacks(it) }
            queuedFromIdx = fromIdx
            val fromTab = NavTab.values().getOrNull(fromIdx)
            val runGlide = Runnable {
                pendingGlideRunnable = null
                queuedFromIdx = null
                animateGlassPill(fromIdx, activeTab.ordinal)
                if (fromTab != null && fromTab != activeTab) {
                    val (_, fromIv, fromTv) = targetViewsFor(fromTab)
                    animateTabFadeOut(activity, fromIv, fromTv, fromTab, activeColor, inactiveColor)
                }
                val (c, iv, tv) = targetViewsFor(activeTab)
                animateTabFillAndBounce(activity, c, iv, tv, activeTab, activeColor, inactiveColor)
            }
            pendingGlideRunnable = runGlide

            if (tabsRow != null && tabsRow.width > 0) {
                // Already measured (warm REORDER_TO_FRONT): snap to previous tab BEFORE frame 0 draws,
                // then glide on the very next vsync frame.
                snapGlassPill(fromIdx)
                navRoot.postOnAnimation(runGlide)
            } else {
                // Cold launch: wait until first layout pass measures tabsRow, snap to previous tab
                // before draw, then start the glide on the next clean vsync frame.
                navRoot.doOnPreDraw {
                    snapGlassPill(fromIdx)
                    navRoot.postOnAnimation(runGlide)
                }
            }
        }

        fun prepareAndPlayArrival() {
            if (pendingAnimateTab == activeTab) {
                val fromIdx = lastTabIndex
                pendingAnimateTab = null
                lastTabIndex = activeTab.ordinal
                if (fromIdx != activeTab.ordinal && fromIdx in NavTab.values().indices) {
                    applyVisualActiveTab(NavTab.values()[fromIdx])
                    startArrivalGlide(fromIdx)
                } else {
                    applyVisualActiveTab(activeTab)
                    snapGlassPill(activeTab.ordinal)
                }
            } else if (!isAnimatingPill && pendingGlideRunnable == null) {
                lastTabIndex = activeTab.ordinal
                applyVisualActiveTab(activeTab)
                if (tabsRow != null && tabsRow.width > 0) {
                    snapGlassPill(activeTab.ordinal)
                } else {
                    navRoot.doOnPreDraw {
                        if (!isAnimatingPill && pendingGlideRunnable == null) {
                            snapGlassPill(activeTab.ordinal)
                        }
                    }
                }
            }
        }

        if (activity is LifecycleOwner) {
            activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    prepareAndPlayArrival()
                }
            })
        } else {
            navRoot.doOnPreDraw { prepareAndPlayArrival() }
            navRoot.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) {
                    prepareAndPlayArrival()
                }
            }
        }

        fun navigateTo(tab: NavTab, cls: Class<*>, container: View, iv: ImageView, tv: TextView) {
            container.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (activeTab == tab) {
                activeBounceAnimator?.cancel()
                val bounce = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 220L
                    interpolator = leadEase
                    addUpdateListener { va ->
                        val t = va.animatedFraction
                        val bump = kotlin.math.sin(t * Math.PI).toFloat()
                        pillDrawable.setPulseScale(1f + 0.06f * bump, 1f - 0.04f * bump)
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            pillDrawable.setPulseScale(1f, 1f)
                            activeBounceAnimator = null
                        }
                        override fun onAnimationCancel(animation: Animator) {
                            pillDrawable.setPulseScale(1f, 1f)
                            activeBounceAnimator = null
                        }
                    })
                }
                activeBounceAnimator = bounce
                bounce.start()
                animateTabFillAndBounce(activity, container, iv, tv, tab, activeColor, inactiveColor)
                return
            }
            // Instant zero-delay switch with no system window animation so the pill performs
            // ONE continuous, butter-smooth glide on the arriving screen
            lastTabIndex = activeTab.ordinal
            pendingAnimateTab = tab
            dismissKeyboardAndClearFocus(activity)
            val intent = Intent(activity, cls).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            activity.startActivity(intent)
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }

        tabSettings.setOnClickListener { navigateTo(NavTab.SETTINGS, AppSettingsActivity::class.java, tabSettings, ivSettings, tvSettings) }
        tabReport.setOnClickListener { navigateTo(NavTab.REPORT, ReportActivity::class.java, tabReport, ivReport, tvReport) }
        tabHome.setOnClickListener { navigateTo(NavTab.HOME, HomeActivity::class.java, tabHome, ivHome, tvHome) }
        tabSo.setOnClickListener { navigateTo(NavTab.SO, SalesOrdersActivity::class.java, tabSo, ivSo, tvSo) }
        tabProduct.setOnClickListener { navigateTo(NavTab.PRODUCT, ProductsActivity::class.java, tabProduct, ivProduct, tvProduct) }
    }

    fun dismissKeyboardAndClearFocus(activity: Activity) {
        val focused = activity.currentFocus
        val root = activity.window?.decorView
        val token = focused?.windowToken ?: root?.windowToken
        focused?.clearFocus()
        if (token != null) {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(token, 0)
        }
    }

    private fun animateTabFadeOut(
        activity: Activity,
        iv: ImageView,
        tv: TextView,
        tab: NavTab,
        activeColor: Int,
        inactiveColor: Int
    ) {
        iv.animate().cancel()
        val filled = ContextCompat.getDrawable(activity, filledResFor(tab))?.mutate()
        val outline = ContextCompat.getDrawable(activity, outlineResFor(tab))?.mutate()
        if (filled != null && outline != null) {
            val transition = TransitionDrawable(arrayOf(filled, outline)).apply {
                isCrossFadeEnabled = true
            }
            iv.setImageDrawable(transition)
            transition.startTransition(180)
        } else {
            iv.setImageResource(outlineResFor(tab))
        }
        tv.setTypeface(null, Typeface.NORMAL)
        ValueAnimator.ofArgb(activeColor, inactiveColor).apply {
            duration = 180L
            addUpdateListener { va ->
                val c = va.animatedValue as Int
                iv.imageTintList = ColorStateList.valueOf(c)
                tv.setTextColor(c)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    iv.setImageResource(outlineResFor(tab))
                    iv.imageTintList = ColorStateList.valueOf(inactiveColor)
                    tv.setTextColor(inactiveColor)
                }
            })
        }.start()
    }

    private fun animateTabFillAndBounce(
        activity: Activity,
        container: View,
        iv: ImageView,
        tv: TextView,
        tab: NavTab,
        activeColor: Int,
        inactiveColor: Int
    ) {
        iv.animate().cancel()
        container.animate().cancel()

        val outline = ContextCompat.getDrawable(activity, outlineResFor(tab))?.mutate()
        val filled = ContextCompat.getDrawable(activity, filledResFor(tab))?.mutate()
        if (outline != null && filled != null) {
            val transition = TransitionDrawable(arrayOf(outline, filled)).apply {
                isCrossFadeEnabled = true
            }
            iv.setImageDrawable(transition)
            transition.startTransition(240)
        } else {
            iv.setImageResource(filledResFor(tab))
        }
        tv.setTypeface(null, Typeface.BOLD)

        val colorAnim = ValueAnimator.ofArgb(inactiveColor, activeColor).apply {
            duration = 240L
            addUpdateListener { va ->
                val c = va.animatedValue as Int
                iv.imageTintList = ColorStateList.valueOf(c)
                tv.setTextColor(c)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    iv.setImageResource(filledResFor(tab))
                    iv.imageTintList = ColorStateList.valueOf(activeColor)
                    tv.setTextColor(activeColor)
                }
            })
        }
        colorAnim.start()

        iv.scaleX = 0.90f
        iv.scaleY = 0.90f
        val iconSet = AnimatorSet().apply {
            duration = 240L
            interpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
            playTogether(
                ObjectAnimator.ofFloat(iv, View.SCALE_X, 0.90f, 1.06f, 1f),
                ObjectAnimator.ofFloat(iv, View.SCALE_Y, 0.90f, 1.06f, 1f)
            )
        }
        iconSet.start()
    }
}
