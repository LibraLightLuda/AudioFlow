@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.audioflow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.view.WindowCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import coil.compose.AsyncImage
import java.util.Locale
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class Page(val title: String) { Home("홈"), Library("라이브러리"), Settings("설정") }
private enum class Shelf(val title: String) { Favorite("즐겨찾기"), History("재생 기록"), Playlists("플레이리스트") }

private fun MediaController.togglePlay() {
    if (playerError != null) {
        sendCustomCommand(RetryPlayback, Bundle.EMPTY)
        return
    }
    if (playWhenReady && playerError == null && playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)) pause()
    else {
        if (playbackState == Player.STATE_IDLE) prepare()
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
        play()
    }
}

@Composable
internal fun AudioFlowScreen(
    app: AudioFlowApp, search: SearchModel, controller: MediaController?, connectionError: Boolean,
    shareCount: Int, connect: () -> Unit,
) {
    val store = app.store
    val dao = store.dao
    val history by remember(dao) { dao.history() }.collectAsStateWithLifecycle(emptyList())
    val favorites by remember(dao) { dao.favorites() }.collectAsStateWithLifecycle(emptyList())
    val playlists by remember(dao) { dao.playlists() }.collectAsStateWithLifecycle(emptyList())
    val dark by store.dark.collectAsStateWithLifecycle(true)
    val colorTheme by store.colorTheme.collectAsStateWithLifecycle(AppColorTheme.Mint)
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val deadline by app.sleepDeadline.collectAsStateWithLifecycle()
    val autoplayTrack by app.autoplayTrack.collectAsStateWithLifecycle()
    val radio by app.radio.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(app) { app.issues.collectLatest { snackbar.showSnackbar(it) } }
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var shelf by rememberSaveable { mutableStateOf(Shelf.Favorite) }
    var playlistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var videoId by rememberSaveable { mutableStateOf<String?>(null) }
    var videoTitle by rememberSaveable { mutableStateOf("") }
    var videoStart by rememberSaveable { mutableLongStateOf(0L) }
    var videoSpeed by rememberSaveable { mutableFloatStateOf(1f) }
    var videoPlaying by rememberSaveable { mutableStateOf(false) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var soundOpen by rememberSaveable { mutableStateOf(false) }
    var releaseNotesOpen by rememberSaveable { mutableStateOf(false) }
    val installedNotes by produceState<InstalledReleaseNotes?>(null, context) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { installedReleaseNotes(context) }
    }
    var playlistPicker by remember { mutableStateOf<Track?>(null) }
    var createList by rememberSaveable { mutableStateOf(false) }
    var clearHistory by rememberSaveable { mutableStateOf(false) }
    var deleteList by remember { mutableStateOf<LocalPlaylist?>(null) }
    var renameList by remember { mutableStateOf<LocalPlaylist?>(null) }
    var saveQueue by remember { mutableStateOf<List<Track>?>(null) }
    val activity = context as androidx.activity.ComponentActivity
    val playbackModel = remember(activity) { androidx.lifecycle.ViewModelProvider(activity)[PlaybackModel::class.java] }
    val libraryModel = remember(activity) { androidx.lifecycle.ViewModelProvider(activity)[LibraryModel::class.java] }
    val playback by playbackModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(libraryModel) {
        libraryModel.notices.collectLatest { notice ->
            val result = snackbar.showSnackbar(notice.text, actionLabel = if (notice.undo != null) "실행 취소" else null)
            if (result == SnackbarResult.ActionPerformed) notice.undo?.let { libraryModel.change(it) }
        }
    }
    var playRequest by remember { mutableStateOf<Job?>(null) }
    var importing by remember { mutableStateOf(false) }
    var excludeTrack by remember { mutableStateOf<Track?>(null) }
    var cleanup by remember { mutableStateOf<Pair<Long?, List<Track>>?>(null) }
    var exportTracks by remember { mutableStateOf<List<Track>?>(null) }
    var settingsStart by rememberSaveable { mutableStateOf("설정") }

    LaunchedEffect(installedNotes) {
        val release = installedNotes ?: return@LaunchedEffect
        val seen = store.lastSeenReleaseNotes()
        if (shouldShowReleaseNotes(release.versionCode, seen, release.updated)) releaseNotesOpen = true
        else if (seen == null) store.markReleaseNotesSeen(release.versionCode)
    }

    DisposableEffect(controller) {
        playbackModel.bind(controller)
        onDispose { playbackModel.bind(null); playRequest?.cancel() }
    }
    DisposableEffect(controller, videoId) {
        val remote = controller
        val id = videoId
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player.playWhenReady || player.currentMediaItem?.mediaId != id) videoId = null
            }
        }
        if (id != null) remote?.addListener(listener)
        onDispose { if (id != null) remote?.removeListener(listener) }
    }
    LaunchedEffect(shareCount) {
        if (shareCount > 0) {
            videoId = null
            page = Page.Home
            playerOpen = false
            queueOpen = false
        }
    }
    BackHandler(videoId == null && (playerOpen || playlistId != null || (page == Page.Home && (search.canGoBack || search.query.isNotBlank())))) {
        when {
            queueOpen -> queueOpen = false
            playerOpen -> playerOpen = false
            playlistId != null -> playlistId = null
            else -> search.back()
        }
    }

    fun toast(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }
    fun update(action: suspend () -> Unit) { libraryModel.change(action) }
    fun startRadio() {
        playRequest?.cancel()
        controller?.sendCustomCommand(StartRadio, Bundle.EMPTY)
    }
    fun stopRadio() {
        controller?.sendCustomCommand(StopRadio, Bundle.EMPTY)
    }
    fun play(tracks: List<Track>, index: Int, saveSelection: Boolean = false, all: Boolean = false) {
        val remote = controller ?: return toast("플레이어가 연결되는 중이에요.")
        val (bounded,selected)=playbackSelection(tracks,index,all) ?: return
        playRequest?.cancel()
        playRequest = scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val position = try {
                dao.track(bounded[selected].id)?.positionMs ?: 0
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0L
            }
            remote.setMediaItems(bounded.map { it.mediaItem() }, selected, position)
            remote.prepare()
            remote.play()
            if (saveSelection) update { dao.saveDefault(bounded[selected]) }
        }
        playerOpen = true
    }
    LaunchedEffect(controller, search.sharedTrack) {
        if (controller != null) search.sharedTrack?.let { track ->
            search.consumeSharedTrack()
            play(listOf(track), 0, saveSelection = true)
        }
    }
    fun openYouTube(track: Track) {
        scope.launch {
            try {
                val channel = YoutubeCatalog.channelLink(track)
                val uri = Uri.parse(channel.url)
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube"))
                } catch (_: ActivityNotFoundException) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: ActivityNotFoundException) {
                toast("YouTube 링크를 열 수 있는 앱이 없어요.")
            } catch (failure: Exception) {
                toast(catalogError(failure))
            }
        }
    }
    fun findDuplicates(id: Long?, tracks: List<Track>) {
        val candidates = duplicatesIn(tracks)
        if (candidates.isEmpty()) toast("이 목록에서 중복 후보를 찾지 못했어요.")
        else cleanup = id to candidates
    }
    fun removeHistory(track: Track) {
        libraryModel.removeHistory(track.id)
    }
    fun importPlaylist(result: CatalogResult) {
        if (importing) return
        importing = true
        update {
            try {
                dao.importPlaylist(result.heading.trim().take(70).ifBlank { "YouTube 플레이리스트" }, result.tracks)
                toast("라이브러리에 플레이리스트를 저장했어요.")
            } finally {
                importing = false
            }
        }
    }
    fun enqueue(track: Track, next: Boolean) {
        val remote = controller
        when {
            remote == null -> toast("플레이어가 연결되는 중이에요.")
            remote.mediaItemCount >= 200 -> toast("대기열은 최대 200개까지 담을 수 있어요.")
            else -> {
                val overridesOrder = next && remote.mediaItemCount > 0 &&
                    (remote.shuffleModeEnabled || remote.repeatMode == Player.REPEAT_MODE_ONE)
                if (next && remote.mediaItemCount > 0) {
                    remote.addMediaItem((remote.currentMediaItemIndex + 1).coerceIn(0, remote.mediaItemCount), track.mediaItem())
                    // Explicitly inserted order must also be the next order the player follows.
                    if (remote.shuffleModeEnabled) remote.shuffleModeEnabled = false
                    if (remote.repeatMode == Player.REPEAT_MODE_ONE) remote.repeatMode = Player.REPEAT_MODE_OFF
                } else remote.addMediaItem(track.mediaItem())
                toast(when {
                    overridesOrder -> "다음에 추가했어요. 셔플·한 곡 반복은 꺼졌어요."
                    next -> "다음에 재생하도록 추가했어요."
                    else -> "대기열 맨 뒤에 추가했어요."
                })
            }
        }
    }
    val favoriteIds = remember(favorites) { favorites.mapTo(hashSetOf()) { it.track.id } }
    val callbacks = TrackActions(
        favoriteIds, libraryModel::toggleFavorite,
        ::enqueue,
        { playlistPicker = it },
        ::openYouTube,
        { excludeTrack = it },
        { exportTracks = listOf(it) },
        { exportTracks = it },
    )

    val colors = remember(colorTheme, dark) { audioFlowColors(colorTheme, dark) }
    MaterialTheme(colorScheme = colors) {
        MusicExportControls(exportTracks) { exportTracks = null }
        StartupUpdateNotice(snackbar,!releaseNotesOpen) { videoId=null; settingsStart="앱 업데이트"; page=Page.Settings; playerOpen=false }
        val watching = videoId
        if (watching != null) key(watching) {
            OriginalVideoScreen(activity, watching, videoTitle, videoStart, videoSpeed, videoPlaying) { position, resume ->
                videoId = null
                controller?.takeIf { it.currentMediaItem?.mediaId == watching && !it.playWhenReady }?.let { remote ->
                    remote.seekTo(position)
                    if (resume && remote.playerError == null) {
                        if (remote.playbackState == Player.STATE_IDLE) remote.prepare()
                        remote.play()
                    }
                }
            }
        } else Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!playerOpen) Column {
                    playback.current?.let { track ->
                        MiniPlayer(track, playback, { playerOpen = true }, { controller?.togglePlay() }) {
                            controller?.let { if (it.hasNextMediaItem()) { it.seekToNextMediaItem(); if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
                        }
                    }
                    NavigationBar {
                        Page.entries.forEach { destination ->
                            NavigationBarItem(
                                selected = page == destination,
                                onClick = { page = destination; playlistId = null },
                                icon = {
                                    val icon = when (destination) {
                                        Page.Home -> Icons.Default.Home
                                        Page.Library -> Icons.AutoMirrored.Filled.List
                                        Page.Settings -> Icons.Default.Settings
                                    }
                                    Icon(icon, null)
                                },
                                label = { Text(destination.title) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            val modifier = Modifier.fillMaxSize().padding(padding)
            when {
                playerOpen -> PlayerScreen(
                    modifier, playback, controller, deadline, favoriteIds, callbacks,
                    queueOpen, { queueOpen = it }, { playerOpen = false; queueOpen = false },
                    { saveQueue = playback.queue }, autoplayTrack?.takeIf { it.first == playback.current?.id }?.second,
                    radio, ::startRadio, ::stopRadio, { soundOpen = true }, { track ->
                        controller?.takeIf { it.currentMediaItem?.mediaId == track.id }?.let { remote ->
                            playRequest?.cancel()
                            videoStart = remote.currentPosition.coerceAtLeast(0)
                            videoSpeed = remote.playbackParameters.speed
                            videoTitle = track.title
                            videoPlaying = remote.playWhenReady && remote.playerError == null
                            remote.pause()
                            videoId = track.id
                        }
                    },
                )
                page == Page.Home -> HomeScreen(modifier, search, history.map { it.track },
                    callbacks, { tracks,index,save -> play(tracks,index,save) }, ::removeHistory, ::importPlaylist, importing, connectionError, connect,
                    playback, { controller?.togglePlay(); playerOpen = true }, radio, controller != null,
                    ::startRadio, ::stopRadio, { play(it,0,saveSelection=true,all=true) })
                page == Page.Library -> {
                    val playlist = playlists.firstOrNull { it.id == playlistId }
                    val entries by remember(playlist?.id) { playlist?.let { dao.playlistTracks(it.id) }
                        ?: kotlinx.coroutines.flow.flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
                    LibraryScreen(
                        modifier, shelf, { shelf = it }, favorites.map { it.track }, history.map { it.track },
                        playlists, playlist, entries.map { it.track }, { playlistId = it }, { createList = true },
                        { deleteList = it }, { renameList = it }, { track -> playlist?.let { list ->
                            libraryModel.removeFromPlaylist(list.id, track.id)
                        } }, ::removeHistory, ::findDuplicates, callbacks, { tracks, index -> play(tracks, index) },
                        { ids -> playlist?.let { list -> update { dao.removeDuplicates(list.id, ids) } } },
                        { play(it,0,all=true) },
                    )
                }
                else -> SettingsScreen(modifier, dark, { update { store.setDark(it) } }, colorTheme,
                    { update { store.setColorTheme(it) } },
                    { clearHistory = true }, controller, playback, deadline, store, radio.phase != RadioPhase.Off,
                    { soundOpen = true },
                    if (installedNotes != null) ({ releaseNotesOpen = true }) else null, settingsStart)
            }
        }

        if (soundOpen) SoundControls(app) { soundOpen = false }
        installedNotes?.takeIf { releaseNotesOpen }?.let { release ->
            fun acknowledge() {
                releaseNotesOpen = false
                app.scope.launch { runCatching { store.markReleaseNotesSeen(release.versionCode) } }
            }
            AlertDialog(onDismissRequest = ::acknowledge,
                title = { Text("AudioFlow ${release.version} 변경사항") },
                text = { ReleaseNotesBody(release.body) },
                confirmButton = { TextButton(onClick = ::acknowledge) { Text("확인") } },
                dismissButton = {
                    TextButton(onClick = {
                        if (!openGithubRelease(context, release.version)) toast("GitHub 주소를 열 브라우저가 없어요.")
                    }) { Text("GitHub에서 보기") }
                })
        }
        playlistPicker?.let { track ->
            AlertDialog(
                onDismissRequest = { playlistPicker = null },
                title = { Text("플레이리스트에 추가") },
                text = {
                    if (playlists.isEmpty()) Text("새 플레이리스트를 만들어 이 트랙을 저장하세요.")
                    else LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        itemsIndexed(playlists) { _, list ->
                            ListItem(headlineContent = { Text(list.name) },
                                modifier = Modifier.clickable {
                                    update { dao.addToPlaylist(list.id, track) }
                                    playlistPicker = null
                                })
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { createList = true }) { Text("새 목록") } },
                dismissButton = { TextButton(onClick = { playlistPicker = null }) { Text("닫기") } },
            )
        }
        if (createList) {
            var name by rememberSaveable { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { createList = false }, title = { Text("새 플레이리스트") },
                text = { OutlinedTextField(name, { name = it.take(70) }, label = { Text("이름") }, singleLine = true) },
                confirmButton = {
                    TextButton(enabled = name.isNotBlank(), onClick = {
                        val title = name.trim()
                        val track = playlistPicker
                        update {
                            val id = dao.createPlaylist(LocalPlaylist(name = title))
                            if (track != null) dao.addToPlaylist(id, track)
                        }
                        createList = false
                        playlistPicker = null
                    }) { Text("만들기") }
                },
                dismissButton = { TextButton(onClick = { createList = false }) { Text("취소") } },
            )
        }
        renameList?.let { list ->
            PlaylistNameDialog("플레이리스트 이름 변경", list.name, { renameList = null }) { name ->
                update { dao.renamePlaylist(list.id, name) }
                renameList = null
            }
        }
        saveQueue?.let { queue ->
            PlaylistNameDialog("대기열을 플레이리스트로 저장", "", { saveQueue = null }) { name ->
                update {
                    dao.importPlaylist(name, queue)
                    toast("대기열을 플레이리스트로 저장했어요.")
                }
                saveQueue = null
            }
        }
        if (clearHistory) ConfirmDialog("재생 기록을 지울까요?", "최근 기록과 트랙별 재생 위치가 삭제돼요.",
            { clearHistory = false }, { update { dao.clearHistory() }; clearHistory = false })
        deleteList?.let { list ->
            ConfirmDialog("플레이리스트를 삭제할까요?", "‘${list.name}’ 목록이 삭제돼요.",
                { deleteList = null }, {
                    update { dao.deletePlaylist(list.id) }
                    playlistId = null
                    deleteList = null
                })
        }
        excludeTrack?.let { track ->
            ConfirmDialog("모든 목록과 기록에서 제외할까요?",
                "‘${track.title}’을 기본·일반 플레이리스트와 재생 기록에서 제외해요.",
                { excludeTrack = null }, {
                    update { dao.removeFromLibrary(track.id) }
                    excludeTrack = null
                })
        }
        cleanup?.let { (listId, candidates) ->
            AlertDialog(
                onDismissRequest = { cleanup = null },
                title = { Text("중복 후보 ${candidates.size}개") },
                text = {
                    Column {
                        Text("이 목록에서 제목·아티스트와 재생 시간이 비슷한 항목이에요. 아래 항목을 제외하고 앞에 있던 곡을 남겨요.")
                        Spacer(Modifier.height(8.dp))
                        LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            itemsIndexed(candidates, key = { _, track -> track.id }) { _, track ->
                                Text("• ${track.title}", Modifier.padding(vertical = 3.dp))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        update { dao.removeDuplicates(listId, candidates.map { it.id }) }
                        cleanup = null
                    }) { Text("이 목록에서 제외") }
                },
                dismissButton = { TextButton(onClick = { cleanup = null }) { Text("취소") } },
            )
        }
    }
}

@Composable
private fun ConfirmDialog(title: String, message: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = confirm) { Text("삭제") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("취소") } })
}

@Composable
private fun PlaylistNameDialog(title: String, initial: String, dismiss: () -> Unit, save: (String) -> Unit) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it.take(70) }, label = { Text("이름") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { save(name.trim()) }, enabled = name.isNotBlank()) { Text("저장") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("취소") } })
}

