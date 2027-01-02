package com.nova.html2mp4

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.InternalAudioSource
import com.pedro.encoder.input.sources.audio.NoAudioSource
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.library.generic.GenericStream
import io.github.jwdeveloper.tiktok.api.live.LiveClient
import io.github.jwdeveloper.tiktok.client.TikTokLive
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns the screen/audio capture and RTMP connection independently from the UI.
 * The microphone is deliberately not selected: audio is captured from Android
 * playback output, after explicit user approval through MediaProjection.
 */
class LiveStreamService : Service(), ConnectChecker {
    private var stream: GenericStream? = null
    private var projection: MediaProjection? = null
    private var isStopping = false
    @Volatile private var failureMessage: String? = null
    @Volatile private var liveClient: LiveClient? = null
    @Volatile private var viewerCount = 0
    @Volatile private var totalLikes = 0
    @Volatile private var activeRoomId = ""
    private val likeLeaders = ConcurrentHashMap<String, Long>()
    private val recentJoiners = Collections.synchronizedList(mutableListOf<String>())
    private val requestPreferences by lazy {
        getSharedPreferences("tiktok_music_request_limits", MODE_PRIVATE)
    }
    private val requestLock = Any()
    private val pendingMusicRequests = ConcurrentHashMap<String, Long>()
    private val musicRequestCounter = AtomicLong(0L)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopLiveStream()
            ACTION_COMPLETE_MUSIC_REQUEST -> intent?.let { completeMusicRequest(it) }
            ACTION_START -> {
                val rtmpUrl = intent.getStringExtra(EXTRA_RTMP_URL).orEmpty()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val projectionData = readProjectionData(intent)
                val tiktokUsername = intent.getStringExtra(EXTRA_TIKTOK_USERNAME).orEmpty().trim().removePrefix("@")
                activeRoomId = intent.getStringExtra(EXTRA_ROOM_ID).orEmpty()
                if (rtmpUrl.isBlank() || projectionData == null || tiktokUsername.isBlank()) {
                    broadcast(STATE_FAILED, "Yayım parametrləri natamamdır.")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                startAsForeground()
                startPublisher(resultCode, projectionData, rtmpUrl, tiktokUsername)
            }
        }
        return START_NOT_STICKY
    }

    private fun readProjectionData(intent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }

    private fun startPublisher(resultCode: Int, data: Intent, rtmpUrl: String, tiktokUsername: String) {
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("Ekran paylaşımı icazəsi əldə edilmədi.")
            projection = mediaProjection
            mediaProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!isStopping) {
                        failureMessage = "Android ekran paylaşımını dayandırdı."
                        stopLiveStream()
                    }
                }
            }, Handler(Looper.getMainLooper()))

            val publisher = GenericStream(
                applicationContext,
                this,
                NoVideoSource(),
                NoAudioSource()
            )
            stream = publisher
            publisher.getGlInterface().setForceRender(true, STREAM_FPS)

            val videoReady = publisher.prepareVideo(
                STREAM_WIDTH,
                STREAM_HEIGHT,
                VIDEO_BITRATE,
                STREAM_FPS,
                2,
                0
            )
            val audioReady = publisher.prepareAudio(
                AUDIO_SAMPLE_RATE,
                true,
                AUDIO_BITRATE,
                false,
                false
            )
            check(videoReady) { "H.264 video encoder hazırlana bilmədi." }
            check(audioReady) { "AAC audio encoder hazırlana bilmədi." }

            // StreamBase is prepared first; real sources are attached afterwards,
            // matching RootEncoder's ScreenSource + InternalAudioSource workflow.
            publisher.changeVideoSource(ScreenSource(applicationContext, mediaProjection))
            publisher.changeAudioSource(InternalAudioSource(mediaProjection))
            broadcast(STATE_CONNECTING, "TikTok serverinə qoşulur…")
            publisher.startStream(rtmpUrl)
            startTikTokEvents(tiktokUsername)
        } catch (error: Throwable) {
            failureMessage = error.message ?: "Canlı yayım başlatmaq mümkün olmadı."
            stopLiveStream()
        }
    }

    private fun startAsForeground() {
        val stopIntent = Intent(this, LiveStreamService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            7204,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("NOVA · TikTok LIVE")
            .setContentText("Canlı yayım aktivdir")
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "Yayımı bitir",
                    stopPendingIntent
                ).build()
            )
            .build()

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
        )
    }

    private fun stopLiveStream() {
        if (isStopping) return
        isStopping = true
        runCatching { liveClient?.disconnect() }
        liveClient = null
        runCatching { stream?.stopStream() }
        runCatching { stream?.release() }
        stream = null
        runCatching { projection?.stop() }
        projection = null
        synchronized(requestLock) { pendingMusicRequests.clear() }
        val roomToClose = activeRoomId
        activeRoomId = ""
        if (roomToClose.isNotBlank()) {
            Thread({ runCatching { TikTokLiveApi(applicationContext).endStream(roomToClose) } }, "TikTokRoomCloser").start()
        }
        val failure = failureMessage
        failureMessage = null
        if (failure == null) broadcast(STATE_STOPPED, "Canlı yayım dayandırıldı.")
        else broadcast(STATE_FAILED, failure)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isStopping = true
        runCatching { liveClient?.disconnect() }
        liveClient = null
        runCatching { stream?.stopStream() }
        runCatching { stream?.release() }
        stream = null
        runCatching { projection?.stop() }
        projection = null
        val roomToClose = activeRoomId
        activeRoomId = ""
        if (roomToClose.isNotBlank()) {
            Thread({ runCatching { TikTokLiveApi(applicationContext).endStream(roomToClose) } }, "TikTokRoomCloser").start()
        }
        super.onDestroy()
    }

    override fun onConnectionStarted(url: String) {
        broadcast(STATE_CONNECTING, "RTMP bağlantısı qurulur…")
    }

    override fun onConnectionSuccess() {
        broadcast(STATE_CONNECTED, "TikTok LIVE bağlantısı aktivdir.")
    }

    override fun onNewBitrate(bitrate: Long) {
        broadcast(STATE_CONNECTED, "Canlı yayım · " + (bitrate / 1000) + " Kbit/s")
    }

    override fun onConnectionFailed(reason: String) {
        failureMessage = "RTMP bağlantısı alınmadı: $reason"
        stopLiveStream()
    }

    override fun onDisconnect() {
        broadcast(STATE_STOPPED, "RTMP bağlantısı kəsildi.")
    }

    override fun onAuthError() {
        failureMessage = "TikTok RTMP icazəni qəbul etmədi."
        stopLiveStream()
    }

    override fun onAuthSuccess() {
        broadcast(STATE_CONNECTED, "RTMP autentifikasiyası uğurludur.")
    }

    private fun startTikTokEvents(username: String) {
        try {
            val client = TikTokLive.newClient(username)
                .configure { settings ->
                    settings.setClientLanguage("en")
                    settings.setPrintToConsole(false)
                    settings.setRetryOnConnectionFailure(true)
                    settings.setRetryConnectionTimeout(Duration.ofSeconds(3))
                }
                .onConnected { _, _ ->
                    broadcast(STATE_EVENTS_CONNECTED, "TikTok LIVE hadisələri qoşuldu.")
                }
                .onRoomInfo { _, event ->
                    val info = event.roomInfo
                    viewerCount = info.viewersCount.coerceAtLeast(0)
                    totalLikes = info.likesCount.coerceAtLeast(0)
                    sendLiveStats()
                }
                .onJoin { _, event ->
                    val user = event.user
                    val name = user.profileName?.takeIf { it.isNotBlank() }
                        ?: user.name?.takeIf { it.isNotBlank() } ?: "İzləyici"
                    synchronized(recentJoiners) {
                        recentJoiners.remove(name)
                        recentJoiners.add(0, name)
                        while (recentJoiners.size > 6) recentJoiners.removeAt(recentJoiners.lastIndex)
                    }
                    if (event.totalUsers > 0) viewerCount = event.totalUsers
                    sendLiveStats()
                }
                .onComment { _, event ->
                    val body = event.text.trim()
                    val isPlayCommand = body.regionMatches(0, "!play", 0, 5, ignoreCase = true) &&
                        (body.length == 5 || body[5].isWhitespace())
                    if (isPlayCommand) {
                        val user = event.user
                        val accountId = user.id ?: 0L
                        val userName = user.name.orEmpty()
                        val displayName = user.profileName?.takeIf { it.isNotBlank() } ?: userName
                        handleMusicRequest(
                            accountId = accountId,
                            userName = userName,
                            displayName = displayName,
                            isFollower = user.isFollower(),
                            query = body.drop(5).trim()
                        )
                    }
                }
                .onLike { _, event ->
                    val user = event.user
                    val name = user.profileName?.takeIf { it.isNotBlank() }
                        ?: user.name?.takeIf { it.isNotBlank() } ?: "İzləyici"
                    likeLeaders.merge(name, event.likes.coerceAtLeast(0).toLong()) { old, added -> old + added }
                    if (event.totalLikes > 0) totalLikes = event.totalLikes
                    sendLiveStats()
                }
                .onError { _, event ->
                    broadcast(
                        STATE_EVENTS_WARNING,
                        "TikTok izləyici statistikası: " +
                            (event.exception.message ?: "bağlantı xətası")
                    )
                }
                .build()
            liveClient = client
            client.connectAsync()
        } catch (error: Throwable) {
            broadcast(
                STATE_EVENTS_WARNING,
                "TikTok statistikası qoşulmadı: " + (error.message ?: error.javaClass.simpleName)
            )
        }
    }

    private fun handleMusicRequest(
        accountId: Long,
        userName: String,
        displayName: String,
        isFollower: Boolean,
        query: String
    ) {
        if (query.isBlank()) {
            broadcast(STATE_REQUEST_REJECTED, "İstifadə: !play mahnı adı")
            return
        }
        val identity = if (accountId > 0L) "id_$accountId" else {
            "name_" + userName.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        }
        if (identity == "name_") return

        val requestId: Long
        synchronized(requestLock) {
            if (pendingMusicRequests.containsKey(identity)) {
                broadcast(STATE_REQUEST_PENDING, "$displayName, əvvəlki musiqi sorğun hələ yoxlanılır.")
                return
            }
            if (!isFollower && requestPreferences.getBoolean("used_$identity", false)) {
                broadcast(
                    STATE_REQUEST_LIMIT,
                    "$displayName, pulsuz musiqi sorğunu artıq istifadə etmisən. Səhifəni izləyərək limitsiz sorğu göndərə bilərsən."
                )
                return
            }
            requestId = musicRequestCounter.incrementAndGet()
            pendingMusicRequests[identity] = requestId
        }

        sendBroadcast(
            Intent(ACTION_MUSIC_REQUEST)
                .setPackage(packageName)
                .putExtra(EXTRA_REQUEST_ID, requestId)
                .putExtra(EXTRA_REQUEST_USER_KEY, identity)
                .putExtra(EXTRA_REQUEST_USER_NAME, displayName)
                .putExtra(EXTRA_REQUEST_QUERY, query)
                .putExtra(EXTRA_REQUEST_IS_FOLLOWER, isFollower)
        )
    }

    private fun completeMusicRequest(intent: Intent) {
        val requestId = intent.getLongExtra(EXTRA_REQUEST_ID, -1L)
        val identity = intent.getStringExtra(EXTRA_REQUEST_USER_KEY).orEmpty()
        val accepted = intent.getBooleanExtra(EXTRA_REQUEST_ACCEPTED, false)
        val isFollower = intent.getBooleanExtra(EXTRA_REQUEST_IS_FOLLOWER, false)
        val displayName = intent.getStringExtra(EXTRA_REQUEST_USER_NAME).orEmpty()
        val query = intent.getStringExtra(EXTRA_REQUEST_QUERY).orEmpty()

        if (requestId <= 0L || identity.isBlank()) return
        synchronized(requestLock) {
            if (pendingMusicRequests[identity] != requestId) return
            pendingMusicRequests.remove(identity)
            if (accepted && !isFollower) {
                requestPreferences.edit().putBoolean("used_$identity", true).apply()
            }
        }

        if (accepted) {
            broadcast(
                STATE_REQUEST_ACCEPTED,
                if (isFollower) "$displayName üçün sorğu növbəyə əlavə edildi: $query"
                else "$displayName üçün 1 pulsuz sorğu qəbul edildi: $query"
            )
        } else {
            broadcast(STATE_REQUEST_REJECTED, "$displayName: $query kataloqda tapılmadı. Sorğu limiti istifadə olunmadı.")
        }
    }

    private fun sendLiveStats() {
        val leaders = JSONArray()
        likeLeaders.entries
            .sortedByDescending { it.value }
            .take(5)
            .forEachIndexed { index, entry ->
                leaders.put(
                    JSONObject()
                        .put("rank", index + 1)
                        .put("name", entry.key)
                        .put("likes", entry.value)
                )
            }

        val joins = JSONArray()
        synchronized(recentJoiners) {
            recentJoiners.forEach { joins.put(it) }
        }

        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATE, STATE_LIVE_STATS)
                .putExtra(EXTRA_VIEWERS_COUNT, viewerCount)
                .putExtra(EXTRA_TOTAL_LIKES, totalLikes)
                .putExtra(EXTRA_LIKE_LEADERS, leaders.toString())
                .putExtra(EXTRA_RECENT_JOINERS, joins.toString())
        )
    }

    private fun broadcast(state: String, message: String) {
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_MESSAGE, message)
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "NOVA TikTok LIVE",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = "Aktiv canlı yayım bildirişi" }
            )
        }
    }

    companion object {
        const val ACTION_START = "com.nova.html2mp4.live.START"
        const val ACTION_STOP = "com.nova.html2mp4.live.STOP"
        const val ACTION_STATUS = "com.nova.html2mp4.live.STATUS"
        const val ACTION_MUSIC_REQUEST = "com.nova.html2mp4.live.MUSIC_REQUEST"
        const val ACTION_COMPLETE_MUSIC_REQUEST = "com.nova.html2mp4.live.COMPLETE_MUSIC_REQUEST"
        const val EXTRA_RTMP_URL = "rtmp_url"
        const val EXTRA_TIKTOK_USERNAME = "tiktok_username"
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_VIEWERS_COUNT = "viewers_count"
        const val EXTRA_TOTAL_LIKES = "total_likes"
        const val EXTRA_LIKE_LEADERS = "like_leaders"
        const val EXTRA_RECENT_JOINERS = "recent_joiners"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        const val EXTRA_STATE = "state"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_REQUEST_USER_KEY = "request_user_key"
        const val EXTRA_REQUEST_USER_NAME = "request_user_name"
        const val EXTRA_REQUEST_QUERY = "request_query"
        const val EXTRA_REQUEST_IS_FOLLOWER = "request_is_follower"
        const val EXTRA_REQUEST_ACCEPTED = "request_accepted"
        const val STATE_CONNECTING = "connecting"
        const val STATE_CONNECTED = "connected"
        const val STATE_FAILED = "failed"
        const val STATE_STOPPED = "stopped"
        const val STATE_LIVE_STATS = "live_stats"
        const val STATE_EVENTS_CONNECTED = "events_connected"
        const val STATE_EVENTS_WARNING = "events_warning"
        const val STATE_REQUEST_ACCEPTED = "request_accepted"
        const val STATE_REQUEST_REJECTED = "request_rejected"
        const val STATE_REQUEST_LIMIT = "request_limit"
        const val STATE_REQUEST_PENDING = "request_pending"
        private const val CHANNEL_ID = "nova_live_stream"
        private const val NOTIFICATION_ID = 7204
        private const val STREAM_WIDTH = 1080
        private const val STREAM_HEIGHT = 1920
        private const val STREAM_FPS = 30
        private const val VIDEO_BITRATE = 4_500_000
        private const val AUDIO_SAMPLE_RATE = 44_100
        private const val AUDIO_BITRATE = 128_000

        fun start(context: android.content.Context, intent: Intent) {
            ContextCompat.startForegroundService(context, intent)
        }

        fun completeMusicRequest(
            context: android.content.Context,
            requestId: Long,
            userKey: String,
            userName: String,
            query: String,
            isFollower: Boolean,
            accepted: Boolean
        ) {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_COMPLETE_MUSIC_REQUEST
                putExtra(EXTRA_REQUEST_ID, requestId)
                putExtra(EXTRA_REQUEST_USER_KEY, userKey)
                putExtra(EXTRA_REQUEST_USER_NAME, userName)
                putExtra(EXTRA_REQUEST_QUERY, query)
                putExtra(EXTRA_REQUEST_IS_FOLLOWER, isFollower)
                putExtra(EXTRA_REQUEST_ACCEPTED, accepted)
            }
            context.startService(intent)
        }

        fun stop(context: android.content.Context) {
            context.startService(
                Intent(context, LiveStreamService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
