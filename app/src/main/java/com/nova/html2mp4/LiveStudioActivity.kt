package com.nova.html2mp4

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * Standalone live studio with its own renderer and file-based audio source.
 */
class LiveStudioActivity : ComponentActivity() {
    private data class Track(val uri: Uri, val title: String, val artist: String)

    private val queue = mutableListOf<Track>()
    private var currentIndex = 0
    private var mediaPlayer: MediaPlayer? = null
    private var streamSession: TikTokStreamSession? = null
    private val api by lazy { TikTokLiveApi(applicationContext) }
    private val preferences by lazy { getSharedPreferences("live_studio_settings", MODE_PRIVATE) }
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var isPreparingPlayer = false
    private var isSeeking = false

    private lateinit var root: LinearLayout
    private lateinit var loginStatus: TextView
    private lateinit var liveStatus: TextView
    private lateinit var titleInput: android.widget.EditText
    private lateinit var tiktokUsernameInput: android.widget.EditText
    private lateinit var nowPlaying: TextView
    private lateinit var artistLabel: TextView
    private lateinit var nextLabel: TextView
    private lateinit var playbackButton: Button
    private lateinit var progressSeek: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var createRoomButton: Button
    private lateinit var startLiveButton: Button
    private lateinit var eventInfo: TextView
    private lateinit var coverImage: ImageView
    private lateinit var streamProgress: ProgressBar

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshLoginState()
        }

    private val audioPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val name = queryDisplayName(uri).substringBeforeLast('.').ifBlank { "Yeni musiqi" }
                queue.add(Track(uri, name, "TikTok LIVE playlist"))
                if (queue.size == 1) {
                    currentIndex = 0
                    playCurrentTrack()
                } else {
                    updateTrackLabels()
                }
                toast("Musiqi siyahıya əlavə edildi.")
            }
        }

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LiveStreamService.ACTION_MUSIC_REQUEST) {
                handleMusicRequest(intent)
                return
            }
            if (intent?.action != LiveStreamService.ACTION_STATUS) return
            val state = intent.getStringExtra(LiveStreamService.EXTRA_STATE).orEmpty()
            val message = intent.getStringExtra(LiveStreamService.EXTRA_MESSAGE).orEmpty()
            if (message.isNotBlank() && state != LiveStreamService.STATE_LIVE_STATS) {
                liveStatus.text = message
            }
            when (state) {
                LiveStreamService.STATE_LIVE_STATS -> renderLiveStats(intent)
                LiveStreamService.STATE_REQUEST_ACCEPTED,
                LiveStreamService.STATE_REQUEST_REJECTED,
                LiveStreamService.STATE_REQUEST_LIMIT,
                LiveStreamService.STATE_REQUEST_PENDING -> {
                    liveStatus.text = message
                    liveStatus.setTextColor(
                        if (state == LiveStreamService.STATE_REQUEST_ACCEPTED) Color.rgb(76, 224, 161)
                        else Color.rgb(255, 201, 92)
                    )
                }
                LiveStreamService.STATE_EVENTS_CONNECTED -> {
                    if (!liveStatus.text.toString().contains("aktiv")) liveStatus.text = message
                }
                LiveStreamService.STATE_EVENTS_WARNING -> {
                    if (message.isNotBlank()) eventInfo.text = message + "\n" + eventInfo.text
                }
                LiveStreamService.STATE_CONNECTED -> {
                    startLiveButton.text = "YAYIMI DAYANDIR"
                    liveStatus.setTextColor(Color.rgb(76, 224, 161))
                }
                LiveStreamService.STATE_FAILED -> {
                    startLiveButton.text = "YAYIMA BAŞLA"
                    liveStatus.setTextColor(Color.rgb(255, 112, 112))
                }
                LiveStreamService.STATE_STOPPED -> {
                    startLiveButton.text = "YAYIMA BAŞLA"
                    liveStatus.setTextColor(Color.LTGRAY)
                }
                else -> liveStatus.setTextColor(Color.rgb(255, 201, 92))
            }
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            val player = mediaPlayer
            if (player != null && player.isPlaying && !isSeeking) {
                val duration = player.duration.coerceAtLeast(0)
                val position = player.currentPosition.coerceAtLeast(0)
                progressSeek.max = duration.coerceAtLeast(1)
                progressSeek.progress = position.coerceIn(0, progressSeek.max)
                timeLabel.text = formatTime(position) + " / " + formatTime(duration)
            }
            handler.postDelayed(this, 500L)
        }
    }

    @SuppressLint("SetSystemUiVisibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(7, 10, 17)
        window.navigationBarColor = Color.rgb(7, 10, 17)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        val audio = intent.getStringExtra(EXTRA_AUDIO_URI)
        if (!audio.isNullOrBlank()) {
            val uri = runCatching { Uri.parse(audio) }.getOrNull()
            if (uri != null) {
                queue.add(
                    Track(
                        uri,
                        intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "İndi səslənir" },
                        intent.getStringExtra(EXTRA_ARTIST).orEmpty().ifBlank { "TikTok LIVE" }
                    )
                )
            }
        }
        buildUi()
        if (queue.isNotEmpty()) playCurrentTrack()
        refreshLoginState()
        handler.post(progressTick)
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(24))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(13, 19, 31), Color.rgb(5, 8, 15), Color.rgb(11, 12, 22))
            )
        }
        val scroll = android.widget.ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            addView(root)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("TIKTOK LIVE COMPANION", 10, Color.rgb(115, 201, 255), true))
            addView(label("TikTok LIVE Studio", 23, Color.WHITE, true), params(top = 3))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(pillButton("TIKTOK GİRİŞİ", Color.rgb(29, 36, 52)) {
            loginLauncher.launch(Intent(this, TikTokLoginActivity::class.java))
        })
        root.addView(header, params(bottom = 14))

        val statusCard = card()
        statusCard.addView(label("HESABIN VƏ YAYIM", 10, Color.rgb(140, 153, 176), true))
        loginStatus = label("TikTok sessiyası yoxlanılır…", 13, Color.LTGRAY)
        statusCard.addView(loginStatus, params(top = 7))
        liveStatus = label("Yayım hələ başlamayıb", 13, Color.LTGRAY)
        statusCard.addView(liveStatus, params(top = 5))
        root.addView(statusCard, params(bottom = 15))

        val sceneCard = card()
        sceneCard.addView(label("TIKTOK LIVE · OSCILLOSCOPE", 12, Color.rgb(115, 225, 242), true))
        sceneCard.addView(label("Yayım səhnəsi tətbiqin ayrıca render mühərrikində yaradılır. Telefon ekranı yayıma daxil edilmir.", 12, Color.rgb(177, 204, 216)), params(top = 8))
        root.addView(sceneCard, params(bottom = 15))

        val playerCard = card()
        playerCard.addView(label("NOW PLAYING", 10, Color.rgb(115, 201, 255), true))
        coverImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackground(GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(45, 67, 98), Color.rgb(20, 25, 41))
            ).apply { cornerRadius = dp(24).toFloat() })
            clipToOutline = true
        }
        playerCard.addView(coverImage, LinearLayout.LayoutParams(dp(224), dp(224)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(14)
            bottomMargin = dp(14)
        })
        nowPlaying = label("Musiqi seçilməyib", 20, Color.WHITE, true)
        nowPlaying.gravity = Gravity.CENTER
        playerCard.addView(nowPlaying)
        artistLabel = label("TikTok LIVE", 13, Color.rgb(164, 175, 194))
        artistLabel.gravity = Gravity.CENTER
        playerCard.addView(artistLabel, params(top = 4))
        progressSeek = SeekBar(this).apply {
            max = 1
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) isSeeking = true
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isSeeking = true
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val player = mediaPlayer
                    val target = seekBar?.progress ?: 0
                    if (player != null && player.duration > 0) runCatching { player.seekTo(target) }
                    if (startLiveButton.text.toString().contains("DAYANDIR")) {
                        LiveStreamService.seekTo(this@LiveStudioActivity, target.toLong())
                    }
                    isSeeking = false
                }
            })
        }
        playerCard.addView(progressSeek, params(top = 10))
        timeLabel = label("00:00 / 00:00", 11, Color.rgb(151, 162, 182))
        timeLabel.gravity = Gravity.CENTER
        playerCard.addView(timeLabel, params(top = 1))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        controls.addView(pillButton("ƏVVƏLKİ", Color.rgb(32, 40, 57)) { playPrevious() }, weightParams(1f))
        playbackButton = pillButton("PLAY", Color.rgb(77, 155, 224)) { togglePlayback() }
        controls.addView(playbackButton, weightParams(1.2f, start = 8, end = 8))
        controls.addView(pillButton("NÖVBƏTİ", Color.rgb(32, 40, 57)) { playNext() }, weightParams(1f))
        playerCard.addView(controls, params(top = 12))
        root.addView(playerCard, params(bottom = 15))

        val queueCard = card()
        queueCard.addView(label("NÖVBƏTİ MUSİQİ", 10, Color.rgb(140, 153, 176), true))
        queueCard.addView(label("LIVE şərhində: !play mahnı adı  ·  1 pulsuz sorğu, izləyicilərə limitsiz", 11, Color.rgb(177, 187, 204)), params(top = 6))
        queueCard.addView(label("Sorğular əvvəlcədən əlavə etdiyin, yayım hüququ olan audio fayllarda axtarılır.", 11, Color.rgb(140, 153, 176)), params(top = 4))
        nextLabel = label("Növbədə musiqi yoxdur", 14, Color.WHITE, true)
        queueCard.addView(nextLabel, params(top = 8))
        queueCard.addView(pillButton("PLAYLISTƏ MUSİQİ ƏLAVƏ ET  +", Color.rgb(34, 44, 64)) {
            audioPicker.launch(arrayOf("audio/*"))
        }, params(top = 12))
        root.addView(queueCard, params(bottom = 15))

        val settingsCard = card()
        settingsCard.addView(label("TIKTOK LIVE BAŞLIĞI", 10, Color.rgb(140, 153, 176), true))
        titleInput = android.widget.EditText(this).apply {
            setText(intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "TikTok LIVE Music" })
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 14f
            setSingleLine(true)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = rounded(Color.rgb(24, 31, 46), 12)
        }
        settingsCard.addView(titleInput, params(top = 8))
        tiktokUsernameInput = android.widget.EditText(this).apply {
            setText(preferences.getString("tiktok_host_username", "").orEmpty())
            hint = "@istifadəçi_adı"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 14f
            setSingleLine(true)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = rounded(Color.rgb(24, 31, 46), 12)
        }
        settingsCard.addView(label("CANLI HESABIN İSTİFADƏÇİ ADI", 10, Color.rgb(140, 153, 176), true), params(top = 12))
        settingsCard.addView(tiktokUsernameInput, params(top = 7))
        tiktokUsernameInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                preferences.edit().putString(
                    "tiktok_host_username",
                    tiktokUsernameInput.text.toString().trim().removePrefix("@")
                ).apply()
            }
        }
        createRoomButton = pillButton("TIKTOK YAYIM OTAĞI YARAT", Color.rgb(34, 84, 125)) {
            createTikTokRoom()
        }
        settingsCard.addView(createRoomButton, params(top = 11))
        startLiveButton = pillButton("YAYIMA BAŞLA", Color.rgb(22, 132, 94)) {
            if (streamSession != null) {
                if (startLiveButton.text.toString().contains("DAYANDIR")) stopLive()
                else startStandaloneStream()
            } else {
                toast("Əvvəlcə TikTok yayım otağı yaradın.")
            }
        }
        startLiveButton.isEnabled = false
        settingsCard.addView(startLiveButton, params(top = 8))
        streamProgress = ProgressBar(this).apply { visibility = View.GONE }
        settingsCard.addView(streamProgress, params(top = 8))
        root.addView(settingsCard, params(bottom = 15))

        val eventsCard = card()
        eventsCard.addView(label("CANLI İZLƏYİCİLƏR VƏ BƏYƏNMƏ SIRALAMASI", 10, Color.rgb(140, 153, 176), true))
        eventInfo = label(
            "Canlı yayım başlayanda izləyici sayı, son qoşulanlar və bəyənmə liderləri burada görünəcək.",
            12,
            Color.rgb(177, 187, 204)
        )
        eventsCard.addView(eventInfo, params(top = 8))
        root.addView(eventsCard)

        setContentView(scroll)
    }

    /**
     * !play currently searches the owner's imported, rights-cleared playlist.
     * It never extracts audio from YouTube or another restricted streaming site.
     */
    private fun handleMusicRequest(intent: Intent) {
        val requestId = intent.getLongExtra(LiveStreamService.EXTRA_REQUEST_ID, -1L)
        val userKey = intent.getStringExtra(LiveStreamService.EXTRA_REQUEST_USER_KEY).orEmpty()
        val userName = intent.getStringExtra(LiveStreamService.EXTRA_REQUEST_USER_NAME).orEmpty()
        val query = intent.getStringExtra(LiveStreamService.EXTRA_REQUEST_QUERY).orEmpty()
        val isFollower = intent.getBooleanExtra(LiveStreamService.EXTRA_REQUEST_IS_FOLLOWER, false)

        if (queue.isEmpty()) {
            liveStatus.text = "Musiqi kataloqu boşdur. Əvvəlcə yayım hüququ olan audio faylları əlavə et."
            finishMusicRequest(requestId, userKey, userName, query, isFollower, false)
            return
        }

        val exactIndex = queue.indexOfFirst { it.title.equals(query, ignoreCase = true) }
        val matchIndex = if (exactIndex >= 0) exactIndex else {
            queue.indexOfFirst {
                it.title.contains(query, ignoreCase = true) ||
                    (query.length >= 4 && query.contains(it.title, ignoreCase = true))
            }
        }
        if (matchIndex < 0) {
            liveStatus.text = "Sorğu tapılmadı: $query. Mövcud audio kataloquna uyğun ad yazılmalıdır."
            finishMusicRequest(requestId, userKey, userName, query, isFollower, false)
            return
        }

        val matched = queue[matchIndex]
        val trackToQueue = if (matchIndex == currentIndex) {
            matched.copy()
        } else {
            queue.removeAt(matchIndex).also {
                if (matchIndex < currentIndex) currentIndex--
            }
        }
        val insertionIndex = (currentIndex + 1).coerceIn(0, queue.size)
        queue.add(insertionIndex, trackToQueue)
        val shouldStartNow = mediaPlayer == null ||
            (!isPreparingPlayer && mediaPlayer?.isPlaying != true)
        if (shouldStartNow) {
            currentIndex = insertionIndex
            playCurrentTrack()
        }
        updateTrackLabels()
        liveStatus.text = if (isFollower) {
            "$userName · izləyici sorğusu növbəyə əlavə edildi: ${matched.title}"
        } else {
            "$userName · pulsuz sorğu növbəyə əlavə edildi: ${matched.title}"
        }
        finishMusicRequest(requestId, userKey, userName, query, isFollower, true)
    }

    private fun finishMusicRequest(
        requestId: Long,
        userKey: String,
        userName: String,
        query: String,
        isFollower: Boolean,
        accepted: Boolean
    ) {
        LiveStreamService.completeMusicRequest(
            this,
            requestId,
            userKey,
            userName,
            query,
            isFollower,
            accepted
        )
    }

    private fun renderLiveStats(intent: Intent) {
        val viewers = intent.getIntExtra(LiveStreamService.EXTRA_VIEWERS_COUNT, 0)
        val likes = intent.getIntExtra(LiveStreamService.EXTRA_TOTAL_LIKES, 0)
        val leaders = runCatching {
            JSONArray(intent.getStringExtra(LiveStreamService.EXTRA_LIKE_LEADERS).orEmpty())
        }.getOrDefault(JSONArray())
        val joiners = runCatching {
            JSONArray(intent.getStringExtra(LiveStreamService.EXTRA_RECENT_JOINERS).orEmpty())
        }.getOrDefault(JSONArray())

        val text = StringBuilder()
            .append("CANLI İZLƏYİCİ: ").append(viewers)
            .append("     BƏYƏNMƏ: ").append(likes)
            .append("\n\nBƏYƏNMƏ LİDERLƏRİ")
        if (leaders.length() == 0) {
            text.append("\nHələ bəyənmə hadisəsi gəlməyib.")
        } else {
            for (i in 0 until leaders.length()) {
                val item = leaders.optJSONObject(i) ?: continue
                text.append("\n")
                    .append(item.optInt("rank")).append(". ")
                    .append(item.optString("name"))
                    .append("  ·  ")
                    .append(item.optLong("likes")).append(" bəyənmə")
            }
        }
        text.append("\n\nSON QOŞULANLAR")
        if (joiners.length() == 0) {
            text.append("\nYeni qoşulma hadisəsi yoxdur.")
        } else {
            for (i in 0 until joiners.length()) {
                if (i > 0) text.append("  ·  ")
                text.append(joiners.optString(i))
            }
        }
        eventInfo.text = text.toString()
    }

    private fun createTikTokRoom() {
        val title = titleInput.text.toString().trim()
        if (title.isBlank()) {
            toast("Yayım başlığını yazın.")
            return
        }
        val hostUsername = tiktokUsernameInput.text.toString().trim().removePrefix("@")
        if (hostUsername.isBlank()) {
            toast("Canlı TikTok istifadəçi adınızı daxil edin.")
            tiktokUsernameInput.requestFocus()
            return
        }
        preferences.edit().putString("tiktok_host_username", hostUsername).apply()
        if (!api.hasSavedSession()) {
            toast("Əvvəlcə TikTok hesabına daxil olun.")
            loginLauncher.launch(Intent(this, TikTokLoginActivity::class.java))
            return
        }

        createRoomButton.isEnabled = false
        streamProgress.visibility = View.VISIBLE
        liveStatus.text = "TikTok yayım otağı yaradılır…"
        io.execute {
            val outcome = runCatching { api.generateStreamKey(title = title) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                createRoomButton.isEnabled = true
                streamProgress.visibility = View.GONE
                outcome.onSuccess { session ->
                    streamSession = session
                    startLiveButton.isEnabled = true
                    liveStatus.text = "Yayım otağı hazırdır. TikTok LIVE səhnəsi və musiqi mənbəyi başladılmağa hazırdır."
                    createRoomButton.text = "YAYIM OTAĞI HAZIRDIR"
                    if (session.shareUrl.isNotBlank()) {
                        eventInfo.text = "Yayım linki: " + session.shareUrl +
                            "\nCanlı statistikalar yayım başladıqdan sonra görünəcək."
                    }
                }.onFailure { error ->
                    liveStatus.text = error.message ?: "TikTok yayım otağı yaradıla bilmədi."
                    toast(liveStatus.text.toString())
                }
            }
        }
    }

    private fun buildQueueJson(): String {
        val result = JSONArray()
        if (queue.size > 1) {
            for (offset in 1..3) {
                val track = queue[(currentIndex + offset) % queue.size]
                result.put(JSONObject().put("title", track.title).put("artist", track.artist))
            }
        }
        return result.toString()
    }

    private fun startStandaloneStream() {
        val session = streamSession ?: return toast("Əvvəlcə TikTok yayım otağı yaradın.")
        val track = queue.getOrNull(currentIndex) ?: return toast("Yayım üçün əvvəlcə musiqi faylı əlavə edin.")
        val username = tiktokUsernameInput.text.toString().trim().removePrefix("@")
        if (username.isBlank()) return toast("TikTok istifadəçi adını daxil edin.")
        val serviceIntent = Intent(this, LiveStreamService::class.java).apply {
            action = LiveStreamService.ACTION_START
            putExtra(LiveStreamService.EXTRA_RTMP_URL, session.rtmpUrl)
            putExtra(LiveStreamService.EXTRA_TIKTOK_USERNAME, username)
            putExtra(LiveStreamService.EXTRA_ROOM_ID, session.roomId)
            putExtra(LiveStreamService.EXTRA_AUDIO_URI, track.uri.toString())
            putExtra(LiveStreamService.EXTRA_TRACK_TITLE, track.title)
            putExtra(LiveStreamService.EXTRA_TRACK_ARTIST, track.artist)
            putExtra(LiveStreamService.EXTRA_QUEUE_JSON, buildQueueJson())
            putExtra(LiveStreamService.EXTRA_IS_PLAYING, mediaPlayer?.isPlaying == true)
        }
        LiveStreamService.start(this, serviceIntent)
        liveStatus.text = "TikTok LIVE səhnəsi və musiqisi hazırlanır…"
        startLiveButton.text = "YAYIMI DAYANDIR"
    }

    private fun stopLive() {
        LiveStreamService.stop(this)
        startLiveButton.text = "YAYIMA BAŞLA"
        liveStatus.text = "Yayım dayandırılır…"
        streamSession = null
        startLiveButton.isEnabled = false
    }

    private fun endGeneratedRoomOnly() {
        val session = streamSession ?: return
        io.execute { api.endStream(session.roomId) }
        streamSession = null
        startLiveButton.isEnabled = false
        liveStatus.text = "Yayım otağı bağlandı."
    }

    private fun refreshLoginState() {
        val saved = api.hasSavedSession()
        loginStatus.text = if (saved) {
            "TikTok sessiyası bu cihazda mövcuddur."
        } else {
            "TikTok hesabı qoşulmayıb."
        }
    }

    private fun updateTrackLabels() {
        val current = queue.getOrNull(currentIndex)
        nowPlaying.text = current?.title ?: "Musiqi seçilməyib"
        artistLabel.text = current?.artist ?: "TikTok LIVE"
        val next = queue.getOrNull(currentIndex + 1)
        nextLabel.text = next?.let { it.title + "  ·  " + it.artist } ?: "Növbədə musiqi yoxdur"
        coverImage.setImageURI(null)
        val cover = intent.getStringExtra(EXTRA_COVER_URI)
        if (currentIndex == 0 && !cover.isNullOrBlank()) {
            runCatching { coverImage.setImageURI(Uri.parse(cover)) }
        }
        
    }

    private fun playCurrentTrack() {
        val track = queue.getOrNull(currentIndex) ?: return
        releasePlayer()
        updateTrackLabels()
        isPreparingPlayer = true
        playbackButton.text = "YÜKLƏNİR"
        val nextPlayer = MediaPlayer()
        mediaPlayer = nextPlayer
        try {
            nextPlayer.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            nextPlayer.setOnPreparedListener { player ->
                isPreparingPlayer = false
                player.setVolume(0f, 0f)
                player.start()
                playbackButton.text = "PAUZA"
                updateTrackLabels()
                if (startLiveButton.text.toString().contains("DAYANDIR")) {
                    LiveStreamService.setTrack(this, track.uri, track.title, track.artist, buildQueueJson())
                    LiveStreamService.setPlaying(this, true)
                }
            }
            nextPlayer.setOnCompletionListener {
                playNext()
            }
            nextPlayer.setOnErrorListener { _, _, _ ->
                isPreparingPlayer = false
                playbackButton.text = "PLAY"
                liveStatus.text = "Musiqini oxutmaq mümkün olmadı."
                true
            }
            nextPlayer.setDataSource(this, track.uri)
            nextPlayer.prepareAsync()
        } catch (error: Throwable) {
            isPreparingPlayer = false
            playbackButton.text = "PLAY"
            toast("Musiqi açılmadı: " + (error.message ?: "naməlum xəta"))
        }
    }

    private fun togglePlayback() {
        val player = mediaPlayer
        if (player == null) {
            if (queue.isEmpty()) audioPicker.launch(arrayOf("audio/*")) else playCurrentTrack()
            return
        }
        if (isPreparingPlayer) return
        runCatching {
            if (player.isPlaying) {
                player.pause()
                playbackButton.text = "PLAY"
            } else {
                player.start()
                playbackButton.text = "PAUZA"
            }
            LiveStreamService.setPlaying(this, player.isPlaying)
        }
    }

    private fun playNext() {
        if (queue.isEmpty()) return
        if (currentIndex < queue.lastIndex) {
            currentIndex++
            playCurrentTrack()
        } else {
            currentIndex = 0
            playCurrentTrack()
        }
    }

    private fun playPrevious() {
        if (queue.isEmpty()) return
        val player = mediaPlayer
        if (player != null && runCatching { player.currentPosition > 4_000 }.getOrDefault(false)) {
            runCatching { player.seekTo(0) }
            return
        }
        currentIndex = if (currentIndex > 0) currentIndex - 1 else queue.lastIndex
        playCurrentTrack()
    }

    private fun releasePlayer(scheduleTick: Boolean = true) {
        handler.removeCallbacks(progressTick)
        runCatching { mediaPlayer?.setOnCompletionListener(null) }
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        if (scheduleTick && !isFinishing && !isDestroyed) handler.post(progressTick)
    }

    private fun queryDisplayName(uri: Uri): String {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else "Yeni musiqi"
                } ?: "Yeni musiqi"
        }.getOrDefault("Yeni musiqi")
    }

    private fun formatTime(milliseconds: Int): String {
        val seconds = (milliseconds / 1000).coerceAtLeast(0)
        return String.format("%02d:%02d", seconds / 60, seconds % 60)
    }

    private fun refreshReceiver() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            serviceReceiver,
            IntentFilter().apply {
                addAction(LiveStreamService.ACTION_STATUS)
                addAction(LiveStreamService.ACTION_MUSIC_REQUEST)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    override fun onResume() {
        super.onResume()
        refreshLoginState()
        refreshReceiver()
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressTick)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(serviceReceiver) }
            receiverRegistered = false
        }
        if (isFinishing) {
            if (streamSession != null) stopLive()
        }
        releasePlayer(scheduleTick = false)
        io.shutdown()
        super.onDestroy()
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rounded(Color.rgb(21, 28, 42), 22)
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pillButton(value: String, color: Int, action: () -> Unit): Button =
        Button(this).apply {
            text = value
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(color, 14)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            minHeight = dp(44)
            setOnClickListener { action() }
        }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun params(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply {
            if (top > 0) topMargin = dp(top)
            if (bottom > 0) bottomMargin = dp(bottom)
        }

    private fun weightParams(weight: Float, start: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(0, dp(46), weight).apply {
            if (start > 0) marginStart = dp(start)
            if (end > 0) marginEnd = dp(end)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_AUDIO_URI = "live_audio_uri"
        const val EXTRA_COVER_URI = "live_cover_uri"
        const val EXTRA_TITLE = "live_track_title"
        const val EXTRA_ARTIST = "live_track_artist"
    }
}