private data class TrackActions(
    val favorites: Set<String>,
    val favorite: (Track) -> Unit,
    val enqueue: (Track, Boolean) -> Unit,
    val playlist: (Track) -> Unit,
    val openChannel: (Track) -> Unit,
    val exclude: (Track) -> Unit,
    val export: (Track) -> Unit,
    val exportAll: (List<Track>) -> Unit,
)

@Composable
private fun Headline(tag: String, title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = 18.dp, bottom = 10.dp)) {
        Text(tag, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp,
            letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun HomeScreen(
    modifier: Modifier, search: SearchModel, history: List<Track>, actions: TrackActions,
    play: (List<Track>, Int, Boolean) -> Unit, removeHistory: (Track) -> Unit,
    importPlaylist: (CatalogResult) -> Unit, importing: Boolean, connectionError: Boolean, connect: () -> Unit,
    playback: PlaybackUi, resume: () -> Unit, radio: RadioUi, radioReady: Boolean,
    startRadio: () -> Unit, stopRadio: () -> Unit,
    playAll: (List<Track>) -> Unit,
) {
    val focus = LocalFocusManager.current
    val results = search.result
    val channel = results?.channel
    val browsing = search.canGoBack || channel != null || results?.isPlaylist == true
    val showingResults = results != null || search.loading || search.error != null
    val tracks = remember(results, showingResults, history, browsing, search.officialFirst, search.hideShorts) {
        when {
            results != null && !browsing -> filteredSearchTracks(results, search.officialFirst, search.hideShorts)
            showingResults -> results?.tracks.orEmpty()
            else -> history.take(20)
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(channel?.id, results?.section, results?.isPlaylist, search.canGoBack) {
        listState.scrollToItem(0)
    }
    LazyColumn(modifier, state = listState, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        item {
            if (browsing) TextButton(onClick = search::back) { Text("뒤로") }
            if (!browsing) {
                Headline("AUDIOFLOW", "무엇을 들을까요?", "곡 제목, 유튜버 이름, @핸들 또는 YouTube 링크로 찾아보세요.")
                RadioCard(radio, radioReady, startRadio, stopRadio)
                OutlinedTextField(
                    value = search.query, onValueChange = { search.query = it.take(1500) },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    singleLine = true, placeholder = { Text("곡 제목, 유튜버 이름 또는 링크") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (search.query.isNotBlank()) IconButton(onClick = search::reset) {
                            Icon(Icons.Default.Close, "검색 지우기")
                        }
                    },
                    shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); search.submit() }),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchMode.entries.forEach { mode ->
                        FilterChip(selected = search.mode == mode,
                            onClick = { focus.clearFocus(); search.selectMode(mode) }, label = { Text(mode.label) })
                    }
                }
                Button(onClick = { focus.clearFocus(); search.submit() },
                    enabled = search.query.isNotBlank() && !search.loading) { Text("검색 및 링크 열기") }
                if (results != null && search.mode != SearchMode.Channels) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(search.officialFirst, { search.officialFirst = !search.officialFirst },
                            label = { Text("공식 영상·음원 우선") })
                        FilterChip(search.hideShorts, { search.hideShorts = !search.hideShorts },
                            label = { Text("Shorts 제외") })
                    }
                }
                if (!showingResults && !playback.playing && !playback.buffering && radio.phase == RadioPhase.Off) {
                    playback.current?.let { track ->
                        val next = playback.queue.getOrNull(playback.index + 1)?.takeUnless { playback.shuffle }
                        Card(onClick = resume, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                            ListItem(headlineContent = { Text("이어서 듣기 · ${track.title}", maxLines = 2) },
                                supportingContent = {
                                    val left = (playback.duration - playback.position).coerceAtLeast(0L) / 1000
                                    Text(listOfNotNull(if (playback.duration > 0) "${time(left)} 남음" else null,
                                        next?.let { "다음 · ${it.title}" }).joinToString("  ·  "), maxLines = 2)
                                },
                                leadingContent = { Artwork(track, Modifier.size(48.dp)) },
                                trailingContent = { Icon(Icons.Default.PlayArrow, null) })
                        }
                    }
                }
            }
            if (channel != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CatalogThumbnail(channel.thumbnail, true)
                    Headline("YOUTUBE CHANNEL", channel.name)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    channel.sections.forEach { section ->
                        FilterChip(selected = section == results.section,
                            onClick = { search.selectSection(section) }, label = { Text(section.label) })
                    }
                }
            }
            if (connectionError) TextButton(onClick = connect) { Text("플레이어 다시 연결") }
        }
        item {
            when {
                search.loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 20.dp))
                    Text("YouTube에서 찾는 중…")
                }
                search.error != null -> {
                    Text(search.error.orEmpty(), Modifier.padding(top = 20.dp), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = search::retry) { Text("다시 시도") }
                }
                else -> {
                    val count = tracks.size + results?.channels.orEmpty().size + results?.playlists.orEmpty().size
                    SectionTitle(results?.heading ?: "최근 재생", count)
                    if (tracks.isEmpty() && results?.channels.isNullOrEmpty() && results?.playlists.isNullOrEmpty()) {
                        EmptyState(if (results != null) "표시할 공개 콘텐츠를 찾지 못했어요." else "재생한 트랙이 여기에 표시돼요.")
                    }
                    if (tracks.isNotEmpty() && results != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (tracks.size > 1) TextButton(onClick = { playAll(tracks) }) { Text("모두 재생") }
                            if (results.isPlaylist) TextButton(onClick = { importPlaylist(results) }, enabled = !importing) {
                                Text("내 플레이리스트로 저장")
                            }
                        }
                    }
                    if (!showingResults && tracks.isNotEmpty()) {
                        Text("항목을 왼쪽으로 밀거나 옵션에서 기록을 지울 수 있어요.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (results?.channels?.isNotEmpty() == true) {
            if (search.mode != SearchMode.Channels) item { SectionTitle("채널", results.channels.size) }
            itemsIndexed(results.channels, key = { _, item -> "channel-${item.link.url}" }) { _, item ->
                ListItem(
                    headlineContent = { Text(item.name) }, supportingContent = { Text("채널 보기") },
                    leadingContent = { CatalogThumbnail(item.thumbnail, true) },
                    modifier = Modifier.clickable { search.open(item.link) },
                )
            }
        }
        if (results?.playlists?.isNotEmpty() == true) {
            if (channel == null) item { SectionTitle("공개 플레이리스트", results.playlists.size) }
            itemsIndexed(results.playlists, key = { _, item -> "playlist-${item.link.id}" }) { _, item ->
                ListItem(
                    headlineContent = { Text(item.name) },
                    supportingContent = { Text(if (item.count >= 0) "동영상 ${item.count}개" else "공개 플레이리스트") },
                    leadingContent = { CatalogThumbnail(item.thumbnail, false) },
                    modifier = Modifier.clickable { search.open(item.link) },
                )
            }
        }
        if (channel == null && !results?.channels.isNullOrEmpty() && tracks.isNotEmpty()) {
            item { SectionTitle("동영상", tracks.size) }
        }
        itemsIndexed(tracks, key = { index, track -> if (showingResults) "result-$index-${track.id}" else "history-${track.id}" }) { index, track ->
            if (showingResults) TrackRow(track, actions, { play(tracks, index, true) })
            else RemovableTrackRow(track, actions, { play(tracks, index, false) },
                { removeHistory(track) }, "재생 기록에서 삭제")
        }
        if (results?.more != null) item {
            TextButton(onClick = if (search.error == null) search::more else search::retry, enabled = !search.loading) {
                Text(when {
                    search.loading -> "불러오는 중…"
                    search.error != null -> "다시 시도"
                    else -> "더 보기"
                })
            }
        }
    }
}

