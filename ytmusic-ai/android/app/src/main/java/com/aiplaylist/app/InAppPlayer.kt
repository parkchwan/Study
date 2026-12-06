package com.aiplaylist.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONArray

/**
 * YouTube 의 공식 임베드 플레이어(IFrame API)로 목록을 순서대로 재생한다.
 * 저작권자가 외부 재생을 막은 곡은 오류가 나므로 건너뛴다.
 * YouTube 정책상 백그라운드 재생은 하지 않는다: 앱이 화면에서 사라지면 일시정지.
 */
private val PLAYER_HTML = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{width:100%;height:100%}</style>
</head><body><div id="p"></div><script>
var player = null, ready = false, pending = null;
function onYouTubeIframeAPIReady() {
  player = new YT.Player('p', {
    width: '100%', height: '100%',
    playerVars: { autoplay: 1, playsinline: 1, rel: 0 },
    events: {
      onReady: function () { ready = true; if (pending) { var p = pending; pending = null; load(p[0], p[1], p[2]); } },
      onStateChange: function (e) { Android.onState(player.getPlaylistIndex(), e.data); },
      onError: function (e) {
        Android.onError(player.getPlaylistIndex(), e.data);
        setTimeout(function () { player.nextVideo(); }, 800);
      }
    }
  });
}
function load(ids, idx, keep) {
  if (!ready) { pending = [ids, idx, keep]; return; }
  var t = 0;
  try { if (keep && player.getVideoData().video_id === ids[idx]) t = player.getCurrentTime(); } catch (e) {}
  player.loadPlaylist(ids, idx, t);
}
function cmd(c) {
  if (!ready) return;
  if (c === 'next') player.nextVideo();
  else if (c === 'prev') player.previousVideo();
  else if (c === 'pause') player.pauseVideo();
}
</script><script src="https://www.youtube.com/iframe_api"></script></body></html>
""".trimIndent()

private class PlayerBridge(
    private val indexChanged: (Int) -> Unit,
    private val blocked: (Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onState(index: Int, @Suppress("UNUSED_PARAMETER") state: Int) {
        main.post { indexChanged(index) }
    }

    @JavascriptInterface
    fun onError(index: Int, @Suppress("UNUSED_PARAMETER") code: Int) {
        main.post { blocked(index) }
    }
}

/** 페이지가 다 열리기 전에 온 명령은 마지막 것 하나만 기억했다가 보낸다. */
private class PlayerController(val web: WebView) {
    var ready = false
    private var pending: String? = null

    fun run(js: String) {
        if (ready) web.evaluateJavascript(js, null) else pending = js
    }

    fun flush() {
        ready = true
        pending?.let { web.evaluateJavascript(it, null) }
        pending = null
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createPlayer(ctx: Context, bridge: PlayerBridge): PlayerController {
    val web = WebView(ctx)
    val controller = PlayerController(web)
    web.settings.javaScriptEnabled = true
    web.settings.domStorageEnabled = true
    web.settings.mediaPlaybackRequiresUserGesture = false
    web.setBackgroundColor(android.graphics.Color.BLACK)
    web.addJavascriptInterface(bridge, "Android")
    web.webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) = controller.flush()
    }
    // YouTube 는 임베드 요청에 출처(Referer)를 요구한다: 앱 패키지 이름을 출처로 쓴다.
    web.loadDataWithBaseURL("https://${ctx.packageName}", PLAYER_HTML, "text/html", "utf-8", null)
    return controller
}

@Composable
fun InAppPlayer(
    request: PlayerRequest,
    onIndex: (Int) -> Unit,
    onBlocked: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val currentOnIndex by rememberUpdatedState(onIndex)
    val currentOnBlocked by rememberUpdatedState(onBlocked)
    val controller = remember {
        createPlayer(ctx, PlayerBridge({ currentOnIndex(it) }, { currentOnBlocked(it) }))
    }

    LaunchedEffect(request) {
        controller.run("load(${JSONArray(request.ids)}, ${request.index}, ${request.keepTime})")
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) controller.run("cmd('pause')")
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.web.destroy()
        }
    }

    Column {
        AndroidView(
            factory = { controller.web },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { controller.run("cmd('prev')") }) { Text("⏮ 이전") }
            TextButton(onClick = { controller.run("cmd('next')") }) { Text("다음 ⏭") }
            Text(
                "앱을 켜 둔 동안 재생돼요",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onClose) { Text("닫기") }
        }
    }
}
