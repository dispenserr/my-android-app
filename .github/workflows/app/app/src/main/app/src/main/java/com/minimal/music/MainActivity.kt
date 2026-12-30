package com.minimal.music

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

private val AppleRed = Color(0xFFFA2D48)

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val uri: Uri,
    val albumArtUri: Uri
)

data class ArtData(
    val bitmap: ImageBitmap,
    val rawBitmap: Bitmap,
    val dominantColor: Color
)

data class UserPlaylist(
    val id: String,
    val name: String,
    val songIds: List<Long>
)

data class LyricLine(
    val timeMs: Long,
    val text: String
)

enum class RepeatMode { OFF, ALL, ONE }
enum class MainTab { HOME, LIBRARY, SEARCH }
enum class NpMode { ARTWORK, LYRICS, QUEUE }

sealed class LibraryScreen {
    data object Root : LibraryScreen()
    data object Songs : LibraryScreen()
    data object Favorites : LibraryScreen()
    data object Playlists : LibraryScreen()
    data class PlaylistDetail(val playlistId: String) : LibraryScreen()
    data object Albums : LibraryScreen()
    data class AlbumDetail(val albumName: String) : LibraryScreen()
    data object Artists : LibraryScreen()
    data class ArtistDetail(val artistName: String) : LibraryScreen()
}

// Persistent Offline Store (Favorites, Playlists, Recent, Lyrics, Theme)
object MusicPrefs {
    private const val PREFS = "minimal_music_prefs"
    private const val KEY_FAVS = "favorites"
    private const val KEY_RECENT = "recent"
    private const val KEY_PLAYLISTS = "playlists"
    private const val KEY_DARK = "dark_mode"
    private const val KEY_LYRICS_PREFIX = "lrc_"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadDarkMode(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DARK, true)
    fun saveDarkMode(ctx: Context, dark: Boolean) = prefs(ctx).edit().putBoolean(KEY_DARK, dark).apply()

    fun loadFavorites(ctx: Context): Set<Long> {
        val raw = prefs(ctx).getStringSet(KEY_FAVS, emptySet()) ?: emptySet()
        return raw.mapNotNull { it.toLongOrNull() }.toSet()
    }

    fun saveFavorites(ctx: Context, favs: Set<Long>) {
        prefs(ctx).edit().putStringSet(KEY_FAVS, favs.map { it.toString() }.toSet()).apply()
    }

    fun loadRecent(ctx: Context): List<Long> {
        val raw = prefs(ctx).getString(KEY_RECENT, "") ?: ""
        return raw.split(",").mapNotNull { it.toLongOrNull() }
    }

    fun saveRecent(ctx: Context, recent: List<Long>) {
        prefs(ctx).edit().putString(KEY_RECENT, recent.take(20).joinToString(",")).apply()
    }

    fun loadPlaylists(ctx: Context): List<UserPlaylist> {
        val raw = prefs(ctx).getString(KEY_PLAYLISTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val idsArr = obj.optJSONArray("songIds") ?: JSONArray()
                val ids = (0 until idsArr.length()).mapNotNull { j -> idsArr.optLong(j) }
                UserPlaylist(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    songIds = ids
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun savePlaylists(ctx: Context, playlists: List<UserPlaylist>) {
        val arr = JSONArray()
        playlists.forEach { p ->
            val ids = JSONArray()
            p.songIds.forEach { ids.put(it) }
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("songIds", ids)
            )
        }
        prefs(ctx).edit().putString(KEY_PLAYLISTS, arr.toString()).apply()
    }

    fun loadLyrics(ctx: Context, songId: Long): String? =
        prefs(ctx).getString(KEY_LYRICS_PREFIX + songId, null)

    fun saveLyrics(ctx: Context, songId: Long, lrcText: String) {
        prefs(ctx).edit().putString(KEY_LYRICS_PREFIX + songId, lrcText).apply()
    }
}

fun parseLrc(raw: String): List<LyricLine> {
    val regex = Regex("""\[(\d+):(\d+)(?:\.(\d+))?](.*)""")
    val lines = mutableListOf<LyricLine>()
    raw.lines().forEach { line ->
        val m = regex.find(line.trim())
        if (m != null) {
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val sec = m.groupValues[2].toLongOrNull() ?: 0L
            val fracStr = m.groupValues[3]
            val fracMs = when (fracStr.length) {
                0 -> 0L
                1 -> fracStr.toLong() * 100
                2 -> fracStr.toLong() * 10
                else -> fracStr.take(3).toLong()
            }
            val text = m.groupValues[4].trim()
            if (text.isNotEmpty()) {
                lines.add(LyricLine(min * 60_000 + sec * 1_000 + fracMs, text))
            }
        }
    }
    return lines.sortedBy { it.timeMs }
}

object AlbumArtCache {
    private val cache = LruCache<Long, ArtData>(60)

    suspend fun load(context: Context, song: Song, sizePx: Int = 512): ArtData? {
        cache.get(song.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bitmap = try {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(context, song.uri)
                val bytes = retriever.embeddedPicture
                retriever.release()
                if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
            } catch (_: Exception) {
                null
            } ?: try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(song.albumArtUri, Size(sizePx, sizePx), null)
                } else null
            } catch (_: Exception) {
                null
            }

            bitmap?.let {
                val artData = ArtData(it.asImageBitmap(), it, extractAverageColor(it))
                cache.put(song.id, artData)
                artData
            }
        }
    }

    private fun extractAverageColor(bitmap: Bitmap): Color {
        val scaled = Bitmap.createScaledBitmap(bitmap, 1, 1, true)
        val pixel = scaled.getPixel(0, 0)
        val r = ((pixel shr 16) and 0xFF) / 255f
        val g = ((pixel shr 8) and 0xFF) / 255f
        val b = (pixel and 0xFF) / 255f
        return Color(
            red = (r * 0.62f).coerceIn(0.08f, 0.68f),
            green = (g * 0.62f).coerceIn(0.08f, 0.68f),
            blue = (b * 0.62f).coerceIn(0.08f, 0.68f)
        )
    }
}