@Composable
private fun CatalogThumbnail(url: String, channel: Boolean) {
    val size = if (channel) Modifier.size(52.dp) else Modifier.size(72.dp, 44.dp)
    Box(size.clip(if (channel) CircleShape else RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        Icon(if (channel) Icons.Default.Person else Icons.AutoMirrored.Filled.List, null,
            tint = MaterialTheme.colorScheme.primary)
        PrivateNetwork.imageUrl(url)?.let { AsyncImage(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun SectionTitle(title: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (count > 0) Text("${count}개", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyState(text: String) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Text(text, Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Artwork(track: Track?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
        if (!track?.thumbnail.isNullOrBlank()) AsyncImage(model = track?.thumbnail?.let(PrivateNetwork::imageUrl), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

@Composable
private fun TrackRow(
    track: Track, actions: TrackActions, click: () -> Unit, remove: (() -> Unit)? = null,
    removeLabel: String = "목록에서 제거",
) {
    var menu by remember(track.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick = click).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Artwork(track, Modifier.size(86.dp, 50.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(track.channel.takeIf { it.isNotBlank() }, track.seconds.takeIf { it > 0 }?.let(::time))
                    .joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "${track.title} 옵션") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("다음에 재생") }, onClick = { menu = false; actions.enqueue(track, true) })
                DropdownMenuItem(text = { Text("맨 뒤에 추가") }, onClick = { menu = false; actions.enqueue(track, false) })
                DropdownMenuItem(text = { Text(if (track.id in actions.favorites) "즐겨찾기에서 제거" else "즐겨찾기에 추가") },
                    onClick = { menu = false; actions.favorite(track) })
                DropdownMenuItem(text = { Text("플레이리스트에 추가") }, onClick = { menu = false; actions.playlist(track) })
                DropdownMenuItem(text = { Text("YouTube에서 채널 열기") }, onClick = { menu = false; actions.openChannel(track) })
                DropdownMenuItem(text = { Text("MP3 파일로 저장") }, onClick = { menu = false; actions.export(track) })
                remove?.let {
                    DropdownMenuItem(text = { Text(removeLabel) }, onClick = { menu = false; it() })
                    DropdownMenuItem(text = { Text("모든 목록·기록에서 제외") },
                        onClick = { menu = false; actions.exclude(track) })
                }
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
}

@Composable
private fun RemovableTrackRow(
    track: Track, actions: TrackActions, play: () -> Unit, remove: () -> Unit, removeLabel: String,
) {
    val state = rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.45f })
    LaunchedEffect(state.settledValue) {
        if (state.settledValue == SwipeToDismissBoxValue.EndToStart) {
            // Clear the saved dismiss state before removal so Undo cannot dismiss the restored row again.
            state.snapTo(SwipeToDismissBoxValue.Settled)
            remove()
        }
    }
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(end = 18.dp),
                    contentAlignment = Alignment.CenterEnd) {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            TrackRow(track, actions, play, remove, removeLabel)
        }
    }
}

@Composable
private fun LibraryScreen(
    modifier: Modifier, shelf: Shelf, selectShelf: (Shelf) -> Unit, favorites: List<Track>,
    history: List<Track>, lists: List<LocalPlaylist>, active: LocalPlaylist?, entries: List<Track>,
    open: (Long?) -> Unit, create: () -> Unit, delete: (LocalPlaylist) -> Unit, rename: (LocalPlaylist) -> Unit, remove: (Track) -> Unit,
    removeHistory: (Track) -> Unit, findDuplicates: (Long?, List<Track>) -> Unit,
    actions: TrackActions, play: (List<Track>, Int) -> Unit, removeSelected: (List<String>) -> Unit,
    playAll: (List<Track>) -> Unit,
) {
    var query by rememberSaveable(active?.id) { mutableStateOf("") }
    var sort by rememberSaveable(active?.id) { mutableIntStateOf(0) }
    var selecting by remember(active?.id) { mutableStateOf(false) }
    var selected by remember(active?.id) { mutableStateOf(emptySet<String>()) }
    val store = (LocalContext.current.applicationContext as AudioFlowApp).store
    val globalSearch = active == null && query.isNotBlank()
    val results by remember(query, active?.id) {
        if (globalSearch) store.dao.searchLibrary(query.trim()) else kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    val tracks = if (globalSearch) results.map { it.saved.track } else if (active != null) remember(entries, query, sort) {
        val filtered = entries.filter { query.isBlank() || it.title.contains(query.trim(), true) || it.channel.contains(query.trim(), true) }
        when (sort) {
            1 -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
            2 -> filtered.sortedBy { it.channel.lowercase(Locale.ROOT) }
            else -> filtered
        }
    } else when (shelf) {
        Shelf.Favorite -> favorites
        Shelf.History -> history
        Shelf.Playlists -> emptyList()
    }
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        item {
            Headline("MY COLLECTION", "라이브러리", "이 기기에 저장된 트랙과 목록")
            if(active!=null || shelf!=Shelf.Playlists) {
                var listMenu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("목록 관리",Modifier.weight(1f))
                    Box {
                        IconButton(onClick={listMenu=true}) { Icon(Icons.Default.MoreVert,"음악 목록 더보기") }
                        DropdownMenu(listMenu,{listMenu=false}) {
                            val all=if(active!=null) entries else if(shelf==Shelf.Favorite) favorites else history
                            DropdownMenuItem(text={Text("모두 재생")},enabled=all.isNotEmpty(),onClick={listMenu=false;playAll(all)})
                            DropdownMenuItem(text={Text("목록 모두 MP3로 저장")},enabled=all.isNotEmpty(),onClick={listMenu=false;actions.exportAll(all)})
                        }
                    }
                }
            }
            if (active == null) {
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(),
                    label = { Text("라이브러리 전체 검색 · 제목/채널/목록") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Shelf.entries.forEach { FilterChip(selected = shelf == it, onClick = { selectShelf(it) }, label = { Text(it.title) }) }
                }
            } else {
                TextButton(onClick = { open(null) }) { Text("목록으로 돌아가기") }
                SectionTitle(active.name, entries.size)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = tracks.isNotEmpty(), onClick = { playAll(tracks) }) { Text("모두 재생") }
                    TextButton(enabled = entries.size > 1, onClick = { findDuplicates(active.id, entries) }) { Text("중복 정리") }
                    if (active.id != DEFAULT_PLAYLIST_ID) {
                        TextButton(onClick = { rename(active) }) { Text("이름 변경") }
                        TextButton(onClick = { delete(active) }) { Text("목록 삭제") }
                    }
                }
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(),
                    label = { Text("이 목록에서 검색") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("저장 순서", "제목순", "채널순").forEachIndexed { index, title ->
                        FilterChip(sort == index, { sort = index }, label = { Text(title) })
                    }
                    TextButton(onClick = { selecting = !selecting; selected = emptySet() },
                        enabled = entries.isNotEmpty()) { Text(if (selecting) "선택 취소" else "여러 곡 선택") }
                    if (selecting) TextButton(enabled = selected.isNotEmpty(), onClick = {
                        removeSelected(selected.toList())
                        selected = emptySet()
                        selecting = false
                    }) { Text("선택한 ${selected.size}곡 제외") }
                }
            }
        }
        item { VersionControls(tracks, play) }
        if (shelf == Shelf.Playlists && active == null && !globalSearch) {
            item {
                Button(onClick = create) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("새 플레이리스트") }
                if (lists.isEmpty()) EmptyState("저장된 플레이리스트가 없어요.")
            }
            itemsIndexed(lists, key = { _, list -> list.id }) { _, list ->
                ListItem(headlineContent = { Text(list.name) },
                    supportingContent = if (list.id == DEFAULT_PLAYLIST_ID) { { Text("검색하거나 공유해서 재생한 곡이 자동으로 추가돼요.") } } else null,
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.List, null) },
                    modifier = Modifier.clickable { open(list.id) })
            }
        } else {
            if (tracks.isEmpty()) item {
                EmptyState(if (query.isNotBlank()) "이 목록에 검색과 일치하는 곡이 없어요." else "아직 저장된 트랙이 없어요.")
            }
            if (shelf == Shelf.History && active == null && tracks.isNotEmpty()) item {
                TextButton(enabled = tracks.size > 1, onClick = { findDuplicates(null, tracks) }) { Text("중복 정리") }
                Text("항목을 왼쪽으로 밀거나 옵션에서 기록을 지울 수 있어요.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            }
            itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                if (globalSearch) {
                    Column {
                        Text(results.getOrNull(index)?.let { hit -> listOfNotNull(
                            "즐겨찾기".takeIf { hit.saved.favoriteAt > 0 }, "재생 기록".takeIf { hit.saved.playedAt > 0 }, hit.locations
                        ).joinToString(" · ") }.orEmpty(), style = MaterialTheme.typography.labelSmall)
                        TrackRow(track, actions, { play(tracks, index) })
                    }
                } else if (active == null && shelf == Shelf.History) {
                    RemovableTrackRow(track, actions, { play(tracks, index) }, { removeHistory(track) }, "재생 기록에서 삭제")
                } else if (active != null && selecting) {
                    fun toggle() { selected = if (track.id in selected) selected - track.id else selected + track.id }
                    ListItem(headlineContent = { Text(track.title) }, supportingContent = { Text(track.channel) },
                        leadingContent = { Checkbox(track.id in selected, onCheckedChange = { toggle() }) },
                        modifier = Modifier.clickable { toggle() })
                } else if (active != null) {
                    RemovableTrackRow(track, actions, { play(tracks, index) }, { remove(track) }, "이 목록에서 제외")
                } else TrackRow(track, actions, { play(tracks, index) })
            }
        }
    }
}


