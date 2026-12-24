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
import android.graphics.Color.TRANSPARENT
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewGroupCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.mardous.booming.R
import com.mardous.booming.extensions.createAppTheme
import com.mardous.booming.extensions.hasQ
import com.mardous.booming.extensions.resources.isColorLight
import com.mardous.booming.extensions.resources.surfaceColor
import com.mardous.booming.util.Preferences

/**
 * @author Christians M. A. (mardous)
 */
abstract class AbsThemeActivity : AppCompatActivity() {

    private var windowInsetsController: WindowInsetsControllerCompat? = null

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
        }
        if (Preferences.rotationLockEnabled) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        }
        ViewGroupCompat.installCompatInsetsDispatch(window.decorView)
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
     * The system contrast scrim behind the transparent status bar. It
     * stays enforced outside the player as a readability backup, and
     * is only lifted while the player panel is expanded so its color
     * animations show through the bar without a scrim over them. The
     * navigation bar scrim stays off everywhere, as it always has:
     * turning it on outside the player put a scrim strip behind the
     * navigation bar in the library and settings.
     */
    fun setSystemBarContrastEnforced(enforced: Boolean) {
        if (hasQ()) {
            window.isStatusBarContrastEnforced = enforced
            window.isNavigationBarContrastEnforced = false
        }
    }

    fun setLightStatusBar(lightStatusBar: Boolean = surfaceColor().isColorLight) {
        windowInsetsController?.isAppearanceLightStatusBars = lightStatusBar
    }

    fun setLightNavigationBar(lightNavigationBar: Boolean = surfaceColor().isColorLight) {
        windowInsetsController?.isAppearanceLightNavigationBars = lightNavigationBar
    }

    override fun onDestroy() {
        super.onDestroy()
        windowInsetsController = null
    }
}