fun queryLocalSongs(context: Context): List<Song> {
    val songs = mutableListOf<Song>()
    val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.ALBUM_ID
    )
    val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 5000"
    val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

    context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
        val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
        val albumArtBase = Uri.parse("content://media/external/audio/albumart")

        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val title = cursor.getString(titleCol) ?: "Unknown Title"
            val artistRaw = cursor.getString(artistCol)
            val artist = if (artistRaw.isNullOrBlank() || artistRaw == "<unknown>") "Unknown Artist" else artistRaw
            val album = cursor.getString(albumCol) ?: "Unknown Album"
            val duration = cursor.getLong(durationCol)
            val albumId = cursor.getLong(albumIdCol)

            songs.add(
                Song(
                    id = id,
                    title = title,
                    artist = artist,
                    album = album,
                    duration = duration,
                    uri = ContentUris.withAppendedId(collection, id),
                    albumArtUri = ContentUris.withAppendedId(albumArtBase, albumId)
                )
            )
        }
    }
    return songs
}

fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val ctx = LocalContext.current
            var isDark by remember { mutableStateOf(MusicPrefs.loadDarkMode(ctx)) }
            val scheme = if (isDark) darkColorScheme(primary = AppleRed, background = Color.Black, surface = Color(0xFF1C1C1E))
            else lightColorScheme(primary = AppleRed, background = Color(0xFFF2F2F7), surface = Color.White)

            MaterialTheme(colorScheme = scheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = scheme.background) {
                    MusicPlayerApp(
                        isDark = isDark,
                        onToggleDark = {
                            isDark = !isDark
                            MusicPrefs.saveDarkMode(ctx, isDark)
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun MusicPlayerApp(isDark: Boolean, onToggleDark: () -> Unit) {
    val context = LocalContext.current
    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else Manifest.permission.READ_EXTERNAL_STORAGE

    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(audioPermission)
    }
    if (!hasPermission) {
        PermissionScreen(onGrant = { permissionLauncher.launch(audioPermission) })
        return
    }

    val bgColor = if (isDark) Color.Black else Color(0xFFF5F5F7)
    val cardColor = if (isDark) Color(0xFF1C1C1E) else Color.White
    val primaryText = if (isDark) Color.White else Color(0xFF111113)
    val secondaryText = if (isDark) Color(0xFF8E8E93) else Color(0xFF6E6E73)
    val dividerColor = if (isDark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val glassBg = if (isDark) Color(0xFF232326).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.92f)

    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var favorites by remember { mutableStateOf(MusicPrefs.loadFavorites(context)) }
    var recentIds by remember { mutableStateOf(MusicPrefs.loadRecent(context)) }
    var playlists by remember { mutableStateOf(MusicPrefs.loadPlaylists(context)) }

    var activeTab by remember { mutableStateOf(MainTab.LIBRARY) }
    var libraryScreen by remember { mutableStateOf<LibraryScreen>(LibraryScreen.Root) }
    var searchQuery by remember { mutableStateOf("") }

    var queue by remember { mutableStateOf<List<Song>>(emptyList()) }
    var currentIndex by remember { mutableIntStateOf(-1) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var shuffleEnabled by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableStateOf(RepeatMode.OFF) }
    var autoplayEnabled by remember { mutableStateOf(true) }
    var showNowPlaying by remember { mutableStateOf(false) }

    // Sleep timer state
    var sleepEndTimeMs by remember { mutableLongStateOf(0L) }
    var sleepRemainingMin by remember { mutableIntStateOf(0) }
    var showSleepDialog by remember { mutableStateOf(false) }

    // Playlist dialogs
    var showNewPlaylistDialog by remember { mutableStateOf(false) }
    var addToPlaylistSong by remember { mutableStateOf<Song?>(null) }

    val mediaPlayer = remember { MediaPlayer() }
    val mediaSession = remember { MediaSession(context, "MinimalMusicSession") }
    val currentSong = queue.getOrNull(currentIndex)

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { queryLocalSongs(context) }
        songs = loaded
        queue = loaded
        isLoading = false
    }

    fun pushRecent(songId: Long) {
        val updated = (listOf(songId) + recentIds.filter { it != songId }).take(20)
        recentIds = updated
        MusicPrefs.saveRecent(context, updated)
    }

    fun updateMediaSessionState(song: Song?, playing: Boolean, pos: Long, dur: Long) {
        val state = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_SEEK_TO
            )
            .setState(
                if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                pos,
                if (playing) 1f else 0f
            )
            .build()
        mediaSession.setPlaybackState(state)
        song?.let {
            mediaSession.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, it.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, it.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, it.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
                    .build()
            )
        }
        mediaSession.isActive = song != null
    }

    fun playFromList(list: List<Song>, index: Int) {
        if (list.isEmpty() || index !in list.indices) return
        queue = list
        currentIndex = index
        val song = list[index]
        pushRecent(song.id)
        try {
            mediaPlayer.reset()
            mediaPlayer.setDataSource(context, song.uri)
            mediaPlayer.setOnPreparedListener { mp ->
                durationMs = mp.duration.toLong()
                positionMs = 0L
                mp.start()
                isPlaying = true
                updateMediaSessionState(song, true, 0L, durationMs)
            }
            mediaPlayer.prepareAsync()
        } catch (_: Exception) {
            isPlaying = false
        }
    }

    fun playNext(fromCompletion: Boolean = false) {
        if (queue.isEmpty()) return
        if (fromCompletion && repeatMode == RepeatMode.ONE) {
            playFromList(queue, currentIndex)
            return
        }
        val next = if (shuffleEnabled && queue.size > 1) {
            var c = Random.nextInt(queue.size)
            while (c == currentIndex) c = Random.nextInt(queue.size)
            c
        } else {
            val n = currentIndex + 1
            if (n < queue.size) n
            else if (repeatMode == RepeatMode.ALL || !fromCompletion || autoplayEnabled) 0
            else {
                isPlaying = false
                updateMediaSessionState(currentSong, false, positionMs, durationMs)
                return
            }
        }
        playFromList(queue, next)
    }

    fun playPrevious() {
        if (queue.isEmpty()) return
        if (mediaPlayer.currentPosition > 3000) {
            mediaPlayer.seekTo(0)
            positionMs = 0L
        } else {
            val prev = if (currentIndex > 0) currentIndex - 1 else queue.lastIndex
            playFromList(queue, prev)
        }
    }

    fun togglePlayPause() {
        if (currentSong == null && songs.isNotEmpty()) {
            playFromList(songs, 0)
            return
        }
        if (isPlaying) {
            mediaPlayer.pause()
            isPlaying = false
        } else {
            mediaPlayer.start()
            isPlaying = true
        }
        updateMediaSessionState(currentSong, isPlaying, positionMs, durationMs)
    }

    fun toggleFavorite(songId: Long) {
        val next = if (songId in favorites) favorites - songId else favorites + songId
        favorites = next
        MusicPrefs.saveFavorites(context, next)
    }

    DisposableEffect(mediaPlayer, mediaSession) {
        mediaPlayer.setOnCompletionListener { playNext(fromCompletion = true) }
        mediaSession.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { if (!isPlaying) togglePlayPause() }
            override fun onPause() { if (isPlaying) togglePlayPause() }
            override fun onSkipToNext() { playNext() }
            override fun onSkipToPrevious() { playPrevious() }
            override fun onSeekTo(pos: Long) {
                mediaPlayer.seekTo(pos.toInt())
                positionMs = pos
            }
        })
        onDispose {
            mediaSession.release()
            mediaPlayer.release()
        }
    }

    // Position ticker + sleep timer
    LaunchedEffect(isPlaying, currentSong, sleepEndTimeMs) {
        while (isPlaying || sleepEndTimeMs > 0L) {
            if (isPlaying) {
                try { positionMs = mediaPlayer.currentPosition.toLong() } catch (_: Exception) {}
            }
            if (sleepEndTimeMs > 0L) {
                val left = sleepEndTimeMs - System.currentTimeMillis()
                if (left <= 0L) {
                    sleepEndTimeMs = 0L
                    sleepRemainingMin = 0
                    if (isPlaying) togglePlayPause()
                } else {
                    sleepRemainingMin = ((left / 60_000L) + 1).toInt()
                }
            }
            delay(300)
        }
    }

    val albums = remember(songs) { songs.groupBy { it.album }.toSortedMap() }
    val artists = remember(songs) { songs.groupBy { it.artist }.toSortedMap() }
    val recentSongs = remember(songs, recentIds) {
        val map = songs.associateBy { it.id }
        recentIds.mapNotNull { map[it] }.ifEmpty { songs.take(10) }
    }
    val favoriteSongs = remember(songs, favorites) { songs.filter { it.id in favorites } }

    Box(modifier = Modifier.fillMaxSize().background(bgColor)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            if (isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AppleRed)
                }
            } else {
                when (activeTab) {
                    MainTab.HOME -> HomeTabContent(
                        recentSongs = recentSongs,
                        favoriteSongs = favoriteSongs,
                        allSongs = songs,
                        currentSong = currentSong,
                        isDark = isDark,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        cardColor = cardColor,
                        onToggleDark = onToggleDark,
                        onPlayStation = {
                            if (songs.isNotEmpty()) {
                                shuffleEnabled = true
                                playFromList(songs, Random.nextInt(songs.size))
                            }
                        },
                        onPlayFavorites = {
                            if (favoriteSongs.isNotEmpty()) playFromList(favoriteSongs, 0)
                        },
                        onOpenAlbum = { albumName ->
                            activeTab = MainTab.LIBRARY
                            libraryScreen = LibraryScreen.AlbumDetail(albumName)
                        },
                        onSongClick = { song ->
                            val idx = recentSongs.indexOfFirst { it.id == song.id }
                            if (idx >= 0) playFromList(recentSongs, idx)
                        }
                    )

                    MainTab.LIBRARY -> LibraryTabContent(
                        screen = libraryScreen,
                        songs = songs,
                        albums = albums,
                        artists = artists,
                        favorites = favorites,
                        favoriteSongs = favoriteSongs,
                        playlists = playlists,
                        recentSongs = recentSongs,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        dividerColor = dividerColor,
                        cardColor = cardColor,
                        sleepRemainingMin = sleepRemainingMin,
                        onNavigate = { libraryScreen = it },
                        onPlayList = { list, idx -> playFromList(list, idx) },
                        onToggleFav = { toggleFavorite(it) },
                        onNewPlaylist = { showNewPlaylistDialog = true },
                        onOpenSleep = { showSleepDialog = true },
                        onOpenAddToPlaylist = { addToPlaylistSong = it },
                        onDeletePlaylist = { pid ->
                            val updated = playlists.filter { it.id != pid }
                            playlists = updated
                            MusicPrefs.savePlaylists(context, updated)
                            libraryScreen = LibraryScreen.Playlists
                        }
                    )

                    MainTab.SEARCH -> SearchTabContent(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        songs = songs,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        cardColor = cardColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        dividerColor = dividerColor,
                        onPlayList = { list, idx -> playFromList(list, idx) },
                        onMoreClick = { addToPlaylistSong = it }
                    )
                }
            }
        }

        // Bottom Floating Pill Mini-Player + Liquid Glass Tab Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (currentSong != null) {
                MiniPlayerPill(
                    song = currentSong,
                    isPlaying = isPlaying,
                    glassBg = glassBg,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    onTogglePlay = { togglePlayPause() },
                    onNext = { playNext() },
                    onClick = { showNowPlaying = true }
                )
            }
            FloatingTabBar(
                activeTab = activeTab,
                glassBg = glassBg,
                isDark = isDark,
                onSelect = { tab ->
                    activeTab = tab
                    if (tab == MainTab.LIBRARY) libraryScreen = LibraryScreen.Root
                }
            )
        }

        // Full-Screen Now Playing Sheet
        AnimatedVisibility(
            visible = showNowPlaying && currentSong != null,
            enter = slideInVertically(initialOffsetY = { it }, animationSpec = tween(320)) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }, animationSpec = tween(260)) + fadeOut()
        ) {
            currentSong?.let { song ->
                NowPlayingOverlay(
                    song = song,
                    queue = queue,
                    currentIndex = currentIndex,
                    isPlaying = isPlaying,
                    isFavorite = song.id in favorites,
                    positionMs = positionMs,
                    durationMs = durationMs.coerceAtLeast(song.duration),
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    autoplayEnabled = autoplayEnabled,
                    sleepRemainingMin = sleepRemainingMin,
                    onDismiss = { showNowPlaying = false },
                    onTogglePlay = { togglePlayPause() },
                    onNext = { playNext() },
                    onPrevious = { playPrevious() },
                    onJumpTo = { idx -> playFromList(queue, idx) },
                    onSeek = { target ->
                        positionMs = target
                        mediaPlayer.seekTo(target.toInt())
                    },
                    onToggleFavorite = { toggleFavorite(song.id) },
                    onToggleShuffle = { shuffleEnabled = !shuffleEnabled },
                    onCycleRepeat = {
                        repeatMode = when (repeatMode) {
                            RepeatMode.OFF -> RepeatMode.ALL
                            RepeatMode.ALL -> RepeatMode.ONE
                            RepeatMode.ONE -> RepeatMode.OFF
                        }
                    },
                    onToggleAutoplay = { autoplayEnabled = !autoplayEnabled },
                    onOpenSleep = { showSleepDialog = true },
                    onOpenAddToPlaylist = { addToPlaylistSong = song }
                )
            }
        }
    }

    // Sleep Timer Dialog
    if (showSleepDialog) {
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            containerColor = cardColor,
            title = { Text("Sleep Timer", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    listOf(0 to "Off", 15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "60 minutes").forEach { (mins, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    sleepEndTimeMs = if (mins == 0) 0L else System.currentTimeMillis() + mins * 60_000L
                                    sleepRemainingMin = mins
                                    showSleepDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(label, color = primaryText, fontSize = 16.sp)
                            if ((mins == 0 && sleepEndTimeMs == 0L) || (mins > 0 && sleepRemainingMin in (mins - 1)..mins)) {
                                Icon(Icons.Rounded.Check, null, tint = AppleRed)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSleepDialog = false }) { Text("Close", color = AppleRed) }
            }
        )
    }

    // New Playlist Dialog
    if (showNewPlaylistDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewPlaylistDialog = false },
            containerColor = cardColor,
            title = { Text("New Playlist", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text("Playlist name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) {
                        val updated = playlists + UserPlaylist(System.currentTimeMillis().toString(), trimmed, emptyList())
                        playlists = updated
                        MusicPrefs.savePlaylists(context, updated)
                    }
                    showNewPlaylistDialog = false
                }) { Text("Create", color = AppleRed, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { showNewPlaylistDialog = false }) { Text("Cancel", color = secondaryText) }
            }
        )
    }

    // Add Song to Playlist Dialog
    addToPlaylistSong?.let { targetSong ->
        AlertDialog(
            onDismissRequest = { addToPlaylistSong = null },
            containerColor = cardColor,
            title = { Text("Add to Playlist", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                toggleFavorite(targetSong.id)
                                addToPlaylistSong = null
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (targetSong.id in favorites) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            null,
                            tint = AppleRed
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            if (targetSong.id in favorites) "Remove from Favorites" else "Add to Favorites",
                            color = primaryText
                        )
                    }
                    HorizontalDivider(color = dividerColor)
                    if (playlists.isEmpty()) {
                        Text(
                            "No custom playlists yet. Create one in Library → Playlists.",
                            color = secondaryText,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    } else {
                        playlists.forEach { pl ->
                            val alreadyIn = targetSong.id in pl.songIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val updated = playlists.map {
                                            if (it.id == pl.id) {
                                                val newIds = if (alreadyIn) it.songIds - targetSong.id else it.songIds + targetSong.id
                                                it.copy(songIds = newIds)
                                            } else it
                                        }
                                        playlists = updated
                                        MusicPrefs.savePlaylists(context, updated)
                                        addToPlaylistSong = null
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(pl.name, color = primaryText, fontSize = 16.sp)
                                if (alreadyIn) Icon(Icons.Rounded.Check, null, tint = AppleRed)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { addToPlaylistSong = null }) { Text("Done", color = AppleRed) }
            }
        )
    }
}