@Composable
private fun MiniPlayer(track: Track, state: PlaybackUi, expand: () -> Unit, toggle: () -> Unit, next: () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
        shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(onClickLabel = "전체 플레이어 열기", onClick = expand)
                    .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(track, Modifier.size(58.dp, 44.dp))
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        Text(state.error ?: track.channel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                IconButton(onClick = next, enabled = state.hasNext) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "다음 곡") }
                TextButton(onClick = toggle) {
                    Text(when {
                        state.error != null -> "재시도"
                        state.playing || state.buffering -> "일시정지"
                        else -> "재생"
                    })
                }
            }
            if (state.duration > 0) LinearProgressIndicator(
                progress = { (state.position.toFloat() / state.duration).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PlayerScreen(
    modifier: Modifier, state: PlaybackUi, controller: MediaController?, deadline: Long,
    favorites: Set<String>, actions: TrackActions, showQueue: Boolean, setQueue: (Boolean) -> Unit, close: () -> Unit,
    saveQueue: () -> Unit, autoplayReason: String?, radio: RadioUi, startRadio: () -> Unit, stopRadio: () -> Unit,
    openSound: () -> Unit, openVideo: (Track) -> Unit,
) {
    val current = state.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var selecting by remember(showQueue) { mutableStateOf(false) }
    var selected by remember(state.queue, state.index) { mutableStateOf(emptySet<Int>()) }
    var dragTarget by remember(state.queue) { mutableStateOf<Int?>(null) }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(showQueue) { listState.scrollToItem(0) }
    LazyColumn(
        modifier.windowInsetsPadding(WindowInsets.navigationBars),
        state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.Default.KeyboardArrowDown, "플레이어 접기") }
                Text("NOW PLAYING", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                    fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { setQueue(!showQueue) }) { Text(if (showQueue) "재생 화면" else "대기열") }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Default.MoreVert, "플레이어 더보기") }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem(text = { Text("음향 설정") }, onClick = { more = false; openSound() })
                        DropdownMenuItem(text={Text("대기열 모두 MP3로 저장")},enabled=state.queue.isNotEmpty(),onClick={more=false;actions.exportAll(state.queue)})
                        if (current != null) {
                            DropdownMenuItem(text = { Text("MP3 파일로 저장") }, onClick = { more = false; actions.export(current) })
                            val app = context.applicationContext as AudioFlowApp
                            DropdownMenuItem(text = { Text("이 곡 추천 제외") }, onClick = { more = false
                                app.saveLocal("추천 제외") { app.store.blockTrack(current.id, true) }
                            })
                            DropdownMenuItem(text = { Text("이 채널 추천 제외") }, onClick = { more = false
                                app.saveLocal("추천 제외") { app.store.blockChannel(current.channelUrl.ifBlank { current.channel }, true) }
                            })
                        }
                        DropdownMenuItem(text = { Text("재생 종료") }, enabled = controller != null, onClick = {
                            more = false
                            controller?.sendCustomCommand(StopPlayback, Bundle.EMPTY)
                        })
                    }
                }
            }
            if (radio.phase != RadioPhase.Off) RadioCard(radio, controller != null, startRadio, stopRadio)
        }
        if (showQueue) {
            item {
                SectionTitle("재생 대기열", state.queue.size)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = state.queue.isNotEmpty(), onClick = saveQueue) { Text("플레이리스트로 저장") }
                    TextButton(enabled = state.queue.size > 1, onClick = { selecting = !selecting; selected = emptySet() }) {
                        Text(if (selecting) "선택 취소" else "여러 곡 선택")
                    }
                    if (selecting) TextButton(enabled = selected.isNotEmpty(), onClick = {
                        selected.sortedDescending().forEach { index ->
                            if (index != state.index) controller?.removeMediaItem(index)
                        }
                        selecting = false
                        selected = emptySet()
                    }) { Text("선택한 ${selected.size}곡 제외") }
                }
            }
            if (state.queue.isEmpty()) item { EmptyState("대기열이 비어 있어요.") }
            itemsIndexed(state.queue, key = { index, _ -> "queue-$index" }) { index, track ->
                val currentItem = index == state.index
                fun select() { if (!currentItem) selected = if (index in selected) selected - index else selected + index }
                ListItem(
                    headlineContent = { Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(track.channel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = {
                        if (selecting) Checkbox(index in selected, { select() }, enabled = !currentItem)
                        else Text(if (currentItem) "▶" else "${index + 1}", color = MaterialTheme.colorScheme.primary)
                    },
                    colors = ListItemDefaults.colors(containerColor = if (dragTarget == index)
                        MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
                    modifier = Modifier.clickable(enabled = controller != null) {
                        if (selecting) select() else controller?.let {
                            it.seekToDefaultPosition(index)
                            if (it.playbackState == Player.STATE_IDLE) it.prepare()
                            it.play()
                        }
                    },
                    trailingContent = if (selecting) null else {
                        {
                        Row {
                            Icon(Icons.Default.Menu, "길게 눌러 순서 이동",
                                Modifier.size(48.dp).semantics {
                                    customActions = listOf(
                                        androidx.compose.ui.semantics.CustomAccessibilityAction("대기열에서 위로 이동") {
                                            if (index > 0) { controller?.moveMediaItem(index, index - 1); true } else false
                                        },
                                        androidx.compose.ui.semantics.CustomAccessibilityAction("대기열에서 아래로 이동") {
                                            if (index < state.queue.lastIndex) { controller?.moveMediaItem(index, index + 1); true } else false
                                        })
                                }.padding(10.dp).pointerInput(state.queue, index, controller) {
                                    var y = 0f
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "queue-$index" }
                                            y = row?.let { it.offset + it.size / 2f } ?: 0f
                                            dragTarget = index
                                        },
                                        onDragEnd = {
                                            dragTarget?.takeIf { it != index }?.let { controller?.moveMediaItem(index, it) }
                                            dragTarget = null
                                        },
                                        onDragCancel = { dragTarget = null },
                                    ) { change, amount ->
                                        change.consume()
                                        y += amount.y
                                        dragTarget = listState.layoutInfo.visibleItemsInfo
                                            .filter { (it.key as? String)?.startsWith("queue-") == true }
                                            .minByOrNull { kotlin.math.abs(y - (it.offset + it.size / 2f)) }
                                            ?.let { (it.key as String).removePrefix("queue-").toIntOrNull() }
                                    }
                                })
                            IconButton(onClick = { controller?.moveMediaItem(index, index - 1) }, enabled = index > 0) {
                                Icon(Icons.Default.KeyboardArrowUp, "앞으로 이동")
                            }
                            IconButton(onClick = { controller?.removeMediaItem(index) }, enabled = !currentItem) {
                                Icon(Icons.Default.Close, "대기열에서 제거")
                            }
                        }
                        }
                    },
                )
            }
        } else if (current == null) item { EmptyState("트랙을 선택하면 여기에 표시돼요.") }
        else item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.widthIn(max = 550.dp).fillMaxWidth().aspectRatio(16f / 9f)) {
                    Artwork(current, Modifier.matchParentSize())
                    FilledTonalButton(
                        onClick = { openVideo(current) }, enabled = controller != null,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(4.dp))
                        Text("원본 영상")
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(current.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(current.channel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val saved = current.id in favorites
                    IconButton(onClick = { actions.favorite(current) }) {
                        Icon(if (saved) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            if (saved) "즐겨찾기에서 제거" else "즐겨찾기에 추가", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = { actions.playlist(current) }) { Icon(Icons.Default.Add, "플레이리스트에 추가") }
                }
                SeekBar(current.id, state) { controller?.seekTo(it) }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
                if (state.buffering && state.error == null) Text("오디오 연결 중…", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { controller?.seekToPrevious() }, enabled = controller != null) { Text("이전") }
                    Button(onClick = { controller?.togglePlay() }, enabled = controller != null,
                        modifier = Modifier.heightIn(min = 50.dp)) {
                        Text(when {
                            state.error != null -> "다시 시도"
                            state.playing || state.buffering -> "일시정지"
                            else -> "재생"
                        })
                    }
                    TextButton(onClick = { controller?.seekToNextMediaItem() }, enabled = state.hasNext) { Text("다음") }
                }
                var showDiagnostics by remember(current.id) { mutableStateOf(false) }
                if (state.diagnostic != null) TextButton(onClick = { showDiagnostics = !showDiagnostics }) { Text("상세 오류 정보") }
                if (state.diagnostic != null && showDiagnostics) SelectionContainer {
                    Text("오류 정보 · ${state.diagnostic}", style = MaterialTheme.typography.bodySmall)
                }
                if (autoplayReason != null) Text(autoplayReason, style = MaterialTheme.typography.labelMedium)
                if (state.error != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = state.hasNext, onClick = {
                        controller?.let {
                            it.seekToNextMediaItem()
                            if (it.playbackState == Player.STATE_IDLE) it.prepare()
                            it.play()
                        }
                    }) { Text("다음 곡 재생") }
                    TextButton(onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${current.id}"))
                        try {
                            context.startActivity(Intent(intent).setPackage("com.google.android.youtube"))
                        } catch (_: ActivityNotFoundException) {
                            try {
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                android.widget.Toast.makeText(context, "YouTube 링크를 열 앱이 없어요.", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) { Text("YouTube에서 열기") }
                }
                PlaybackOptions(controller, state, deadline, radio.phase != RadioPhase.Off)
                PracticeControls(current.id, state.position, state.seekable, controller)
                CaptionPanel(current.id, state.position, state.seekable) { controller?.seekTo(it) }
            }
        }
    }
}

