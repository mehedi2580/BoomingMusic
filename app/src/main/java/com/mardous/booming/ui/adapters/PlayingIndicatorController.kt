package com.mardous.booming.ui.adapters

// State/color helpers for the queue screen's playing indicator.
// The song lists use the self-contained logic in SongAdapter
// (build #57); the shared RecyclerView controller that briefly
// replaced it broke the Songs list indicator and was removed.

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import com.mardous.booming.core.model.player.PlayerColorScheme
import com.mardous.booming.util.Preferences

enum class PlayingIndicatorState {
    NONE, PLAYING, PAUSED, BUFFERING
}

fun playingIndicatorState(
    playbackState: Int,
    isPlaying: Boolean,
    playWhenReady: Boolean
): PlayingIndicatorState = when {
    // Actually rendering audio wins over a stale playbackState:
    // playbackStateFlow starts at STATE_IDLE and is only synced
    // on controller connect / play-state events, so checking
    // IDLE first hid the indicator entirely (no color, no EQ)
    // even while the mini player showed the song playing.
    isPlaying -> PlayingIndicatorState.PLAYING
    // Ended: the song is no longer active, so the row must not
    // keep looking paused forever. IDLE with a current song is
    // treated as paused below instead of hiding the indicator:
    // a cleared queue already yields no current song (NONE at
    // the call site), and IDLE is also the flow's initial value
    // before the first controller sync.
    playbackState == Player.STATE_ENDED -> PlayingIndicatorState.NONE
    // Intent to play but no audio yet: buffering. Queue EQ
    // settles to all-small bars (like pause) and grows back
    // smoothly when audio actually starts, instead of
    // animating/freezing through the song-change transition.
    playWhenReady -> PlayingIndicatorState.BUFFERING
    else -> PlayingIndicatorState.PAUSED
}

/**
 * Darken/lighten [color] until it is readable on [background].
 * The fallback blue #55B7FE is exact on dark backgrounds (high
 * contrast, untouched) and is darkened on light backgrounds,
 * where it was too pale to read.
 */
fun adjustPlayingColorForContrast(color: Int, background: Int): Int {
    var adjusted = color
    var steps = 0
    while (ColorUtils.calculateContrast(adjusted, background) < 3.0 && steps < 6) {
        adjusted = if (ColorUtils.calculateLuminance(background) > 0.5) {
            ColorUtils.blendARGB(adjusted, Color.BLACK, 0.25f)
        } else {
            ColorUtils.blendARGB(adjusted, Color.WHITE, 0.25f)
        }
        steps++
    }
    return adjusted
}

fun playingFallbackBlue(background: Int): Int =
    adjustPlayingColorForContrast(PLAYING_FALLBACK_BLUE, background)

/**
 * Highlight color follows the player color mode: Material You
 * (and Enhanced) uses the Material You primary color, Vibrant
 * (and Enhanced) uses the player title color, every other mode
 * uses blue. Null means this song's scheme is not ready yet.
 */
fun resolvePlayingHighlightColor(
    scheme: PlayerColorScheme,
    songId: Long,
    background: Int
): Int? {
    // Preferred mode from preferences, not the published scheme:
    // right after a mode switch the scheme still carries the old
    // mode and trusting it flashed the old mode's color.
    val preferredMode = Preferences.getNowPlayingColorSchemeMode(
        Preferences.nowPlayingScreen
    )
    val raw = when (preferredMode) {
        PlayerColorScheme.Mode.MaterialYou,
        PlayerColorScheme.Mode.MaterialYouEnhanced -> scheme.primaryColor
        PlayerColorScheme.Mode.VibrantColor,
        PlayerColorScheme.Mode.VibrantColorEnhanced -> scheme.onSurfaceColor
        else -> return playingFallbackBlue(background)
    }
    if (scheme.mode != preferredMode || scheme.songId != songId) return null
    val usable = raw != 0 && Color.alpha(raw) != 0
    if (!usable) return playingFallbackBlue(background)
    return adjustPlayingColorForContrast(raw, background)
}

const val PLAYING_FALLBACK_BLUE = 0xFF55B7FE.toInt()
