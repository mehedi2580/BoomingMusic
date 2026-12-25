/*
 * Copyright (c) 2024 Christians Martínez Alvarado
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.mardous.booming.ui.component.base

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Color.TRANSPARENT
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.annotation.ColorInt
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewGroupCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.mardous.booming.R
import com.mardous.booming.extensions.createAppTheme
import com.mardous.booming.extensions.hasQ
import com.mardous.booming.extensions.resources.surfaceColor
import com.mardous.booming.util.Preferences

/**
 * @author Christians M. A. (mardous)
 */
abstract class AbsThemeActivity : AppCompatActivity() {

    private var windowInsetsController: WindowInsetsControllerCompat? = null

    /**
     * True for the sliding-panel activity, which drives the bar icons
     * itself (player vs library appearance). Every other activity gets
     * the library appearance asserted on create/resume instead of
     * inheriting whatever a previous activity or the system left
     * behind. A constant getter, so reading it from [onCreate] before
     * subclass fields exist is safe.
     */
    protected open val managesSystemBarAppearance: Boolean
        get() = false

    // Last appearance actually applied to each bar, so re-asserting the
    // same value is a no-op (repeated insets dispatches, e.g. during
    // the keyboard animation, must not re-flip the icons) and callers
    // can tell how long ago the icons last changed.
    protected var currentLightStatusBar: Boolean? = null
        private set
    protected var currentLightNavigationBar: Boolean? = null
        private set
    protected var lastLightStatusBarChangeAtMs: Long = 0L
        private set
    protected var statusBarContrastEnforced: Boolean? = null
        private set
    private var navigationBarContrastEnforced: Boolean? = null

