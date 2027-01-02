package com.nova.html2mp4

import android.content.Context
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal data class TikTokStreamSession(
    val rtmpUrl: String,
    val shareUrl: String,
    val roomId: String
)

/**
 * Kotlin port of the room-creation flow used by fskhri/TiktokGenerateRTMP.
 *
 * TikTok does not publish this Live Studio room-creation endpoint as a stable
 * public API. The server can change its request requirements at any time.
 */
internal class TikTokLiveApi(context: Context) {
    private val sessions = TikTokSessionStore(context.applicationContext)

    fun hasSavedSession(): Boolean = !sessions.readCookies().isNullOrBlank()

    fun generateStreamKey(
        title: String,
        hashtagId: String = "42",
        gameTagId: String = "0",
        enableReplay: Boolean = false,
        closeRoomWhenStreamEnds: Boolean = true,
        regionPriority: String = "",
        matureContent: Boolean = false
    ): TikTokStreamSession {
        require(title.isNotBlank()) { "Yayım başlığı boş ola bilməz." }
        val cookies = sessions.readCookies()
            ?: throw IllegalStateException("Əvvəlcə TikTok hesabına daxil olun.")

        val baseUrl = resolveServerUrl()
        val version = resolveLiveStudioVersion()
        val params = linkedMapOf(
            "aid" to "8311",
            "app_name" to "tiktok_live_studio",
            "channel" to "studio",
            "device_platform" to "windows",
            "priority_region" to regionPriority,
            "live_mode" to "6",
            "version_code" to version,
            "webcast_sdk_version" to version.replace(".", "").replace("0", ""),
            "webcast_language" to "en",
            "app_language" to "en",
            "language" to "en",
            "browser_version" to "5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) TikTokLIVEStudio/0.69.2 Chrome/108.0.5359.215 Electron/22.3.18-tt.8.release.main.44 TTElectron/22.3.18-tt.8.release.main.44 Safari/537.36",
            "browser_name" to "Mozilla",
            "browser_platform" to "Win32",
            "browser_language" to "en-US",
            "screen_height" to "1080",
            "screen_width" to "1920",
            "timezone_name" to "Asia/Baku",
            "device_id" to "7378193331631310352",
            "install_id" to "7378196538524927745"
        )
        val form = linkedMapOf(
            "title" to title.trim(),
            "live_studio" to "1",
            "gen_replay" to enableReplay.toString(),
            "chat_auth" to "1",
            "cover_uri" to "",
            "close_room_when_close_stream" to closeRoomWhenStreamEnds.toString(),
            "hashtag_id" to hashtagId,
            "game_tag_id" to gameTagId,
            "screenshot_cover_status" to "1",
            "live_sub_only" to "0",
            "chat_sub_only_auth" to "2",
            "multi_stream_scene" to "0",
            "gift_auth" to "1",
            "chat_l2" to "1",
            "star_comment_switch" to "true",
            "multi_stream_source" to "1"
        )
        if (matureContent) form["age_restricted"] = "4"

        val response = request(
            url = baseUrl + "webcast/room/create/",
            method = "POST",
            cookies = cookies,
            query = params,
            form = form,
            liveStudioVersion = version
        )
        val root = JSONObject(response)
        val prompts = root.optJSONObject("data")?.opt("prompts")?.toString().orEmpty()
        if (prompts.isNotBlank()) {
            throw IllegalStateException(
                if (prompts.contains("login", ignoreCase = true)) {
                    "TikTok sessiyası etibarsızdır. Yenidən daxil olun."
                } else prompts
            )
        }
        val statusCode = root.optInt("status_code", 0)
        if (statusCode != 0) {
            val message = root.optString("status_msg").ifBlank { "TikTok yayım otağını yaratmadı." }
            throw IllegalStateException(message)
        }

        val data = root.optJSONObject("data")
            ?: throw IllegalStateException("TikTok cavabında yayım məlumatı yoxdur.")
        val streamUrl = data.optJSONObject("stream_url")
            ?.optString("rtmp_push_url")
            .orEmpty()
        if (!streamUrl.startsWith("rtmp://") && !streamUrl.startsWith("rtmps://")) {
            throw IllegalStateException("TikTok etibarlı RTMP ünvanı qaytarmadı.")
        }

        return TikTokStreamSession(
            rtmpUrl = streamUrl,
            shareUrl = data.optString("share_url"),
            roomId = data.opt("room_id")?.toString().orEmpty()
        )
    }

