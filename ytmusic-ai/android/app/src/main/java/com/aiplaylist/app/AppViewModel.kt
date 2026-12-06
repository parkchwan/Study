package com.aiplaylist.app

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 앱 안 플레이어에 보낼 명령. [nonce] 는 같은 목록·위치라도 다시 보내기 위해. */
data class PlayerRequest(val ids: List<String>, val index: Int, val keepTime: Boolean, val nonce: Int)

enum class Target { MUSIC, YOUTUBE }

const val YT_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"
const val YOUTUBE_PACKAGE = "com.google.android.youtube"

class AppViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        /** 화면 테스트에서 가짜 네트워크를 넣는 곳. 앱에서는 비어 있다. */
        @VisibleForTesting
        var httpForTests: Http? = null
    }

    private val yt = YtMusic(httpForTests ?: UrlHttp())
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)

    var input by mutableStateOf(prefs.getString("lastInput", "") ?: "")
    var autoPlay by mutableStateOf(prefs.getBoolean("autoPlay", false))
        private set
    var tracks by mutableStateOf<List<Track>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var progress by mutableStateOf(0 to 0)
        private set
    /** 검색이 끝날 때마다 1씩 늘어난다 (찾으면 바로 재생 켜짐 처리용). */
    var searchDone by mutableIntStateOf(0)
        private set
    var autoPlayHandled = 0
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var player by mutableStateOf<PlayerRequest?>(null)
        private set
    var nowPlaying by mutableIntStateOf(-1)
    var savedUrl by mutableStateOf<String?>(null)
        private set
    var loggedIn by mutableStateOf(YtMusic.hasLogin(cookie()))
        private set
    private var pendingSaveTitle: String? = null
    private var nonce = 0

    val playable: List<Track> get() = tracks.filter { it.videoId != null }
    private val ids: List<String> get() = playable.map { it.videoId!! }

    fun updateAutoPlay(on: Boolean) {
        autoPlay = on
        prefs.edit { putBoolean("autoPlay", on) }
    }

    fun search(text: String = input) {
        if (searching) return
        val items = SongParser.parse(text)
        if (items.isEmpty()) {
            message = "목록에서 곡을 찾지 못했어요. 한 줄에 한 곡씩 넣어 주세요."
            return
        }
        input = text
        prefs.edit { putString("lastInput", text) }
        searching = true
        progress = 0 to items.size
        tracks = emptyList()
        player = null
        nowPlaying = -1
        savedUrl = null
        viewModelScope.launch {
            val gate = Semaphore(6)
            var done = 0
            val results = items.map { item ->
                async(Dispatchers.IO) {
                    val t = gate.withPermit { yt.find(item) }
                    withContext(Dispatchers.Main) { done++; progress = done to items.size }
                    t
                }
            }.awaitAll()
            val seen = HashSet<String>()
            tracks = results.map { t -> // 서로 다른 줄이 같은 곡으로 찾아지면 한 번만
                if (t.videoId != null && !seen.add(t.videoId)) t.copy(videoId = null, note = "위에 있는 곡과 같아서 뺌") else t
            }
            searching = false
            val found = playable.size
            val miss = tracks.size - found
            message = when {
                found == 0 -> "곡을 하나도 찾지 못했어요. 인터넷 연결을 확인하거나 잠시 뒤 다시 해 보세요."
                miss > 0 -> "${found}곡 찾음 · ${miss}곡은 못 찾았어요"
                else -> "${found}곡을 모두 찾았어요"
            }
            searchDone++
        }
    }

    fun removeAt(trackIndex: Int) {
        val removed = tracks.getOrNull(trackIndex) ?: return
        val currentVid = ids.getOrNull(nowPlaying)
        tracks = tracks.filterIndexed { i, _ -> i != trackIndex }
        val p = player ?: return
        if (removed.videoId == null) return
        val newIds = ids
        if (newIds.isEmpty()) {
            closePlayer()
            return
        }
        val idx = newIds.indexOf(currentVid).takeIf { it >= 0 } ?: nowPlaying.coerceIn(0, newIds.size - 1)
        player = p.copy(ids = newIds, index = idx, keepTime = true, nonce = ++nonce)
    }

    /** 앱 안 플레이어로 [playableIndex] 번째 곡부터 재생. */
    fun playInApp(playableIndex: Int = 0) {
        if (ids.isEmpty()) return
        player = PlayerRequest(ids, playableIndex.coerceIn(0, ids.size - 1), false, ++nonce)
    }

    fun closePlayer() {
        player = null
        nowPlaying = -1
    }

    fun markBlocked(playableIndex: Int) {
        val vid = ids.getOrNull(playableIndex) ?: return
        tracks = tracks.map { if (it.videoId == vid) it.copy(note = "앱 안에서는 재생이 막힌 곡이라 건너뜀 (YouTube Music에서는 나와요)") else it }
    }

    /** 저장 없이 YouTube Music(또는 YouTube) 앱에서 목록 순서대로 재생. */
    fun quickPlay(ctx: Context, target: Target) {
        val list = ids
        if (list.isEmpty() || busy) return
        busy = true
        viewModelScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { yt.quickList(list) } }
            busy = false
            r.onSuccess { q ->
                val notes = mutableListOf<String>()
                if (target == Target.MUSIC && q.musicUrl != null) {
                    openUrl(ctx, q.musicUrl, YT_MUSIC_PACKAGE)
                } else {
                    if (target == Target.MUSIC) notes += "YouTube Music용 임시 목록을 못 만들어 YouTube로 열었어요"
                    openUrl(ctx, q.youtubeUrl, YOUTUBE_PACKAGE)
                }
                if (q.truncated) notes += "바로 재생은 처음 ${YtMusic.QUICK_LIMIT}곡까지만 돼요. 전부 들으려면 저장하세요"
                if (notes.isNotEmpty()) message = notes.joinToString(" · ")
            }.onFailure { message = "열지 못했어요: ${it.message}" }
        }
    }

    fun defaultTitle(): String = "AI 추천 " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(Date())

    /** 원할 때만: 내 YouTube Music 보관함에 비공개 재생목록으로 저장. 로그인이 없으면 [needLogin] 을 부른다. */
    fun save(title: String, needLogin: () -> Unit) {
        val list = ids
        if (list.isEmpty() || busy) return
        val c = cookie()
        if (!YtMusic.hasLogin(c)) {
            pendingSaveTitle = title
            needLogin()
            return
        }
        busy = true
        viewModelScope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) { yt.createPlaylist(title, list, c, System.currentTimeMillis() / 1000) }
            }
            busy = false
            r.onSuccess { id ->
                savedUrl = "https://music.youtube.com/playlist?list=$id"
                message = "‘${title.ifBlank { "AI 추천" }}’ 재생목록으로 저장했어요 (${list.size}곡, 비공개)"
            }.onFailure {
                if (it is NotLoggedInException) {
                    pendingSaveTitle = title
                    message = "로그인이 만료됐어요. 다시 로그인해 주세요."
                    needLogin()
                } else {
                    message = "저장 실패: ${it.message}"
                }
            }
        }
    }

    fun onLoginResult(ok: Boolean, needLogin: () -> Unit) {
        loggedIn = YtMusic.hasLogin(cookie())
        val title = pendingSaveTitle
        pendingSaveTitle = null
        if (ok && loggedIn && title != null) save(title, needLogin)
        else if (!ok && title != null) message = "로그인하지 않아 저장하지 않았어요"
    }

    fun logout() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        loggedIn = false
        message = "로그아웃했어요"
    }

    private fun cookie(): String? = try {
        CookieManager.getInstance().getCookie(YtMusic.ORIGIN)
    } catch (_: Exception) {
        null // WebView 가 없는 기기
    }
}

fun openUrl(ctx: Context, url: String, pkg: String? = null) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (pkg != null) {
        try {
            ctx.startActivity(Intent(intent).setPackage(pkg))
            return
        } catch (_: ActivityNotFoundException) {
            // 앱이 없으면 아래에서 브라우저로
        }
    }
    try {
        ctx.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}
