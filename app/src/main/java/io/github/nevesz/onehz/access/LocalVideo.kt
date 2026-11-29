package io.github.nevesz.onehz.access

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import io.github.nevesz.onehz.core.VideoConfig
import io.github.nevesz.onehz.core.VideoSignals

/**
 * Video detection with public APIs only, replacing the dumpsys parsers.
 *
 * - MediaSession state comes from MediaSessionManager (needs [MediaAccessService] enabled).
 * - "Started audio" comes from AudioManager's public playback list, which only contains
 *   players that are actually playing and unmuted.
 * - The Codec2 decoder list is shell-only. Its job (telling a video from music) is
 *   approximated with the audio content type: when every active media player says MUSIC or
 *   SPEECH, the playing session is treated as audio-only. Anything else counts as video,
 *   because a missed video (stuck at a low rate) is worse than a music app held at the floor.
 * - PiP windows are not visible without window content access, so there is no PiP verdict.
 */
object LocalVideo {

    private val ACTIVE_STATES = setOf(
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING
    )

    fun verdict(context: Context, config: VideoConfig, foreground: String?): VideoSignals.Verdict {
        val pkg = foreground?.takeIf { it.isNotBlank() }
            ?: return VideoSignals.Verdict(VideoSignals.Source.NONE, null, "no-foreground")
        if (pkg in config.forcedPackages) {
            return VideoSignals.Verdict(VideoSignals.Source.PLAYING, pkg, "forced")
        }
        if (!config.hasPositiveSignal) {
            return VideoSignals.Verdict(VideoSignals.Source.NONE, pkg, "no-signal")
        }

        val audio = activeMediaAudio(context)

        if (config.useMediaSession) {
            // Without notification access the session rule cannot run; the audio rule below
            // still can.
            val controllers = sessions(context)
            if (controllers != null) {
                val own = controllers.filter { it.packageName == pkg }
                val states = own.mapNotNull { it.playbackState?.state }
                val active = states.any { it in ACTIVE_STATES }
                if (own.isNotEmpty() && !active && config.pausedSessionBlocks) {
                    val name = states.firstOrNull()?.let(::stateName) ?: "NONE"
                    return VideoSignals.Verdict(VideoSignals.Source.NONE, pkg, "session:$name")
                }
                if (active) {
                    if (config.requireVideoCodec && audio.isNotEmpty() && audio.all(::isAudioOnly)) {
                        return VideoSignals.Verdict(VideoSignals.Source.NONE, pkg, "audio-only")
                    }
                    return VideoSignals.Verdict(VideoSignals.Source.PLAYING, pkg, "session:PLAYING")
                }
            }
        }

        if (config.requireStartedAudio) {
            val movie = audio.any {
                it.contentType == AudioAttributes.CONTENT_TYPE_MOVIE
            }
            if (movie) {
                return VideoSignals.Verdict(VideoSignals.Source.PLAYING, pkg, "audio:movie")
            }
        }
        return VideoSignals.Verdict(VideoSignals.Source.NONE, pkg, "no-playback")
    }

    fun hasSessionAccess(context: Context): Boolean = MediaAccessService.isGranted(context)

    private fun sessions(context: Context): List<MediaController>? {
        if (!MediaAccessService.isGranted(context)) return null
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
        return runCatching {
            manager.getActiveSessions(MediaAccessService.component(context))
        }.getOrNull()
    }

    /** Media-usage players that are playing right now (the public list is already filtered). */
    private fun activeMediaAudio(context: Context): List<AudioAttributes> {
        val manager = context.getSystemService(AudioManager::class.java) ?: return emptyList()
        return runCatching {
            manager.activePlaybackConfigurations
                .map { it.audioAttributes }
                .filter { it.usage == AudioAttributes.USAGE_MEDIA }
        }.getOrDefault(emptyList())
    }

    private fun isAudioOnly(attributes: AudioAttributes): Boolean =
        attributes.contentType == AudioAttributes.CONTENT_TYPE_MUSIC ||
            attributes.contentType == AudioAttributes.CONTENT_TYPE_SPEECH

    private fun stateName(state: Int): String = when (state) {
        PlaybackState.STATE_NONE -> "NONE(0)"
        PlaybackState.STATE_STOPPED -> "STOPPED(1)"
        PlaybackState.STATE_PAUSED -> "PAUSED(2)"
        PlaybackState.STATE_PLAYING -> "PLAYING(3)"
        PlaybackState.STATE_ERROR -> "ERROR(7)"
        else -> "STATE($state)"
    }
}
