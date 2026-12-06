package com.aiplaylist.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleShare(intent)
        setContent { AppTheme { MainScreen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** AI 앱에서 답변을 '공유'하거나, 글자를 골라 메뉴에서 이 앱을 누르면 바로 찾는다. */
    private fun handleShare(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (!text.isNullOrBlank()) vm.search(text)
    }
}

private val Red = Color(0xFFE53935)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Red, secondary = Red)
        else -> lightColorScheme(primary = Red, secondary = Red)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }

    lateinit var launchLogin: () -> Unit
    val loginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.onLoginResult(it.resultCode == android.app.Activity.RESULT_OK) { launchLogin() }
    }
    launchLogin = { loginLauncher.launch(Intent(ctx, LoginActivity::class.java)) }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }
    LaunchedEffect(vm.searchDone) { // 화면을 돌려도 다시 열리지 않도록 한 번만
        if (vm.searchDone > vm.autoPlayHandled) {
            vm.autoPlayHandled = vm.searchDone
            if (vm.autoPlay && vm.playable.isNotEmpty()) vm.quickPlay(ctx, Target.MUSIC)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI 추천곡 재생") },
                actions = {
                    Box {
                        TextButton(onClick = { menu = true }) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(if (vm.loggedIn) "YouTube Music 로그아웃" else "YouTube Music 로그인 (저장용)") },
                                onClick = {
                                    menu = false
                                    if (vm.loggedIn) vm.logout() else launchLogin()
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            vm.player?.let { req ->
                InAppPlayer(
                    request = req,
                    onIndex = { vm.nowPlaying = it },
                    onBlocked = { vm.markBlocked(it) },
                    onClose = { vm.closePlayer() },
                )
            }
            LazyColumn(
                Modifier.weight(1f).testTag("list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { InputCard(vm) }
                if (vm.searching) item { SearchProgress(vm.progress) }
                if (vm.tracks.isNotEmpty() && !vm.searching) {
                    item { Actions(vm, onSave = { title -> vm.save(title) { launchLogin() } }) }
                    item {
                        val miss = vm.tracks.size - vm.playable.size
                        Text(
                            "${vm.playable.size}곡" + (if (miss > 0) " · 못 찾음 $miss" else "") +
                                "  ·  누르면 앱에서 그 곡부터, ✕ 는 빼기",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    var playableIndex = 0
                    val indexOf = vm.tracks.map { if (it.videoId != null) playableIndex++ else -1 }
                    itemsIndexed(vm.tracks, key = { i, t -> "$i/${t.query}" }) { i, t ->
                        val pi = indexOf[i]
                        TrackRow(
                            number = i + 1,
                            track = t,
                            playing = vm.player != null && pi >= 0 && pi == vm.nowPlaying,
                            onClick = { if (pi >= 0) vm.playInApp(pi) },
                            onRemove = { vm.removeAt(i) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InputCard(vm: AppViewModel) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "ChatGPT·Gemini·Claude 앱에서 답변을 ‘공유’ → 이 앱을 고르면 바로 찾아요. 여기에 붙여넣어도 돼요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = vm.input,
                onValueChange = { vm.input = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
                maxLines = 8,
                placeholder = { Text("1. 아이유 - 밤편지\n2. 성시경 - 거리에서\n3. Queen - Bohemian Rhapsody") },
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                    if (!text.isNullOrBlank()) vm.input = text else vm.message = "클립보드가 비어 있어요"
                }) { Text("붙여넣기") }
                Button(
                    onClick = { focus.clearFocus(); vm.search() }, // 키보드를 닫아 결과가 보이게
                    enabled = !vm.searching,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("찾기 ▶")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "찾으면 바로 YouTube Music에서 재생",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(checked = vm.autoPlay, onCheckedChange = { vm.updateAutoPlay(it) })
            }
        }
    }
}

@Composable
internal fun SearchProgress(progress: Pair<Int, Int>) {
    val (done, total) = progress
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("YouTube Music에서 찾는 중… $done / $total", style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { if (total == 0) 0f else done.toFloat() / total },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun Actions(vm: AppViewModel, onSave: (String) -> Unit) {
    val ctx = LocalContext.current
    var saveOpen by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { vm.quickPlay(ctx, Target.MUSIC) },
            enabled = !vm.busy,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("YouTube Music에서 재생 ▶", style = MaterialTheme.typography.titleMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.quickPlay(ctx, Target.YOUTUBE) }, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                Text("YouTube에서")
            }
            OutlinedButton(onClick = { vm.playInApp(0) }, modifier = Modifier.weight(1f)) { Text("앱에서 재생") }
        }
        Text(
            "위 재생은 저장되지 않아요. 마음에 들 때만 아래에서 저장하세요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!saveOpen) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { title = vm.defaultTitle(); saveOpen = true },
                    enabled = !vm.busy,
                    modifier = Modifier.weight(1f),
                ) { Text("내 재생목록으로 저장…") }
                vm.savedUrl?.let { url ->
                    Button(onClick = { openUrl(ctx, url, YT_MUSIC_PACKAGE) }, modifier = Modifier.weight(1f)) {
                        Text("저장한 목록 열기")
                    }
                }
            }
        } else {
            // 저장은 원할 때만: 제목을 정하고 [저장]을 눌러야 비로소 보관함에 만든다
            OutlinedTextField(
                title, { title = it },
                label = { Text("재생목록 제목") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "YouTube Music 보관함에 비공개로 저장돼요 (${vm.playable.size}곡)." +
                    if (vm.loggedIn) "" else " 처음 한 번은 구글 로그인 화면이 열려요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { saveOpen = false }, modifier = Modifier.weight(1f)) { Text("취소") }
                Button(onClick = { saveOpen = false; onSave(title) }, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                    Text("저장")
                }
            }
        }
    }
}

@Composable
internal fun TrackRow(number: Int, track: Track, playing: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    val found = track.videoId != null
    val bg = if (playing) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg)
            .clickable(enabled = found, onClick = onClick).padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$number",
            Modifier.width(26.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (track.thumb.isNotEmpty()) {
            AsyncImage(
                model = track.thumb,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
            )
        } else {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (found) track.title else track.query,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (found) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val sub = if (found) listOf(track.artist, track.album, track.duration).filter { it.isNotBlank() }.joinToString(" · ") else ""
            if (sub.isNotEmpty()) {
                Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (track.note.isNotEmpty() || !found) {
                Text(
                    track.note.ifEmpty { "못 찾음" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                )
            }
            Text(
                "입력: ${track.query}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onRemove) { Text("✕") }
    }
}