@Composable
fun HomeTabContent(
    recentSongs: List<Song>,
    favoriteSongs: List<Song>,
    allSongs: List<Song>,
    currentSong: Song?,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    cardColor: Color,
    onToggleDark: () -> Unit,
    onPlayStation: () -> Unit,
    onPlayFavorites: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onSongClick: (Song) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(bottom = 170.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Home", color = primaryText, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
                IconButton(
                    onClick = onToggleDark,
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(cardColor)
                ) {
                    Icon(
                        if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                        contentDescription = "Theme",
                        tint = primaryText,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        item {
            Text(
                "Top Picks for You",
                color = primaryText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .width(260.dp)
                            .height(300.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFFFF6A00), Color(0xFFFA2D48), Color(0xFFD61A5E))
                                )
                            )
                            .clickable(onClick = onPlayStation)
                            .padding(20.dp)
                    ) {
                        Icon(
                            Icons.Rounded.AllInclusive,
                            null,
                            tint = Color.White.copy(alpha = 0.22f),
                            modifier = Modifier.size(160.dp).align(Alignment.Center)
                        )
                        Text("music", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.align(Alignment.TopEnd))
                        Column(modifier = Modifier.align(Alignment.BottomStart)) {
                            Text("Made for You", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                            Text("Your Station", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("${allSongs.size} offline songs", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                        }
                    }
                }
                item {
                    Box(
                        modifier = Modifier
                            .width(240.dp)
                            .height(300.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF6A5ACD), Color(0xFFFA2D48))
                                )
                            )
                            .clickable(onClick = onPlayFavorites)
                            .padding(20.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Star,
                            null,
                            tint = Color.White.copy(alpha = 0.25f),
                            modifier = Modifier.size(140.dp).align(Alignment.Center)
                        )
                        Column(modifier = Modifier.align(Alignment.BottomStart)) {
                            Text("Collection", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                            Text("Favorites Mix", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("${favoriteSongs.size} starred songs", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        if (recentSongs.isNotEmpty()) {
            item {
                Spacer(Modifier.height(26.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Recently Played", color = primaryText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Icon(Icons.Rounded.ChevronRight, null, tint = secondaryText, modifier = Modifier.size(26.dp))
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(recentSongs.take(12), key = { it.id }) { song ->
                        Column(
                            modifier = Modifier.width(152.dp).clickable { onSongClick(song) }
                        ) {
                            AlbumArtwork(
                                song = song,
                                cornerRadius = 12,
                                modifier = Modifier.size(152.dp)
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                song.title,
                                color = if (currentSong?.id == song.id) AppleRed else primaryText,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                song.artist,
                                color = secondaryText,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryTabContent(
    screen: LibraryScreen,
    songs: List<Song>,
    albums: Map<String, List<Song>>,
    artists: Map<String, List<Song>>,
    favorites: Set<Long>,
    favoriteSongs: List<Song>,
    playlists: List<UserPlaylist>,
    recentSongs: List<Song>,
    currentSong: Song?,
    isPlaying: Boolean,
    primaryText: Color,
    secondaryText: Color,
    dividerColor: Color,
    cardColor: Color,
    sleepRemainingMin: Int,
    onNavigate: (LibraryScreen) -> Unit,
    onPlayList: (List<Song>, Int) -> Unit,
    onToggleFav: (Long) -> Unit,
    onNewPlaylist: () -> Unit,
    onOpenSleep: () -> Unit,
    onOpenAddToPlaylist: (Song) -> Unit,
    onDeletePlaylist: (String) -> Unit
) {
    when (screen) {
        LibraryScreen.Root -> {
            LazyColumn(contentPadding = PaddingValues(bottom = 170.dp)) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Library", color = primaryText, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
                        Row(
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(cardColor).padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onNewPlaylist, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Rounded.PlaylistAdd, "New Playlist", tint = primaryText, modifier = Modifier.size(22.dp))
                            }
                            IconButton(onClick = onOpenSleep, modifier = Modifier.size(36.dp)) {
                                Icon(
                                    Icons.Rounded.Bedtime,
                                    "Sleep Timer",
                                    tint = if (sleepRemainingMin > 0) AppleRed else primaryText,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // 3-Column Apple Music Grid (matches your screenshot!)
                val gridSongs = recentSongs.distinctBy { it.album }.take(6)
                if (gridSongs.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            gridSongs.chunked(3).forEach { rowSongs ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowSongs.forEach { s ->
                                        Column(
                                            modifier = Modifier.weight(1f).clickable {
                                                onNavigate(LibraryScreen.AlbumDetail(s.album))
                                            }
                                        ) {
                                            AlbumArtwork(song = s, cornerRadius = 10, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                            Spacer(Modifier.height(5.dp))
                                            Text(s.album, color = primaryText, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    repeat(3 - rowSongs.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                        Spacer(Modifier.height(22.dp))
                    }
                }

                // Category Rows
                item {
                    LibraryNavRow(Icons.Rounded.QueueMusic, "Playlists", "${playlists.size}", primaryText, secondaryText, dividerColor) {
                        onNavigate(LibraryScreen.Playlists)
                    }
                    LibraryNavRow(Icons.Rounded.Star, "Favorites", "${favoriteSongs.size}", primaryText, secondaryText, dividerColor) {
                        onNavigate(LibraryScreen.Favorites)
                    }
                    LibraryNavRow(Icons.Rounded.Mic, "Artists", "${artists.size}", primaryText, secondaryText, dividerColor) {
                        onNavigate(LibraryScreen.Artists)
                    }
                    LibraryNavRow(Icons.Rounded.Album, "Albums", "${albums.size}", primaryText, secondaryText, dividerColor) {
                        onNavigate(LibraryScreen.Albums)
                    }
                    LibraryNavRow(Icons.Rounded.MusicNote, "Songs", "${songs.size}", primaryText, secondaryText, dividerColor) {
                        onNavigate(LibraryScreen.Songs)
                    }
                }
            }
        }

        LibraryScreen.Songs -> SubSongListScreen("Songs", songs, currentSong, isPlaying, primaryText, secondaryText, dividerColor, onBack = { onNavigate(LibraryScreen.Root) }, onPlayList = onPlayList, onMore = onOpenAddToPlaylist)

        LibraryScreen.Favorites -> SubSongListScreen("Favorites", favoriteSongs, currentSong, isPlaying, primaryText, secondaryText, dividerColor, onBack = { onNavigate(LibraryScreen.Root) }, onPlayList = onPlayList, onMore = onOpenAddToPlaylist)

        LibraryScreen.Playlists -> {
            Column(Modifier.fillMaxSize()) {
                SubHeader("Playlists", primaryText, onBack = { onNavigate(LibraryScreen.Root) }) {
                    IconButton(onClick = onNewPlaylist) { Icon(Icons.Rounded.Add, null, tint = AppleRed) }
                }
                if (playlists.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Tap + to create your first playlist", color = secondaryText)
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = 170.dp)) {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onNavigate(LibraryScreen.PlaylistDetail(pl.id)) }
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(cardColor),
                                    contentAlignment = Alignment.Center
                                ) { Icon(Icons.Rounded.QueueMusic, null, tint = AppleRed) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(pl.name, color = primaryText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                    Text("${pl.songIds.size} songs", color = secondaryText, fontSize = 13.sp)
                                }
                                Icon(Icons.Rounded.ChevronRight, null, tint = secondaryText)
                            }
                            HorizontalDivider(color = dividerColor, thickness = 0.5.dp, modifier = Modifier.padding(start = 80.dp))
                        }
                    }
                }
            }
        }

        is LibraryScreen.PlaylistDetail -> {
            val pl = playlists.find { it.id == screen.playlistId }
            val plSongs = if (pl != null) songs.filter { it.id in pl.songIds } else emptyList()
            Column(Modifier.fillMaxSize()) {
                SubHeader(pl?.name ?: "Playlist", primaryText, onBack = { onNavigate(LibraryScreen.Playlists) }) {
                    if (pl != null) {
                        IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                            Icon(Icons.Rounded.Delete, "Delete", tint = AppleRed)
                        }
                    }
                }
                if (plSongs.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Tap ••• on any song to add it here", color = secondaryText)
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = 170.dp)) {
                        itemsIndexed(plSongs, key = { _, s -> s.id }) { idx, s ->
                            SongRowV2(s, currentSong?.id == s.id, currentSong?.id == s.id && isPlaying, primaryText, secondaryText, { onPlayList(plSongs, idx) }, { onOpenAddToPlaylist(s) })
                            HorizontalDivider(color = dividerColor, thickness = 0.5.dp, modifier = Modifier.padding(start = 84.dp, end = 20.dp))
                        }
                    }
                }
            }
        }

        LibraryScreen.Albums -> {
            Column(Modifier.fillMaxSize()) {
                SubHeader("Albums", primaryText, onBack = { onNavigate(LibraryScreen.Root) })
                LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 170.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val albumEntries = albums.entries.toList()
                    items(albumEntries.chunked(2)) { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            pair.forEach { (name, list) ->
                                Column(Modifier.weight(1f).clickable { onNavigate(LibraryScreen.AlbumDetail(name)) }) {
                                    AlbumArtwork(list.first(), cornerRadius = 12, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                    Spacer(Modifier.height(6.dp))
                                    Text(name, color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(list.first().artist, color = secondaryText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        is LibraryScreen.AlbumDetail -> {
            val list = albums[screen.albumName] ?: emptyList()
            SubSongListScreen(screen.albumName, list, currentSong, isPlaying, primaryText, secondaryText, dividerColor, onBack = { onNavigate(LibraryScreen.Albums) }, onPlayList = onPlayList, onMore = onOpenAddToPlaylist)
        }

        LibraryScreen.Artists -> {
            Column(Modifier.fillMaxSize()) {
                SubHeader("Artists", primaryText, onBack = { onNavigate(LibraryScreen.Root) })
                LazyColumn(contentPadding = PaddingValues(bottom = 170.dp)) {
                    items(artists.entries.toList(), key = { it.key }) { (artist, list) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigate(LibraryScreen.ArtistDetail(artist)) }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AlbumArtwork(list.first(), cornerRadius = 24, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(artist, color = primaryText, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${list.size} songs", color = secondaryText, fontSize = 13.sp)
                            }
                            Icon(Icons.Rounded.ChevronRight, null, tint = secondaryText)
                        }
                        HorizontalDivider(color = dividerColor, thickness = 0.5.dp, modifier = Modifier.padding(start = 80.dp))
                    }
                }
            }
        }

        is LibraryScreen.ArtistDetail -> {
            val list = artists[screen.artistName] ?: emptyList()
            SubSongListScreen(screen.artistName, list, currentSong, isPlaying, primaryText, secondaryText, dividerColor, onBack = { onNavigate(LibraryScreen.Artists) }, onPlayList = onPlayList, onMore = onOpenAddToPlaylist)
        }
    }
}

@Composable
fun SearchTabContent(
    query: String,
    onQueryChange: (String) -> Unit,
    songs: List<Song>,
    currentSong: Song?,
    isPlaying: Boolean,
    cardColor: Color,
    primaryText: Color,
    secondaryText: Color,
    dividerColor: Color,
    onPlayList: (List<Song>, Int) -> Unit,
    onMoreClick: (Song) -> Unit
) {
    val filtered = remember(songs, query) {
        if (query.isBlank()) songs
        else songs.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.artist.contains(query, ignoreCase = true) ||
                it.album.contains(query, ignoreCase = true)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Text(
            "Search",
            color = primaryText,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 12.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(cardColor)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Search, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("Artists, songs, albums", color = secondaryText, fontSize = 15.sp)
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = primaryText, fontSize = 15.sp),
                    cursorBrush = SolidColor(AppleRed),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Icon(Icons.Rounded.Close, null, tint = secondaryText, modifier = Modifier.size(18.dp).clickable { onQueryChange("") })
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 170.dp)) {
            itemsIndexed(filtered, key = { _, s -> s.id }) { idx, s ->
                SongRowV2(s, currentSong?.id == s.id, currentSong?.id == s.id && isPlaying, primaryText, secondaryText, { onPlayList(filtered, idx) }, { onMoreClick(s) })
                HorizontalDivider(color = dividerColor, thickness = 0.5.dp, modifier = Modifier.padding(start = 84.dp, end = 20.dp))
            }
        }
    }
}

@Composable
fun SubHeader(
    title: String,
    primaryText: Color,
    onBack: () -> Unit,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Rounded.ArrowBack, "Back", tint = AppleRed)
        }
        Text(
            title,
            color = primaryText,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
    }
}

@Composable
fun SubSongListScreen(
    title: String,
    list: List<Song>,
    currentSong: Song?,
    isPlaying: Boolean,
    primaryText: Color,
    secondaryText: Color,
    dividerColor: Color,
    onBack: () -> Unit,
    onPlayList: (List<Song>, Int) -> Unit,
    onMore: (Song) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        SubHeader(title, primaryText, onBack = onBack)
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No songs here yet", color = secondaryText)
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 170.dp)) {
                itemsIndexed(list, key = { _, s -> s.id }) { idx, s ->
                    SongRowV2(s, currentSong?.id == s.id, currentSong?.id == s.id && isPlaying, primaryText, secondaryText, { onPlayList(list, idx) }, { onMore(s) })
                    HorizontalDivider(color = dividerColor, thickness = 0.5.dp, modifier = Modifier.padding(start = 84.dp, end = 20.dp))
                }
            }
        }
    }
}

@Composable
fun LibraryNavRow(
    icon: ImageVector,
    label: String,
    count: String,
    primaryText: Color,
    secondaryText: Color,
    dividerColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = AppleRed, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, color = primaryText, fontSize = 18.sp, fontWeight = FontWeight.Normal, modifier = Modifier.weight(1f))
        Text(count, color = secondaryText, fontSize = 14.sp)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Rounded.ChevronRight, null, tint = secondaryText, modifier = Modifier.size(22.dp))
    }
    HorizontalDivider(color = dividerColor, thickness = 0.5.dp, modifier = Modifier.padding(start = 62.dp, end = 20.dp))
}

@Composable
fun MiniPlayerPill(
    song: Song,
    isPlaying: Boolean,
    glassBg: Color,
    primaryText: Color,
    secondaryText: Color,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(18.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(glassBg)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlbumArtwork(song, cornerRadius = 10, modifier = Modifier.size(40.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, color = secondaryText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onTogglePlay, modifier = Modifier.size(40.dp)) {
            Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pause", tint = primaryText, modifier = Modifier.size(28.dp))
        }
        IconButton(onClick = onNext, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Rounded.SkipNext, "Next", tint = primaryText, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
fun FloatingTabBar(
    activeTab: MainTab,
    glassBg: Color,
    isDark: Boolean,
    onSelect: (MainTab) -> Unit
) {
    val activePillBg = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val inactiveColor = if (isDark) Color.White.copy(alpha = 0.65f) else Color.Black.copy(alpha = 0.6f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(20.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(glassBg)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(
            Triple(MainTab.HOME, "Home", Icons.Rounded.Home),
            Triple(MainTab.LIBRARY, "Library", Icons.Rounded.LibraryMusic),
            Triple(MainTab.SEARCH, "Search", Icons.Rounded.Search)
        ).forEach { (tab, label, icon) ->
            val selected = activeTab == tab
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) activePillBg else Color.Transparent)
                    .clickable { onSelect(tab) }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(icon, label, tint = if (selected) AppleRed else inactiveColor, modifier = Modifier.size(22.dp))
                Text(label, color = if (selected) AppleRed else inactiveColor, fontSize = 11.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
fun NowPlayingOverlay(
    song: Song,
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    isFavorite: Boolean,
    positionMs: Long,
    durationMs: Long,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    autoplayEnabled: Boolean,
    sleepRemainingMin: Int,
    onDismiss: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onJumpTo: (Int) -> Unit,
    onSeek: (Long) -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleAutoplay: () -> Unit,
    onOpenSleep: () -> Unit,
    onOpenAddToPlaylist: () -> Unit
) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat() }
    var currentVolume by remember { mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()) }

    var mode by remember { mutableStateOf(NpMode.ARTWORK) }
    var artData by remember(song.id) { mutableStateOf<ArtData?>(null) }
    val bgTint by animateColorAsState(artData?.dominantColor ?: Color(0xFF28211E), tween(600), label = "bgTint")
    val artScale by animateFloatAsState(if (isPlaying) 1f else 0.86f, spring(0.72f, 260f), label = "artScale")

    // Lyrics state & .lrc picker
    var rawLrc by remember(song.id) { mutableStateOf(MusicPrefs.loadLyrics(context, song.id)) }
    val lyricLines = remember(rawLrc) { rawLrc?.let { parseLrc(it) } ?: emptyList() }
    val lrcPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = try {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            } catch (_: Exception) { null }
            if (!text.isNullOrBlank()) {
                rawLrc = text
                MusicPrefs.saveLyrics(context, song.id, text)
            }
        }
    }

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    val displayPos = if (isScrubbing) scrubValue.toLong() else positionMs
    val safeDuration = durationMs.coerceAtLeast(1L)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                var dragSum = 0f
                detectVerticalDragGestures(
                    onDragEnd = { if (dragSum > 140f) onDismiss(); dragSum = 0f },
                    onVerticalDrag = { _, dy -> if (dy > 0) dragSum += dy }
                )
            }
    ) {
        // Ambient background
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(bgTint, bgTint.copy(alpha = 0.72f), Color(0xFF0A0A0C)))
            )
        )
        artData?.bitmap?.let { bmp ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Image(bmp, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(95.dp).alpha(0.32f))
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Drag Handle
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 14.dp)
                    .width(40.dp)
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.38f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            )

            // Main content area depending on mode
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (mode) {
                    NpMode.ARTWORK -> {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .scale(artScale)
                                    .shadow(28.dp, RoundedCornerShape(18.dp))
                                    .pointerInput(song.id) {
                                        var totalX = 0f
                                        detectHorizontalDragGestures(
                                            onDragEnd = {
                                                if (totalX < -100f) onNext()
                                                else if (totalX > 100f) onPrevious()
                                                totalX = 0f
                                            },
                                            onHorizontalDrag = { _, dx -> totalX += dx }
                                        )
                                    }
                            ) {
                                AlbumArtwork(song, cornerRadius = 18, onArtLoaded = { artData = it }, modifier = Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.height(28.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(song.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(song.artist, color = Color.White.copy(alpha = 0.72f), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = onToggleFavorite) {
                                    Icon(
                                        if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                        "Favorite",
                                        tint = if (isFavorite) AppleRed else Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                IconButton(onClick = onOpenAddToPlaylist) {
                                    Icon(Icons.Rounded.MoreHoriz, "More", tint = Color.White)
                                }
                            }
                        }
                    }

                    NpMode.LYRICS -> {
                        val listState = rememberLazyListState()
                        val activeIdx = remember(displayPos, lyricLines) {
                            lyricLines.indexOfLast { it.timeMs <= displayPos }.coerceAtLeast(0)
                        }
                        LaunchedEffect(activeIdx) {
                            if (lyricLines.isNotEmpty()) listState.animateScrollToItem(activeIdx.coerceAtLeast(0))
                        }
                        Column(Modifier.fillMaxSize()) {
                            CompactNowHeader(song, isFavorite, onToggleFavorite, onOpenAddToPlaylist) { artData = it }
                            Spacer(Modifier.height(14.dp))
                            if (lyricLines.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("No synced lyrics yet", color = Color.White.copy(alpha = 0.75f), fontSize = 16.sp)
                                        Spacer(Modifier.height(12.dp))
                                        Button(
                                            onClick = { lrcPicker.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.2f)),
                                            shape = RoundedCornerShape(50)
                                        ) {
                                            Text("Load .lrc Lyrics File", color = Color.White)
                                        }
                                    }
                                }
                            } else {
                                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 24.dp)) {
                                    itemsIndexed(lyricLines) { idx, line ->
                                        val active = idx == activeIdx
                                        Text(
                                            line.text,
                                            color = if (active) Color.White else Color.White.copy(alpha = 0.36f),
                                            fontSize = if (active) 26.sp else 20.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { onSeek(line.timeMs) }
                                                .padding(vertical = 10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    NpMode.QUEUE -> {
                        // Exact layout matching your 3rd screenshot!
                        Column(Modifier.fillMaxSize()) {
                            CompactNowHeader(song, isFavorite, onToggleFavorite, onOpenAddToPlaylist) { artData = it }
                            Spacer(Modifier.height(16.dp))

                            // 4 Pill Toggles
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                NpTogglePill(Icons.Rounded.Shuffle, shuffleEnabled, Modifier.weight(1f), onToggleShuffle)
                                NpTogglePill(
                                    if (repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                    repeatMode != RepeatMode.OFF,
                                    Modifier.weight(1f),
                                    onCycleRepeat
                                )
                                NpTogglePill(Icons.Rounded.AllInclusive, autoplayEnabled, Modifier.weight(1f), onToggleAutoplay)
                                NpTogglePill(Icons.Rounded.Bedtime, sleepRemainingMin > 0, Modifier.weight(1f), onOpenSleep)
                            }

                            Spacer(Modifier.height(20.dp))
                            Text("Continue Playing", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(
                                if (sleepRemainingMin > 0) "Sleep timer: ${sleepRemainingMin}m left" else "AutoPlaying from your library",
                                color = Color.White.copy(alpha = 0.58f),
                                fontSize = 13.sp
                            )
                            Spacer(Modifier.height(10.dp))

                            val upcoming = queue.drop(currentIndex + 1)
                            LazyColumn(Modifier.fillMaxSize()) {
                                itemsIndexed(upcoming, key = { i, s -> "${s.id}_$i" }) { offset, qSong ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onJumpTo(currentIndex + 1 + offset) }
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AlbumArtwork(qSong, cornerRadius = 8, modifier = Modifier.size(46.dp))
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(qSong.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(qSong.artist, color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Icon(Icons.Rounded.DragHandle, null, tint = Color.White.copy(alpha = 0.35f))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Scrubber
            Slider(
                value = displayPos.toFloat().coerceIn(0f, safeDuration.toFloat()),
                onValueChange = { isScrubbing = true; scrubValue = it },
                onValueChangeFinished = { isScrubbing = false; onSeek(scrubValue.toLong()) },
                valueRange = 0f..safeDuration.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                )
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(displayPos), color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
                Text("-${formatTime((safeDuration - displayPos).coerceAtLeast(0L))}", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
            }

            // Transport Controls
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onPrevious, modifier = Modifier.size(60.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(46.dp))
                }
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(74.dp)) {
                    Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pause", tint = Color.White, modifier = Modifier.size(60.dp))
                }
                IconButton(onClick = onNext, modifier = Modifier.size(60.dp)) {
                    Icon(Icons.Rounded.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(46.dp))
                }
            }

            // Volume Slider
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.VolumeMute, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
                Slider(
                    value = currentVolume,
                    onValueChange = {
                        currentVolume = it
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it.toInt(), 0)
                    },
                    valueRange = 0f..maxVolume,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White.copy(alpha = 0.9f),
                        activeTrackColor = Color.White.copy(alpha = 0.85f),
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                )
                Icon(Icons.Rounded.VolumeUp, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
            }

            // Bottom 3-Button Mode Bar (Lyrics | Sleep | Queue — matches screenshot!)
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModeCircleBtn(Icons.Rounded.FormatQuote, mode == NpMode.LYRICS) {
                    mode = if (mode == NpMode.LYRICS) NpMode.ARTWORK else NpMode.LYRICS
                }
                ModeCircleBtn(Icons.Rounded.Bedtime, sleepRemainingMin > 0, onOpenSleep)
                ModeCircleBtn(Icons.Rounded.FormatListBulleted, mode == NpMode.QUEUE) {
                    mode = if (mode == NpMode.QUEUE) NpMode.ARTWORK else NpMode.QUEUE
                }
            }
        }
    }
}

@Composable
fun CompactNowHeader(
    song: Song,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onMore: () -> Unit,
    onArtLoaded: (ArtData?) -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AlbumArtwork(song, cornerRadius = 10, onArtLoaded = onArtLoaded, modifier = Modifier.size(56.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, color = Color.White.copy(alpha = 0.72f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onToggleFavorite) {
            Icon(if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Favorite", tint = if (isFavorite) AppleRed else Color.White)
        }
        IconButton(onClick = onMore) {
            Icon(Icons.Rounded.MoreHoriz, "More", tint = Color.White)
        }
    }
}

@Composable
fun NpTogglePill(icon: ImageVector, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(50))
            .background(if (active) Color.White.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.16f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = if (active) Color(0xFF1C1C1E) else Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun ModeCircleBtn(icon: ImageVector, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (active) Color.White.copy(alpha = 0.78f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = if (active) Color(0xFF1C1C1E) else Color.White.copy(alpha = 0.78f), modifier = Modifier.size(24.dp))
    }
}

@Composable
fun SongRowV2(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    primaryText: Color,
    secondaryText: Color,
    onClick: () -> Unit,
    onMore: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            AlbumArtwork(song, cornerRadius = 8, modifier = Modifier.size(52.dp))
            if (isCurrent) {
                Box(
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.Pause, null, tint = AppleRed, modifier = Modifier.size(22.dp))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, color = if (isCurrent) AppleRed else primaryText, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${song.artist} • ${song.album}", color = secondaryText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onMore) {
            Icon(Icons.Rounded.MoreHoriz, "Options", tint = secondaryText, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun PermissionScreen(onGrant: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier.size(88.dp).clip(RoundedCornerShape(22.dp)).background(Brush.linearGradient(listOf(AppleRed, Color(0xFFB51B32)))),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Rounded.MusicNote, null, tint = Color.White, modifier = Modifier.size(44.dp)) }
            Spacer(Modifier.height(24.dp))
            Text("Minimal Music", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text("Allow access to your audio files to browse and play your offline music library.", color = Color(0xFF8E8E93), fontSize = 15.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(28.dp))
            Button(
                onClick = onGrant,
                colors = ButtonDefaults.buttonColors(containerColor = AppleRed),
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 14.dp)
            ) { Text("Allow Music Access", fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
        }
    }
}

@Composable
fun AlbumArtwork(
    song: Song,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 8,
    onArtLoaded: ((ArtData?) -> Unit)? = null
) {
    val context = LocalContext.current
    var artData by remember(song.id) { mutableStateOf<ArtData?>(null) }

    LaunchedEffect(song.id) {
        val loaded = AlbumArtCache.load(context, song)
        artData = loaded
        onArtLoaded?.invoke(loaded)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2C2C2E), Color(0xFF1C1C1E)))),
        contentAlignment = Alignment.Center
    ) {
        val bitmap = artData?.bitmap
        if (bitmap != null) {
            Image(bitmap, song.album, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Rounded.MusicNote, null, tint = Color(0xFF636366), modifier = Modifier.fillMaxSize(0.42f))
        }
    }
}
