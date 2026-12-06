package com.aiplaylist.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * 저장 기능을 처음 쓸 때 한 번: YouTube Music 에 구글 계정으로 로그인한다.
 * 로그인 정보(쿠키)는 이 기기의 WebView 저장소에만 남고, 앱은 그것으로 YouTube Music 에 재생목록을 만든다.
 */
class LoginActivity : ComponentActivity() {
    companion object {
        private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube" +
            "&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue" +
            "%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            cookies.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url?.startsWith(YtMusic.ORIGIN) == true && YtMusic.hasLogin(cookies.getCookie(YtMusic.ORIGIN))) {
                        cookies.flush()
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }
            loadUrl(LOGIN_URL)
        }
        setContent {
            AppTheme {
                Scaffold(topBar = {
                    TopAppBar(
                        title = { Text("YouTube Music 로그인") },
                        actions = { TextButton(onClick = { finish() }) { Text("취소") } },
                    )
                }) { pad ->
                    Column(Modifier.padding(pad).fillMaxSize()) {
                        Text(
                            "저장할 때만 필요해요. 로그인하면 자동으로 돌아가 저장합니다. " +
                                "로그인이 막히면 YouTube Music 앱에서 재생한 뒤 그 앱의 저장 기능을 쓰세요.",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AndroidView({ web }, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