@Composable
private fun SeekBar(id: String, state: PlaybackUi, seek: (Long) -> Unit) {
    var drag by remember(id, state.index) { mutableStateOf<Float?>(null) }
    val max = state.duration.coerceAtLeast(1)
    val position = drag?.toLong() ?: state.position
    Slider(
        value = position.coerceIn(0, max).toFloat(), valueRange = 0f..max.toFloat(),
        enabled = state.seekable,
        onValueChange = { drag = it },
        onValueChangeFinished = {
            drag?.let { seek(it.toLong()) }
            drag = null
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(time(position / 1000), style = MaterialTheme.typography.labelMedium)
        Text(time(state.duration / 1000), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun PlaybackOptions(controller: MediaController?, state: PlaybackUi, deadline: Long, radioActive: Boolean) {
    val sleepAtEnd by (LocalContext.current.applicationContext as AudioFlowApp).sleepAtEnd.collectAsStateWithLifecycle()
    var speeds by remember { mutableStateOf(false) }
    var timer by remember { mutableStateOf(false) }
    var minutesLeft by remember(deadline) { mutableLongStateOf(0L) }
    LaunchedEffect(deadline) {
        while (deadline > 0) {
            minutesLeft = ((deadline - SystemClock.elapsedRealtime() + 59_999L) / 60_000L).coerceAtLeast(0)
            if (minutesLeft == 0L) break
            delay(1_000)
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        FilterChip(state.shuffle, { controller?.shuffleModeEnabled = !state.shuffle }, { Text("셔플") },
            enabled = controller != null && !radioActive)
        FilterChip(state.repeat != Player.REPEAT_MODE_OFF, {
            controller?.repeatMode = when (state.repeat) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }, { Text(when (state.repeat) {
            Player.REPEAT_MODE_ONE -> "한 곡 반복"
            Player.REPEAT_MODE_ALL -> "전체 반복"
            else -> "반복 끔"
        }) }, enabled = controller != null && !radioActive)
        Box {
            PlaybackSpeedControl(state.speed,controller!=null,{speeds=true}) { controller?.setPlaybackSpeed(it) }
            if (speeds) PlaybackSpeedDialog(state.speed, { speeds = false }) { controller?.setPlaybackSpeed(it) }
        }
        Box {
            AssistChip(onClick = { timer = true }, label = { Text(if (sleepAtEnd) "현재 곡 종료까지" else if (deadline > 0) "취침 · ${minutesLeft}분" else "취침 타이머") },
                enabled = controller != null)
            DropdownMenu(expanded = timer, onDismissRequest = { timer = false }) {
                DropdownMenuItem(text = { Text("현재 곡이 끝나면 종료") }, onClick = {
                    controller?.sendCustomCommand(SleepTimer, Bundle().apply { putBoolean("atEnd", true) }); timer = false
                })
                listOf(15, 30, 45, 60, 90, 120, 0).forEach { minutes ->
                    DropdownMenuItem(text = { Text(if (minutes == 0) "타이머 끄기" else "${minutes}분 후 종료") }, onClick = {
                        controller?.sendCustomCommand(SleepTimer, Bundle().apply { putInt("minutes", minutes) })
                        timer = false
                    })
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    modifier: Modifier, dark: Boolean, setDark: (Boolean) -> Unit, colorTheme: AppColorTheme,
    setColorTheme: (AppColorTheme) -> Unit, clearHistory: () -> Unit,
    controller: MediaController?, playback: PlaybackUi, deadline: Long, store: LocalStore, radioActive: Boolean,
    openSound: () -> Unit, openInstalledNotes: (() -> Unit)?,
    initialSection: String = "설정",
) {
    val autoplay by store.autoplay.collectAsStateWithLifecycle(false)
    val preload by store.preload.collectAsStateWithLifecycle(false)
    val scope = rememberCoroutineScope()
    var section by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    BackHandler(section != "설정") { section = "설정" }
    key(section) { Column(modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
        run {
            if (section != "설정") TextButton(onClick = { section = "설정" }) { Text("설정으로 돌아가기") }
            Headline("PREFERENCES", section, if (section == "설정") "나에게 맞는 감상 환경을 만들어요." else null)
        }
        if (section == "설정") {
            run { SettingsRow("재생", "배속 · 반복 · 취침 타이머 · 이어 재생") { section = "재생" } }
            run { SettingsRow("원본 영상", "자동 · 최고 화질 · 전체화면 회전") { section = "원본 영상" } }
            run { SettingsRow("음향 설정", "이퀄라이저 · 공간 음향 · 프리셋", openSound) }
            run { SettingsRow("화면과 색 테마", "${colorTheme.title} · ${if (dark) "다크 모드" else "라이트 모드"}") { section = "화면과 색 테마" } }
            run { SettingsRow("기기 저장", "라이브러리 백업 · 복원 · 재생 기록") { section = "기기 저장" } }
            run { SettingsRow("음악 파일 저장", "완청 자동 저장 · 저장 결과 · 파일 중복 정리") { section="음악 파일 저장" } }
            run { SettingsRow("앱 업데이트", "최신 버전과 개선사항 확인") { section = "앱 업데이트" } }
        }
        if (section == "원본 영상") VideoSettings()
        if (section == "재생") run {
            PlaybackOptions(controller, playback, deadline, radioActive)
            ListeningSettings(store, controller, playback.playing || playback.buffering)
            Text("오디오 전용 스트림을 먼저 사용해요. 제공되지 않으면 영상이 포함된 스트림에서 소리만 재생해요.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ListItem(headlineContent = { Text("다음 곡 미리 준비") },
                supportingContent = { Text("데이터 사용량이 제한되지 않은 연결에서 다음 한 곡을 미리 준비해요.") },
                trailingContent = { Switch(preload, { scope.launch { store.setPreload(it) } }) })
            ListItem(headlineContent = { Text("관련 곡 이어 재생") },
                supportingContent = { Text("대기열이 끝나면 같은 목록이나 채널에서 아직 듣지 않은 곡을 찾아요.") },
                trailingContent = { Switch(autoplay, { scope.launch { store.setAutoplay(it) } }) })
        }
        if (section == "화면과 색 테마") {
            run {
            ListItem(headlineContent = { Text("다크 모드") }, trailingContent = {
                Switch(checked = dark, onCheckedChange = setDark,
                    modifier = Modifier.semantics { contentDescription = "다크 모드" })
            })
            SectionTitle("컬러 테마", 0)
            }
            AppColorTheme.entries.forEach { theme -> run {
                ListItem(headlineContent = { Text(theme.title) },
                    leadingContent = { Box(Modifier.size(32.dp).clip(CircleShape).background(if (dark) theme.dark else theme.light)) },
                    trailingContent = { RadioButton(colorTheme == theme, onClick = null) },
                    modifier = Modifier.selectable(colorTheme == theme, role = Role.RadioButton) { setColorTheme(theme) })
            } }
            run { Text("선택한 색은 앱 전체에 바로 적용되고 기기에 저장돼요.", Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium) }
        }
        if (section == "기기 저장") run {
            LibraryBackupControls(store, controller)
            ListItem(headlineContent = { Text("재생 기록 지우기") },
                supportingContent = { Text("최근 재생과 트랙별 재생 위치를 삭제해요.") },
                modifier = Modifier.clickable(onClick = clearHistory))
        }
        if (section == "앱 업데이트") run { UpdateControls(openInstalledNotes) }
        if (section == "음악 파일 저장") run { MusicStorageSettings() }
    } }
}

@Composable
internal fun SettingsRow(title: String, detail: String, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(detail) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick))
}

private fun time(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0)
    return if (safe >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", safe / 3600, safe / 60 % 60, safe % 60)
    else String.format(Locale.ROOT, "%d:%02d", safe / 60, safe % 60)
}