    fun endStream(roomId: String): Boolean {
        val cookies = sessions.readCookies() ?: return false
        val baseUrl = resolveServerUrl()
        val version = resolveLiveStudioVersion()
        val params = linkedMapOf(
            "aid" to "8311",
            "app_name" to "tiktok_live_studio",
            "channel" to "studio",
            "device_platform" to "windows",
            "live_mode" to "6"
        )
        val body = runCatching {
            request(
                url = baseUrl + "webcast/room/finish_abnormal/",
                method = "POST",
                cookies = cookies,
                query = params,
                form = emptyMap(),
                liveStudioVersion = version
            )
        }.getOrNull() ?: return false
        val data = runCatching { JSONObject(body) }.getOrNull() ?: return false
        val prompts = data.optJSONObject("data")?.opt("prompts")
        return data.optInt("status_code", 0) == 0 && prompts == null
    }

    fun checkLogin(): Boolean {
        val cookies = sessions.readCookies() ?: return false
        val body = runCatching {
            request(
                url = "https://studio.tiktok.com/api/live/studio/check_login/",
                method = "GET",
                cookies = cookies,
                liveStudioVersion = "0.99.0"
            )
        }.getOrNull() ?: return false
        return runCatching { JSONObject(body).optInt("status_code", -1) == 0 }.getOrDefault(false)
    }

    private fun resolveServerUrl(): String {
        val dispatchUrl =
            "https://tnc16-platform-useast1a.tiktokv.com/get_domains/v4/?aid=8311&ttwebview_version=1130022001&device_platform=win"
        val result = runCatching {
            val json = JSONObject(request(dispatchUrl, "GET"))
            val actions = json.optJSONObject("data")?.optJSONArray("ttnet_dispatch_actions")
                ?: return@runCatching null
            var discovered: String? = null
            for (index in 0 until actions.length()) {
                val strategy = actions.optJSONObject(index)?.optJSONObject("param")
                    ?.optJSONObject("strategy_info") ?: continue
                val hostKey = strategy.optString("webcast-normal.tiktokv.com")
                if (hostKey.isNotBlank() && hostKey != "null") {
                    var host = hostKey
                    for (nested in 0 until actions.length()) {
                        val nestedStrategy = actions.optJSONObject(nested)?.optJSONObject("param")
                            ?.optJSONObject("strategy_info") ?: continue
                        val resolved = nestedStrategy.optString(hostKey)
                        if (resolved.isNotBlank() && resolved != "null") {
                            host = resolved
                            break
                        }
                    }
                    discovered = "https://$host/"
                    break
                }
            }
            discovered
        }.getOrNull()
        return result?.takeIf { it.startsWith("https://") }
            ?: "https://webcast16-normal-c-useast2a.tiktokv.com/"
    }

    private fun resolveLiveStudioVersion(): String = runCatching {
        val url = "https://tron-sg.bytelemon.com/api/sdk/check_update" +
            "?pid=7393277106664249610&uid=7464643088460875280" +
            "&branch=studio%2Frelease%2Fstable&buildId=0"
        val manifest = JSONObject(request(url, "GET"))
            .optJSONObject("data")?.optJSONObject("manifest")
        manifest?.optJSONObject("win32")?.optString("version")
            ?.takeIf { !it.isNullOrBlank() && it != "null" }
    }.getOrNull() ?: "0.99.0"

    private fun request(
        url: String,
        method: String,
        cookies: String? = null,
        query: Map<String, String> = emptyMap(),
        form: Map<String, String> = emptyMap(),
        liveStudioVersion: String = "0.99.0"
    ): String {
        val finalUrl = if (query.isEmpty()) url else {
            url + (if (url.contains("?")) "&" else "?") + encode(query)
        }
        val connection = (URL(finalUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 25_000
            useCaches = false
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "TikTokLIVEStudio/$liveStudioVersion Chrome/108.0.5359.215 " +
                    "Electron/22.3.18-tt.8.release.main.44 TTElectron/22.3.18-tt.8.release.main.44 Safari/537.36"
            )
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Origin", "https://studio.tiktok.com")
            setRequestProperty("Referer", "https://studio.tiktok.com/")
            cookies?.let { setRequestProperty("Cookie", it) }
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            }
        }
        try {
            if (method == "POST" && form.isNotEmpty()) {
                connection.outputStream.use { it.write(encode(form).toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream: InputStream? = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("TikTok server xətası: HTTP $code")
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(values: Map<String, String>): String = values.entries.joinToString("&") {
        URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }
}
