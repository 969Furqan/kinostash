package app.kinostash.android.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.kinostash.android.data.TvNowPlaying
import app.kinostash.android.ui.MainActivity
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * While a film's on a TV at home from here: keeps the app and the Wi-Fi going (the TV gets the film from this phone), and shows what's
 * on where Android shows players, in the notifications and on the lock screen. The volume keys are the TV's for that time.
 */
class CastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private var following: Casting? = null
    private var job: Job? = null
    private var loud: VolumeProvider? = null
    private var art: Bitmap? = null
    private var artOf: String? = null
    private var shown: List<Any?> = emptyList()
    private val wake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kinostash:tv").apply { setReferenceCounted(false) } }
    @Suppress("DEPRECATION")
    private val wifi by lazy { (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kinostash:tv")?.apply { setReferenceCounted(false) } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = HomeTvs.on.value
        when (intent?.action) { TOGGLE -> c?.toggle(); NEXT -> c?.next(); STOP -> c?.stop(); SKIP -> c?.skip?.value?.let { c.seekTo(it.to) } }
        // (Android wants to see it at once, whatever comes of it.)
        if (session == null) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "On your TV", NotificationManager.IMPORTANCE_LOW))
            session = MediaSession(this, "kinostash-tv").apply { setCallback(presses); isActive = true }
            runCatching { ServiceCompat.startForeground(this, ID, notification(c), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0) }
        }
        if (c == null) stopSelf() else if (following !== c) follow(c)
        return START_NOT_STICKY
    }

    private val presses = object : MediaSession.Callback() {
        override fun onPlay() { following?.let { if (it.now.value?.playing == false) it.toggle() } }
        override fun onPause() { following?.let { if (it.now.value?.playing == true) it.toggle() } }
        override fun onSeekTo(pos: Long) { following?.seekTo(pos) }
        override fun onFastForward() { following?.seekBy(10_000) }
        override fun onRewind() { following?.seekBy(-10_000) }
        override fun onSkipToNext() { following?.next() }
        override fun onStop() { following?.stop() }
    }

    private fun follow(c: Casting) {
        following = c; job?.cancel(); shown = emptyList()
        job = scope.launch {
            launch { c.volume.collect { v -> volume(c, v) } }
            launch { c.now.first { it?.playing == true }; claimButtons() }
            launch { combine(c.now, c.note, c.trouble, c.request, c.skip) { now, note, trouble, r, _ -> now to (trouble ?: note) to r }.collect { (a, _) -> show(c, a.first, a.second) } }
            c.over.first { it }
            if (HomeTvs.on.value.let { it == null || it === c }) stopSelf()
        }
    }

    private fun volume(c: Casting, v: Int?) {
        val s = session ?: return
        if (v == null) return
        val has = loud
        if (has != null) { has.currentVolume = v; return }
        loud = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, v) {
            override fun onSetVolumeTo(volume: Int) { following?.let { t -> t.volume.value?.let { t.louder(volume - it) } }; currentVolume = volume }
            override fun onAdjustVolume(direction: Int) { if (direction != 0) following?.louder(direction * 2) }
        }.also { s.setPlaybackToRemote(it) }
    }

    private fun show(c: Casting, now: TvNowPlaying?, note: String?) {
        val s = session ?: return; val r = c.request.value; val title = r.metaName.ifBlank { r.title }
        val state = when { now == null -> PlaybackState.STATE_BUFFERING; now.playing -> PlaybackState.STATE_PLAYING; else -> PlaybackState.STATE_PAUSED }
        // (Awake while it plays. While it's paused the phone may rest: the TV has what it needs.)
        if (now?.playing != false) { wake.acquire(4 * 60 * 60_000L); wifi?.acquire() } else { if (wake.isHeld) wake.release(); if (wifi?.isHeld == true) wifi?.release() }
        val was = s.controller.playbackState; val at = now?.positionMs ?: 0
        val expected = was?.let { it.position + if (it.state == PlaybackState.STATE_PLAYING) SystemClock.elapsedRealtime() - it.lastPositionUpdateTime else 0 }
        if (was == null || was.state != state || expected == null || abs(expected - at) > 2_500) s.setPlaybackState(
            PlaybackState.Builder().setState(state, at, if (state == PlaybackState.STATE_PLAYING) 1f else 0f, SystemClock.elapsedRealtime() - (now?.let { System.currentTimeMillis() - it.at } ?: 0).coerceIn(0, 5_000))
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP or if (now?.hasNext == true) PlaybackState.ACTION_SKIP_TO_NEXT else 0)
                .build(),
        )
        val length = now?.durationMs ?: 0
        val looks = listOf(title, r.label, note, state, now?.hasNext, length, art, c.tv.name, c.skip.value?.label)
        if (looks == shown) return
        shown = looks
        s.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, listOfNotNull(title, r.label).joinToString(" · ")).putString(MediaMetadata.METADATA_KEY_ARTIST, note ?: "On ${c.tv.name}")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (length > 0) length else -1).apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }.build(),
        )
        getSystemService(NotificationManager::class.java).notify(ID, notification(c))
        if (r.poster != artOf) { artOf = r.poster; art = null; scope.launch { art = r.poster?.let { poster(it) }; if (art != null) show(c, c.now.value, c.trouble.value ?: c.note.value) } }
    }

    private suspend fun poster(url: String): Bitmap? = runCatching {
        (SingletonImageLoader.get(this).execute(ImageRequest.Builder(this).data(url).size(480).allowHardware(false).build()) as? SuccessResult)?.image?.toBitmap()
    }.getOrNull()

    private fun notification(c: Casting?): Notification {
        fun does(what: String) = PendingIntent.getService(this, what.hashCode(), Intent(this, CastService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)
        fun button(icon: Int, name: String, what: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), name, does(what)).build()
        val now = c?.now?.value; val r = c?.request?.value
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TV_REMOTE, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentTitle(r?.let { listOfNotNull(it.metaName.ifBlank { it.title }, it.label).joinToString(" · ") } ?: "Kinostash").setContentText(c?.let { it.trouble.value ?: it.note.value ?: "On ${it.tv.name}" })
        art?.let { b.setLargeIcon(it) }
        var n = 0
        if (now != null) c.skip.value?.let { b.addAction(button(android.R.drawable.ic_media_ff, it.label, SKIP)); n++ }
        if (now != null) { b.addAction(if (now.playing) button(android.R.drawable.ic_media_pause, "Pause", TOGGLE) else button(android.R.drawable.ic_media_play, "Play", TOGGLE)); n++; if (now.hasNext) { b.addAction(button(android.R.drawable.ic_media_next, "Next episode", NEXT)); n++ } }
        b.addAction(button(android.R.drawable.ic_menu_close_clear_cancel, "Stop", STOP)); n++
        return b.setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(*IntArray(minOf(n, 3)) { it })).build()
    }

    override fun onDestroy() {
        scope.cancel(); session?.release(); session = null
        if (wake.isHeld) wake.release(); if (wifi?.isHeld == true) wifi?.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "on_tv"
        private const val ID = 7303
        private const val TOGGLE = "toggle"; private const val NEXT = "next"; private const val STOP = "stop"; private const val SKIP = "skip"

        /**
         * Android gives the buttons on headphones, a watch or in the car to the app that made the last sound on this phone, and to nobody once
         * that app's player has closed. The film's sound is on the TV: a tenth of a second of silence here, and they're the TV's.
         */
        fun claimButtons() {
            thread(name = "silence") {
                runCatching {
                    val rate = 44_100; val much = rate / 10 * 2 // (two bytes each)
                    val t = AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(much).build()
                    try { t.write(ByteArray(much), 0, much); t.play(); Thread.sleep(400) } finally { t.release() }
                }
            }
        }

        fun start(ctx: Context) { runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, CastService::class.java)) } }
    }
}
