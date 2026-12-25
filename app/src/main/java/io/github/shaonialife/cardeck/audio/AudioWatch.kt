package io.github.shaonialife.cardeck.audio

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.media.MediaSessionsState
import io.github.shaonialife.cardeck.service.CarPlayService
import io.github.shaonialife.cardeck.ui.DarkMessageDialog
import io.github.shaonialife.cardeck.video.VideoSender

/** Observe the active projection even while the settings Activity is in the background. */
internal object AudioWatch {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var owner: VideoSender? = null
    private val history = SoundHistory()
    private var latest: SoundCheck? = null
    private val session get() = SessionController

    fun begin(video: VideoSender, context: Context) {
        val app = context.applicationContext
        handler.post { bind(video, app) }
    }

    // Main-thread binding before any mark, including the very first UI tick.
    private fun bind(video: VideoSender, app: Context) {
        if (video !== session.videoSender || !video.isRunning || video === owner) return
        if (owner != null) history.end(session::appendLog)
        owner = video
        latest = null
        val tick = object : Runnable {
            override fun run() {
                if (owner !== video) return
                if (video !== session.videoSender || !video.isRunning) {
                    history.end(session::appendLog)
                    latest = null
                    owner = null
                    return
                }
                if (video.hasSentPicture) {
                    val sender = session.audioSender
                    val value = snapshot(app, sender)
                    if (session.videoSender === video && session.audioSender === sender) {
                        latest = value
                        history.sample(value, session::appendLog)
                        if (sender != null) session.checkGt5AacRecovery(app, sender, value)
                    }
                }
                handler.postDelayed(this, 1_000L)
            }
        }
        tick.run()
    }

    fun status(context: Context): String {
        val video = session.videoSender ?: return ""
        if (!video.hasSentPicture) return ""
        if (video !== owner) bind(video, context.applicationContext)
        return (latest?.takeIf { video === owner } ?: snapshot(context, session.audioSender)).label
    }

    private fun playback(manager: AudioManager?, playing: Boolean?): Playback = when {
        playing == true -> Playback.PLAYING
        playing == false -> Playback.PAUSED
        runCatching { manager?.isMusicActive }.getOrNull() == true -> Playback.PLAYING
        else -> Playback.UNKNOWN
    }

    fun playing(context: Context): Boolean {
        val media = MediaSessionsState.nowPlaying?.takeIf { MediaSessionsState.accessGranted }
        return playback(context.getSystemService(AudioManager::class.java), media?.reportedPlaying) == Playback.PLAYING
    }

    internal fun snapshot(context: Context, sender: AudioSender?): SoundCheck {
        val now = SystemClock.elapsedRealtime()
        val manager = context.getSystemService(AudioManager::class.java)
        val media = MediaSessionsState.nowPlaying?.takeIf { MediaSessionsState.accessGranted }
        return SoundCheck(
            now, playback(manager, media?.reportedPlaying), media?.displayPositionAt(now),
            session.audioEnabledForSession, CarPlayService.mediaProjection != null,
            runCatching { manager?.mode == AudioManager.MODE_NORMAL }.getOrDefault(false),
            session.audioLoanPending(), session.receiverAudioBusy(), sender?.flowAt(now),
        )
    }

    fun mark(activity: Activity) {
        val video = session.videoSender?.takeIf { it.hasSentPicture } ?: return
        val clicked = System.currentTimeMillis()
        bind(video, activity.applicationContext)
        val sender = session.audioSender
        val sample = snapshot(activity, sender)
        if (session.videoSender !== video || session.audioSender !== sender) return
        if (owner !== video || !video.hasSentPicture) return
        val rows = mutableListOf<String>()
        history.mark(sample) { rows.add(it) }
        session.appendLog(rows.joinToString("\n"))
        val ready = sample.canOfferRetry && session.canRetryAudio(activity, sender)
        val live = sender?.let { session.markGt5LiveAudio(it, sample) }
        val advice = if (live == null) sample.advice(ready) else
            "手机采音和发包正常。若车内仍无声，可在 15 秒内点「仅恢复声音」，重启手机采音并重新对齐音频。"
        val time = android.text.format.DateFormat.format("HH:mm:ss", clicked)
        val actions = buildList {
            add(DarkMessageDialog.Action("知道了") {})
            if ((ready || live != null) && sender != null) {
                add(DarkMessageDialog.Action("仅恢复声音", DarkMessageDialog.Emphasis.PRIMARY) {
                    if (live != null) session.retryMarkedAudio(activity, sender, live)
                    else session.retryAudio(activity, sender)
                })
            }
        }
        DarkMessageDialog.show(
            activity, "已标记  $time",
            sample.label + "\n\n" + advice +
                "\n\n本机日志会记录前后约 10 秒的状态，不保存声音。请保持连接，稍后再导出。",
            actions,
        )
    }
}