    @SuppressLint("SourceLockedOrientationActivity")
    override fun onCreate(savedInstanceState: Bundle?) {
        updateTheme()
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(TRANSPARENT, TRANSPARENT))
        super.onCreate(savedInstanceState)
        windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        if (hasQ()) {
            // Original app-wide behaviour: no contrast scrim behind the
            // transparent navigation bar, on any screen.
            window.isNavigationBarContrastEnforced = false
            window.decorView.isForceDarkAllowed = false
            navigationBarContrastEnforced = false
        }
        // Start from the library appearance on every activity. The
        // sliding panel re-syncs to the player appearance when it is
        // expanded; starting here means a first expand before any
        // palette is known cannot flash white icons (the old
        // paletteColor = 0 default) over a light library.
        setLightStatusBar(force = true)
        setLightNavigationBar(force = true)
        setSystemBarContrastEnforced(statusEnforced = true, force = true)
        if (Preferences.rotationLockEnabled) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        }
        ViewGroupCompat.installCompatInsetsDispatch(window.decorView)
    }

    override fun onResume() {
        super.onResume()
        if (!managesSystemBarAppearance) {
            // The system or another activity may have changed the bar
            // appearance while this one was in the background.
            setLightStatusBar(force = true)
            setLightNavigationBar(force = true)
            setSystemBarContrastEnforced(statusEnforced = true, force = true)
        }
    }

    private fun updateTheme() {
        val appTheme = createAppTheme()
        setTheme(appTheme.themeRes)
        if (appTheme.applyDynamicColors) {
            val dynamicColorsOptions = DynamicColorsOptions.Builder()
                .setOnAppliedCallback {
                    appTheme.dynamicColorOverlay?.let { setTheme(it) }
                }
            if (appTheme.seedColor != null) {
                dynamicColorsOptions.setContentBasedSource(appTheme.seedColor)
            }
            DynamicColors.applyToActivityIfAvailable(this, dynamicColorsOptions.build())
        }
        if (Preferences.isCustomFont) {
            setTheme(R.style.CustomFontThemeOverlay)
        }
    }

    /**
     * Whether dark icons ([isAppearanceLightStatusBars] and friends)
     * read better than white icons on [background]. Compares the real
     * contrast of black and white against the color instead of a
     * brightness threshold, which picked white icons on saturated
     * mid-tones (pure green, red) where black icons contrast far
     * better. A translucent background is composited over the theme
     * surface first, since that is what shows through it.
     */
    protected fun lightBarAppearanceFor(@ColorInt background: Int): Boolean {
        val opaque = if (Color.alpha(background) == 0xFF) {
            background
        } else {
            ColorUtils.compositeColors(background, surfaceColor())
        }
        return ColorUtils.calculateContrast(Color.BLACK, opaque) >=
            ColorUtils.calculateContrast(Color.WHITE, opaque)
    }

    /** Color actually behind the status bar outside the player. */
    protected open fun libraryStatusBarColor(): Int = surfaceColor()

    /**
     * Color actually behind the navigation bar outside the player.
     * The sliding-panel activity overrides this: its bottom navigation
     * view (surfaceContainer) extends into the navigation bar area.
     */
    protected open fun libraryNavigationBarColor(): Int = surfaceColor()

    protected fun libraryLightStatusBar(): Boolean =
        lightBarAppearanceFor(libraryStatusBarColor())

    protected fun libraryLightNavigationBar(): Boolean =
        lightBarAppearanceFor(libraryNavigationBarColor())

    /**
     * The system contrast scrim behind the transparent system bars.
     * The status scrim stays enforced outside the player as a
     * readability backup, and is only lifted while the player panel
     * covers the status bar so its color animations show through
     * without a scrim over them. The navigation bar scrim stays off
     * everywhere, as it always has: turning it on outside the player
     * put a scrim strip behind the navigation bar in the library and
     * settings. The two are separate parameters so a status-only
     * change can never silently force the navigation scrim either
     * way. Below API 29 the platform has no contrast-enforcement
     * control at all, so this is a no-op there and the system decides
     * on its own scrim.
     */
    fun setSystemBarContrastEnforced(
        statusEnforced: Boolean,
        navigationEnforced: Boolean = false,
        force: Boolean = false
    ) {
        if (hasQ()) {
            if (force || statusBarContrastEnforced != statusEnforced) {
                window.isStatusBarContrastEnforced = statusEnforced
                statusBarContrastEnforced = statusEnforced
            }
            if (force || navigationBarContrastEnforced != navigationEnforced) {
                window.isNavigationBarContrastEnforced = navigationEnforced
                navigationBarContrastEnforced = navigationEnforced
            }
        }
    }

    fun setLightStatusBar(
        lightStatusBar: Boolean = libraryLightStatusBar(),
        force: Boolean = false
    ) {
        if (!force && currentLightStatusBar == lightStatusBar) return
        // A forced re-assert also counts as a change for scrim
        // timing: it runs on resume precisely because an OEM may
        // have reset the flags, so re-applying the same tracked
        // value can still be a visible flip that needs its settle
        // time before the scrim returns (else the blink returns
        // on an immediate collapse after resume).
        if (force || currentLightStatusBar != lightStatusBar) {
            lastLightStatusBarChangeAtMs = SystemClock.uptimeMillis()
        }
        currentLightStatusBar = lightStatusBar
        windowInsetsController?.isAppearanceLightStatusBars = lightStatusBar
    }

    fun setLightNavigationBar(
        lightNavigationBar: Boolean = libraryLightNavigationBar(),
        force: Boolean = false
    ) {
        if (!force && currentLightNavigationBar == lightNavigationBar) return
        currentLightNavigationBar = lightNavigationBar
        windowInsetsController?.isAppearanceLightNavigationBars = lightNavigationBar
    }

    /**
     * Re-applies the tracked appearance to the window, for subclasses
     * that manage the bars themselves: an OEM or the system may have
     * reset the flags while the activity was in the background, even
     * though the tracked values are unchanged.
     */
    protected fun reassertSystemBarAppearance() {
        currentLightStatusBar?.let { setLightStatusBar(it, force = true) }
        currentLightNavigationBar?.let { setLightNavigationBar(it, force = true) }
        statusBarContrastEnforced?.let {
            setSystemBarContrastEnforced(
                statusEnforced = it,
                navigationEnforced = navigationBarContrastEnforced ?: false,
                force = true
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        windowInsetsController = null
    }
}
