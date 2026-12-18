package com.rijiian.daybrief

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/** 只读系统正在播放的标题和歌手。不录音，也不把声音转成文字。 */
class PlayWatcher : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        scan(this)
    }

    companion object {
        fun scan(ctx: Context) {
            if (!Prefs(ctx).monitoring) return
            if (!Perms.hasListener(ctx)) return
            try {
                val msm = ctx.getSystemService(MediaSessionManager::class.java) ?: return
                val cn = ComponentName(ctx, PlayWatcher::class.java)
                for (c in msm.getActiveSessions(cn)) {
                    val state = c.playbackState?.state ?: continue
                    if (state != PlaybackState.STATE_PLAYING && state != PlaybackState.STATE_BUFFERING) continue
                    val md = c.metadata ?: continue
                    val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
                        .ifBlank { md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.trim().orEmpty() }
                    val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim().orEmpty()
                    if (title.length < 2) continue
                    val who = if (artist.isBlank()) title else "$title · $artist"
                    val clean = Redact.passage(who, 60)
                    if (clean.length < 2) continue
                    val pkg = c.packageName ?: ""
                    Store.insertAsync(
                        Ev(System.currentTimeMillis(), "media", pkg, Apps.label(ctx, pkg), "", clean),
                    )
                    return
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }
    }
}
