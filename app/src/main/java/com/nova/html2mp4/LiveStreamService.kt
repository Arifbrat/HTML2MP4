package com.nova.html2mp4

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.view.Surface
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.AudioFileSource
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.library.generic.GenericStream
import io.github.jwdeveloper.tiktok.api.live.LiveClient
import io.github.jwdeveloper.tiktok.client.TikTokLive
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sin

/**
 * Standalone TikTok LIVE scene publisher.
 *
 * Video is drawn into RootEncoder's own SurfaceTexture. Audio is decoded from
 * the selected audio file and sent directly to AAC; Android screen capture,
 * playback capture and microphone capture are never used.
 */
class LiveStreamService : Service(), ConnectChecker {
    private var stream: GenericStream? = null
    private var renderSurface: Surface? = null
    @Volatile private var renderRunning = false
    private var renderThread: Thread? = null
    @Volatile private var failureMessage: String? = null
    @Volatile private var liveClient: LiveClient? = null
    @Volatile private var viewerCount = 0
    @Volatile private var totalLikes = 0
    @Volatile private var activeRoomId = ""
    @Volatile private var trackTitle = "TIKTOK LIVE"
    @Volatile private var trackArtist = "Musiqi seçilməyib"
    @Volatile private var queueTitles: List<String> = emptyList()
    @Volatile private var playing = false
    private val likeLeaders = ConcurrentHashMap<String, Long>()
    private val recentJoiners = Collections.synchronizedList(mutableListOf<String>())
    private val requestPreferences by lazy { getSharedPreferences("tiktok_music_request_limits", MODE_PRIVATE) }
    private val requestLock = Any()
    private val pendingMusicRequests = ConcurrentHashMap<String, Long>()
    private val musicRequestCounter = AtomicLong(0L)
    private var configuredSampleRate = 44_100
    private var configuredStereo = true
    private var currentAudioUri: Uri? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopLiveStream()
            ACTION_COMPLETE_MUSIC_REQUEST -> completeMusicRequest(intent)
            ACTION_SET_TRACK -> setTrack(intent)
            ACTION_SET_PLAYING -> setPlaying(intent.getBooleanExtra(EXTRA_IS_PLAYING, true))
            ACTION_SEEK_TRACK -> seekTrack(intent.getLongExtra(EXTRA_POSITION_MS, 0L))
            ACTION_START -> {
                val rtmpUrl = intent.getStringExtra(EXTRA_RTMP_URL).orEmpty()
                val username = intent.getStringExtra(EXTRA_TIKTOK_USERNAME).orEmpty().trim().removePrefix("@")
                activeRoomId = intent.getStringExtra(EXTRA_ROOM_ID).orEmpty()
                val audio = intent.getStringExtra(EXTRA_AUDIO_URI)?.let(Uri::parse)
                trackTitle = intent.getStringExtra(EXTRA_TRACK_TITLE).orEmpty().ifBlank { "TIKTOK LIVE" }
                trackArtist = intent.getStringExtra(EXTRA_TRACK_ARTIST).orEmpty().ifBlank { "TIKTOK LIVE" }
                queueTitles = parseQueueTitles(intent.getStringExtra(EXTRA_QUEUE_JSON).orEmpty())
                playing = intent.getBooleanExtra(EXTRA_IS_PLAYING, true)
                if (rtmpUrl.isBlank() || username.isBlank() || audio == null) {
                    broadcast(STATE_FAILED, "Yayım üçün RTMP ünvanı, TikTok adı və musiqi faylı tələb olunur.")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                startAsForeground()
                startPublisher(rtmpUrl, username, audio)
            }
        }
        return START_NOT_STICKY
    }

    private fun readAudioFormat(uri: Uri): Pair<Int, Boolean> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(this, uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    return rate to (channels >= 2)
                }
            }
            throw IllegalArgumentException("Audio faylında oxuna bilən səs treki yoxdur.")
        } finally {
            extractor.release()
        }
    }

    private fun startPublisher(rtmpUrl: String, username: String, audioUri: Uri) {
        try {
            currentAudioUri = audioUri
            val (sampleRate, stereo) = readAudioFormat(audioUri)
            configuredSampleRate = sampleRate
            configuredStereo = stereo
            val publisher = GenericStream(applicationContext, this, NoVideoSource(), AudioFileSource(applicationContext, audioUri, true))
            stream = publisher
            check(publisher.prepareVideo(STREAM_WIDTH, STREAM_HEIGHT, VIDEO_BITRATE, STREAM_FPS, 2, 0)) {
                "TikTok LIVE video encoder hazırlana bilmədi."
            }
            check(publisher.prepareAudio(sampleRate, stereo, AUDIO_BITRATE, false, false)) {
                "Musiqi faylının audio formatı encoder üçün hazırlana bilmədi."
            }
            broadcast(STATE_CONNECTING, "TikTok LIVE səhnəsi və musiqi mənbəyi hazırlanır…")
            publisher.startStream(rtmpUrl)
            setPlaying(playing)
            val gl = publisher.getGlInterface()
            val glDeadline = android.os.SystemClock.elapsedRealtime() + 4_000L
            while (!gl.isRunning && android.os.SystemClock.elapsedRealtime() < glDeadline) Thread.sleep(10L)
            check(gl.isRunning) { "TikTok LIVE render səthi vaxtında hazırlanmadı." }
            val texture = publisher.getSurfaceTexture()
            texture.setDefaultBufferSize(STREAM_WIDTH, STREAM_HEIGHT)
            renderSurface = Surface(texture)
            startSceneRenderer()
            startTikTokEvents(username)
        } catch (error: Throwable) {
            failureMessage = error.message ?: "TikTok LIVE yayımını başlatmaq mümkün olmadı."
            stopLiveStream()
        }
    }

    private fun startSceneRenderer() {
        renderRunning = true
        renderThread = Thread({
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD) }
            val frameDuration = 1_000_000_000L / STREAM_FPS
            var nextFrame = System.nanoTime()
            while (renderRunning && !Thread.currentThread().isInterrupted) {
                try {
                    val canvas = renderSurface?.lockCanvas(null)
                    if (canvas != null) {
                        drawScene(canvas, paint)
                        renderSurface?.unlockCanvasAndPost(canvas)
                    }
                } catch (_: Throwable) {
                    if (!renderRunning) break
                }
                nextFrame += frameDuration
                val wait = nextFrame - System.nanoTime()
                if (wait > 0) {
                    try { Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt()) }
                    catch (_: InterruptedException) { break }
                } else if (wait < -frameDuration * 3) nextFrame = System.nanoTime()
            }
        }, "NOVA-Scene-Renderer").apply { isDaemon = true; start() }
    }

    private fun drawScene(c: Canvas, p: Paint) {
        val w = c.width.toFloat()
        val h = c.height.toFloat()
        c.drawColor(Color.rgb(4, 17, 28))
        p.shader = android.graphics.RadialGradient(w * .5f, h * .38f, h * .78f,
            intArrayOf(Color.rgb(18, 75, 97), Color.rgb(8, 36, 54), Color.rgb(4, 17, 28)),
            null, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        p.color = Color.rgb(169, 245, 255); p.textSize = 29f
        c.drawText("TIKTOK LIVE", 54f, 76f, p)
        p.color = Color.rgb(255, 120, 144); p.textSize = 24f
        c.drawRoundRect(RectF(w - 210f, 42f, w - 54f, 92f), 12f, 12f, p)
        p.color = Color.WHITE; p.textSize = 22f
        c.drawText("● LIVE", w - 185f, 75f, p)
        p.color = Color.rgb(155, 200, 213); p.textSize = 23f
        c.drawText("İZLƏYİCİ  $viewerCount     LIKE  $totalLikes", 54f, 132f, p)

        val card = RectF(42f, 205f, w - 42f, h * .60f)
        p.color = Color.argb(220, 7, 28, 43)
        c.drawRoundRect(card, 38f, 38f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = Color.rgb(76, 201, 220)
        c.drawRoundRect(card, 38f, 38f, p); p.style = Paint.Style.FILL
        p.color = Color.rgb(127, 232, 243); p.textSize = 25f
        c.drawText("NOW PLAYING · LIVE AUDIO SIGNAL", card.left + 42f, card.top + 74f, p)
        p.color = Color.WHITE; p.textSize = fitText(p, trackTitle, card.width() - 90f, 68f)
        c.drawText(trackTitle, card.left + 42f, card.top + 190f, p)
        p.color = Color.rgb(156, 200, 212); p.textSize = 30f
        c.drawText(trackArtist, card.left + 42f, card.top + 245f, p)

        val centerY = card.bottom - 105f
        val barWidth = (card.width() - 120f) / 52f
        for (i in 0 until 52) {
            val wave = abs(sin(i * .57 + System.nanoTime() / 450_000_000.0) * kotlin.math.cos(i * .19))
            val bh = if (playing) 18f + (wave * 82f).toFloat() else 8f
            p.color = if (i % 3 == 0) Color.rgb(213, 255, 255) else Color.rgb(64, 229, 244)
            c.drawRoundRect(card.left + 55f + i * barWidth, centerY - bh / 2f,
                card.left + 55f + i * barWidth + barWidth * .48f, centerY + bh / 2f, 8f, 8f, p)
        }

        val lowerTop = h * .64f
        val left = RectF(42f, lowerTop, w * .51f - 12f, h - 82f)
        val right = RectF(w * .51f + 12f, lowerTop, w - 42f, h - 82f)
        p.color = Color.argb(220, 7, 28, 43)
        c.drawRoundRect(left, 28f, 28f, p); c.drawRoundRect(right, 28f, 28f, p)
        p.color = Color.rgb(139, 219, 229); p.textSize = 24f
        c.drawText("NÖVBƏTİ MAHNILAR", left.left + 28f, left.top + 48f, p)
        c.drawText("CANLI İCMA · TOP 3", right.left + 28f, right.top + 48f, p)
        p.color = Color.WHITE; p.textSize = 20f
        queueTitles.take(3).forEachIndexed { index, title ->
            c.drawText("${index + 1}. ${title.take(25)}", left.left + 30f, left.top + 98f + index * 42f, p)
        }
        val leaders = likeLeaders.entries.sortedByDescending { it.value }.take(3)
        leaders.forEachIndexed { index, entry ->
            c.drawText("${index + 1}. ${entry.key.take(18)}  ${entry.value}", right.left + 28f, right.top + 98f + index * 42f, p)
        }
        val latestJoiner = synchronized(recentJoiners) { recentJoiners.firstOrNull() }
        if (latestJoiner != null) {
            p.color = Color.rgb(127, 232, 243); p.textSize = 17f
            c.drawText("Xoş gəldin, ${latestJoiner.take(22)}", right.left + 28f, right.bottom - 28f, p)
        }
        p.color = Color.WHITE; p.textSize = 21f
        c.drawText("TIKTOK LIVE", 54f, h - 35f, p)
        p.color = Color.rgb(111, 168, 183); p.textSize = 18f
        c.drawText("FREQUENCY / LIVE SESSION", w - 360f, h - 35f, p)
    }

    private fun fitText(p: Paint, text: String, maxWidth: Float, preferred: Float): Float {
        var size = preferred
        p.textSize = size
        while (size > 28f && p.measureText(text) > maxWidth) { size -= 2f; p.textSize = size }
        return size
    }

    private fun seekTrack(positionMs: Long) {
        (stream?.audioSource as? AudioFileSource)?.moveTo(positionMs.coerceAtLeast(0L) / 1000.0)
    }

    private fun setPlaying(enabled: Boolean) {
        playing = enabled
        (stream?.audioSource as? AudioFileSource)?.let { source -> if (enabled) source.unMute() else source.mute() }
    }

    private fun parseQueueTitles(raw: String): List<String> = runCatching {
        val json = JSONArray(raw)
        (0 until json.length()).mapNotNull { json.optJSONObject(it)?.optString("title")?.takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    private fun setTrack(intent: Intent) {
        val uri = intent.getStringExtra(EXTRA_AUDIO_URI)?.let(Uri::parse) ?: return
        val publisher = stream ?: return
        val title = intent.getStringExtra(EXTRA_TRACK_TITLE).orEmpty()
        val artist = intent.getStringExtra(EXTRA_TRACK_ARTIST).orEmpty()
        try {
            val (rate, stereo) = readAudioFormat(uri)
            require(rate == configuredSampleRate && stereo == configuredStereo) {
                "Yeni musiqinin audio formatı cari yayım formatından fərqlidir. Yayımı yenidən başladın."
            }
            publisher.changeAudioSource(AudioFileSource(applicationContext, uri, true))
            currentAudioUri = uri
            if (!playing) (publisher.audioSource as? AudioFileSource)?.mute()
            trackTitle = title.ifBlank { "TIKTOK LIVE" }
            trackArtist = artist.ifBlank { "TIKTOK LIVE" }
            queueTitles = parseQueueTitles(intent.getStringExtra(EXTRA_QUEUE_JSON).orEmpty())
            broadcast(STATE_CONNECTED, "Yayımda yeni musiqi: $trackTitle")
        } catch (error: Throwable) {
            broadcast(STATE_EVENTS_WARNING, error.message ?: "Musiqi mənbəyini dəyişmək mümkün olmadı.")
        }
    }

    private fun startAsForeground() {
        val stopIntent = Intent(this, LiveStreamService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(this, 7204, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("TikTok LIVE Companion")
            .setContentText("TikTok LIVE səhnəsi yayımlanır")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                "Yayımı bitir", stopPendingIntent).build())
            .build()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
    }

    private fun stopSceneRenderer() {
        renderRunning = false
        renderThread?.interrupt()
        runCatching { renderThread?.join(700) }
        renderThread = null
        runCatching { renderSurface?.release() }
        renderSurface = null
    }

    private fun stopLiveStream() {
        runCatching { liveClient?.disconnect() }; liveClient = null
        stopSceneRenderer()
        runCatching { stream?.stopStream() }
        runCatching { stream?.release() }
        stream = null
        currentAudioUri = null
        synchronized(requestLock) { pendingMusicRequests.clear() }
        val room = activeRoomId; activeRoomId = ""
        if (room.isNotBlank()) Thread({ runCatching { TikTokLiveApi(applicationContext).endStream(room) } }, "TikTokRoomCloser").start()
        val failure = failureMessage; failureMessage = null
        if (failure == null) broadcast(STATE_STOPPED, "Canlı yayım dayandırıldı.")
        else broadcast(STATE_FAILED, failure)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { liveClient?.disconnect() }; liveClient = null
        stopSceneRenderer()
        runCatching { stream?.stopStream() }; runCatching { stream?.release() }; stream = null
        val room = activeRoomId; activeRoomId = ""
        if (room.isNotBlank()) Thread({ runCatching { TikTokLiveApi(applicationContext).endStream(room) } }, "TikTokRoomCloser").start()
        super.onDestroy()
    }

    override fun onConnectionStarted(url: String) { broadcast(STATE_CONNECTING, "RTMP bağlantısı qurulur…") }
    override fun onConnectionSuccess() { broadcast(STATE_CONNECTED, "TikTok LIVE RTMP bağlantısı aktivdir.") }
    override fun onNewBitrate(bitrate: Long) { broadcast(STATE_CONNECTED, "Canlı yayım · ${bitrate / 1000} Kbit/s") }
    override fun onConnectionFailed(reason: String) { failureMessage = "RTMP bağlantısı alınmadı: $reason"; stopLiveStream() }
    override fun onDisconnect() { playing = false; broadcast(STATE_STOPPED, "RTMP bağlantısı kəsildi.") }
    override fun onAuthError() { failureMessage = "TikTok RTMP autentifikasiyanı qəbul etmədi."; stopLiveStream() }
    override fun onAuthSuccess() { broadcast(STATE_CONNECTED, "RTMP autentifikasiyası uğurludur.") }

    private fun startTikTokEvents(username: String) {
        try {
            val client = TikTokLive.newClient(username).configure { settings ->
                settings.setClientLanguage("en")
                settings.setPrintToConsole(false)
                settings.setRetryOnConnectionFailure(true)
                settings.setRetryConnectionTimeout(Duration.ofSeconds(3))
            }.onConnected { _, _ -> broadcast(STATE_EVENTS_CONNECTED, "TikTok LIVE hadisələri qoşuldu.") }
                .onRoomInfo { _, event ->
                    viewerCount = event.roomInfo.viewersCount.coerceAtLeast(0)
                    totalLikes = event.roomInfo.likesCount.coerceAtLeast(0)
                    sendLiveStats()
                }.onJoin { _, event ->
                    val user = event.user
                    val name = user.profileName?.takeIf { it.isNotBlank() } ?: user.name?.takeIf { it.isNotBlank() } ?: "İzləyici"
                    synchronized(recentJoiners) { recentJoiners.remove(name); recentJoiners.add(0, name); while (recentJoiners.size > 6) recentJoiners.removeAt(recentJoiners.lastIndex) }
                    if (event.totalUsers > 0) viewerCount = event.totalUsers
                    sendLiveStats()
                }.onComment { _, event ->
                    val body = event.text.trim()
                    if (body.regionMatches(0, "!play", 0, 5, true) && (body.length == 5 || body[5].isWhitespace())) {
                        val user = event.user
                        handleMusicRequest(user.id ?: 0L, user.name.orEmpty(),
                            user.profileName?.takeIf { it.isNotBlank() } ?: user.name.orEmpty(),
                            user.isFollower(), body.drop(5).trim())
                    }
                }.onLike { _, event ->
                    val user = event.user
                    val name = user.profileName?.takeIf { it.isNotBlank() } ?: user.name?.takeIf { it.isNotBlank() } ?: "İzləyici"
                    likeLeaders.merge(name, event.likes.coerceAtLeast(0).toLong()) { old, added -> old + added }
                    if (event.totalLikes > 0) totalLikes = event.totalLikes
                    sendLiveStats()
                }.onError { _, event ->
                    broadcast(STATE_EVENTS_WARNING, "TikTok statistikası: " + (event.exception.message ?: "bağlantı xətası"))
                }.build()
            liveClient = client
            client.connectAsync()
        } catch (error: Throwable) {
            broadcast(STATE_EVENTS_WARNING, "TikTok statistikası qoşulmadı: " + (error.message ?: error.javaClass.simpleName))
        }
    }

    private fun handleMusicRequest(accountId: Long, userName: String, displayName: String, isFollower: Boolean, query: String) {
        if (query.isBlank()) { broadcast(STATE_REQUEST_REJECTED, "İstifadə: !play mahnı adı"); return }
        val identity = if (accountId > 0L) "id_$accountId" else "name_" + userName.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        if (identity == "name_") return
        val requestId: Long
        synchronized(requestLock) {
            if (pendingMusicRequests.containsKey(identity)) { broadcast(STATE_REQUEST_PENDING, "$displayName, əvvəlki musiqi sorğun hələ yoxlanılır."); return }
            if (!isFollower && requestPreferences.getBoolean("used_$identity", false)) {
                broadcast(STATE_REQUEST_LIMIT, "$displayName, pulsuz musiqi sorğunu artıq istifadə etmisən. Səhifəni izləyərək limitsiz sorğu göndərə bilərsən.")
                return
            }
            requestId = musicRequestCounter.incrementAndGet()
            pendingMusicRequests[identity] = requestId
        }
        sendBroadcast(Intent(ACTION_MUSIC_REQUEST).setPackage(packageName)
            .putExtra(EXTRA_REQUEST_ID, requestId).putExtra(EXTRA_REQUEST_USER_KEY, identity)
            .putExtra(EXTRA_REQUEST_USER_NAME, displayName).putExtra(EXTRA_REQUEST_QUERY, query)
            .putExtra(EXTRA_REQUEST_IS_FOLLOWER, isFollower))
    }

    private fun completeMusicRequest(intent: Intent) {
        val id = intent.getLongExtra(EXTRA_REQUEST_ID, -1L)
        val identity = intent.getStringExtra(EXTRA_REQUEST_USER_KEY).orEmpty()
        val accepted = intent.getBooleanExtra(EXTRA_REQUEST_ACCEPTED, false)
        val follower = intent.getBooleanExtra(EXTRA_REQUEST_IS_FOLLOWER, false)
        val name = intent.getStringExtra(EXTRA_REQUEST_USER_NAME).orEmpty()
        val query = intent.getStringExtra(EXTRA_REQUEST_QUERY).orEmpty()
        if (id <= 0 || identity.isBlank()) return
        synchronized(requestLock) {
            if (pendingMusicRequests[identity] != id) return
            pendingMusicRequests.remove(identity)
            if (accepted && !follower) requestPreferences.edit().putBoolean("used_$identity", true).apply()
        }
        broadcast(if (accepted) STATE_REQUEST_ACCEPTED else STATE_REQUEST_REJECTED,
            if (accepted) if (follower) "$name üçün sorğu növbəyə əlavə edildi: $query" else "$name üçün 1 pulsuz sorğu qəbul edildi: $query"
            else "$name: $query kataloqda tapılmadı. Sorğu limiti istifadə olunmadı.")
    }

    private fun sendLiveStats() {
        val leaders = JSONArray()
        likeLeaders.entries.sortedByDescending { it.value }.take(5).forEachIndexed { index, entry ->
            leaders.put(JSONObject().put("rank", index + 1).put("name", entry.key).put("likes", entry.value))
        }
        val joins = JSONArray()
        synchronized(recentJoiners) { recentJoiners.forEach { joins.put(it) } }
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_STATE, STATE_LIVE_STATS).putExtra(EXTRA_VIEWERS_COUNT, viewerCount)
            .putExtra(EXTRA_TOTAL_LIKES, totalLikes).putExtra(EXTRA_LIKE_LEADERS, leaders.toString())
            .putExtra(EXTRA_RECENT_JOINERS, joins.toString()))
    }

    private fun broadcast(state: String, message: String) {
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_STATE, state).putExtra(EXTRA_MESSAGE, message))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "TikTok LIVE Companion", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "TikTok LIVE yayım bildirişləri" })
        }
    }

    companion object {
        const val ACTION_START = "com.nova.html2mp4.live.START"
        const val ACTION_STOP = "com.nova.html2mp4.live.STOP"
        const val ACTION_STATUS = "com.nova.html2mp4.live.STATUS"
        const val ACTION_MUSIC_REQUEST = "com.nova.html2mp4.live.MUSIC_REQUEST"
        const val ACTION_COMPLETE_MUSIC_REQUEST = "com.nova.html2mp4.live.COMPLETE_MUSIC_REQUEST"
        const val ACTION_SET_TRACK = "com.nova.html2mp4.live.SET_TRACK"
        const val ACTION_SET_PLAYING = "com.nova.html2mp4.live.SET_PLAYING"
        const val ACTION_SEEK_TRACK = "com.nova.html2mp4.live.SEEK_TRACK"
        const val EXTRA_RTMP_URL = "rtmp_url"
        const val EXTRA_TIKTOK_USERNAME = "tiktok_username"
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_AUDIO_URI = "audio_uri"
        const val EXTRA_TRACK_TITLE = "track_title"
        const val EXTRA_TRACK_ARTIST = "track_artist"
        const val EXTRA_IS_PLAYING = "is_playing"
        const val EXTRA_POSITION_MS = "position_ms"
        const val EXTRA_QUEUE_JSON = "queue_json"
        const val EXTRA_VIEWERS_COUNT = "viewers_count"
        const val EXTRA_TOTAL_LIKES = "total_likes"
        const val EXTRA_LIKE_LEADERS = "like_leaders"
        const val EXTRA_RECENT_JOINERS = "recent_joiners"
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
        private const val AUDIO_BITRATE = 128_000

        fun start(context: android.content.Context, intent: Intent) { ContextCompat.startForegroundService(context, intent) }
        fun completeMusicRequest(context: android.content.Context, requestId: Long, userKey: String,
            userName: String, query: String, isFollower: Boolean, accepted: Boolean) {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_COMPLETE_MUSIC_REQUEST
                putExtra(EXTRA_REQUEST_ID, requestId); putExtra(EXTRA_REQUEST_USER_KEY, userKey)
                putExtra(EXTRA_REQUEST_USER_NAME, userName); putExtra(EXTRA_REQUEST_QUERY, query)
                putExtra(EXTRA_REQUEST_IS_FOLLOWER, isFollower); putExtra(EXTRA_REQUEST_ACCEPTED, accepted)
            }
            context.startService(intent)
        }
        fun stop(context: android.content.Context) {
            context.startService(Intent(context, LiveStreamService::class.java).setAction(ACTION_STOP))
        }
        fun seekTo(context: android.content.Context, positionMs: Long) {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_SEEK_TRACK; putExtra(EXTRA_POSITION_MS, positionMs)
            }
            context.startService(intent)
        }
        fun setPlaying(context: android.content.Context, enabled: Boolean) {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_SET_PLAYING; putExtra(EXTRA_IS_PLAYING, enabled)
            }
            context.startService(intent)
        }
        fun setTrack(context: android.content.Context, uri: Uri, title: String, artist: String, queueJson: String = "[]") {
            val intent = Intent(context, LiveStreamService::class.java).apply {
                action = ACTION_SET_TRACK; putExtra(EXTRA_AUDIO_URI, uri.toString())
                putExtra(EXTRA_TRACK_TITLE, title); putExtra(EXTRA_TRACK_ARTIST, artist); putExtra(EXTRA_QUEUE_JSON, queueJson)
            }
            context.startService(intent)
        }
    }
}
