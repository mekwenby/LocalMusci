package com.mek.carmusic

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.Manifest
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.net.Uri
import android.provider.Settings
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.Locale
import androidx.media3.common.util.UnstableApi

@UnstableApi
class MainActivity : Activity() {
    private val repository get() = (application as MusicApplication).repository
    private lateinit var playback: PlaybackClient
    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var library = LibrarySnapshot()
    private var favoriteTracks = emptyList<Track>()
    private var favoriteRefresh = 0
    private var state = PlaybackState()
    private var theme = MusicTheme.MINIMAL
    internal val selectedPerformanceMode get() = VisualClock.policy.mode
    private var page = 0
    private var category = 0
    private var query = ""
    private var songSort = SongSortSettings()
    private var selectedPlaylist = -1L
    private var groupKey: String? = null
    private var groupCategory = 0
    private var replacementSource: Long? = null
    private var localReplacementSource: Long? = null
    private var localPicker: LocalDirectoryPicker? = null
    private var webdavUi: WebDavUi? = null
    private var webdavDestinationCallback: ((WebDavDestination?) -> Unit)? = null
    private var pendingStorageAction: (() -> Unit)? = null
    private var webDavStorageGrantPending = false
    private var pendingNotificationAction: (() -> Unit)? = null
    private var lyricMatchDialog: LyricMatchDialog? = null
    private var scale = 1f
    private var buttonStyle = "AUTO"
    private var hideControlsMs = 0L
    private var immersiveHost: ImmersivePlayer? = null

    private fun readInterfaceSettings() {
        val ui = getSharedPreferences("music_ui", MODE_PRIVATE)
        val metrics = resources.displayMetrics
        scale = (metrics.widthPixels / metrics.density / 600f).coerceIn(.82f, 2.4f) *
            ui.getInt("ui_scale_percent", 100).coerceIn(90, 110) / 100f
        buttonStyle = ui.getString("ui_button_style", "AUTO") ?: "AUTO"
        hideControlsMs = ui.getInt("immersive_seconds", 0).coerceIn(0, 30) * 1000L
    }

    private fun applyInterfaceSettings() {
        readInterfaceSettings()
        buildShell()
    }

    private lateinit var root: LinearLayout
    private lateinit var pageHost: FrameLayout
    private lateinit var miniHost: FrameLayout
    private lateinit var navHost: LinearLayout
    private var record: RecordView? = null
    private var preservedAngle = 0f
    private var coverRecord: RecordView? = null
    private var cassette: CassetteView? = null
    private var coverCassette: CassetteView? = null
    private var preservedCassetteAngle = 0f
    private var cassetteTrackId: Long? = null
    private var albumCover: CoverView? = null
    private var flatArtwork: FlatArtworkView? = null
    private var futureArt: FutureArtworkView? = null
    private var orbitalMode = OrbitalMode.MOON
    private var trailColor = TrailColor.GREEN
    private val playerAccent: Int get() = if (theme == MusicTheme.TRAILS) trailColor.accent else theme.playerAccent
    private val appleBackdrop = AppleMusicBackdrop()
    private var backdropCoverPath: String? = null
    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var playerArtistView: TextView? = null
    private var playerAlbumView: TextView? = null
    private var playerCreditSeparator: TextView? = null
    private var pauseIcon: IconView? = null
    private var favoriteIcon: IconView? = null
    private var modeIcon: IconView? = null
    private var seek: SeekBar? = null
    private var elapsedView: TextView? = null
    private var durationView: TextView? = null
    private var miniTitle: TextView? = null
    private var miniArtist: TextView? = null
    private var miniCover: CoverView? = null
    private var miniPause: IconView? = null
    private var miniProgress: ProgressBar? = null
    private var miniTime: TextView? = null
    private var lyricViews = emptyList<TextView>()
    private var lyrics = Lyrics()
    private var lyricsKey: LyricKey? = null
    private var lyricsRequest: CompletableFuture<Lyrics>? = null
    private var lyricPosition = Int.MIN_VALUE
    private var fullscreenLyrics = false
    private var ledStage: LedStageView? = null
    private var ledPalette: LedPalette? = null
    private var spectrumStyle = SpectrumStyle.SPRING
    private var songSpectrumLabel: TextView? = null
    private var lyricMode = LyricMode.SCROLL
    internal var selectedLyricAppearance = LyricAppearance()
        private set
    private var fullscreenLyricsView: FullscreenLyricsView? = null
    private var fullscreenCover: CoverView? = null
    private var lyricsLoading = false
    private var lyricsSettings = LyricsSettings()
    private var lyricsDialog: AlertDialog? = null
    private var refreshLyricsDialog: (() -> Unit)? = null
    private lateinit var updates: UpdateManager
    private var updateDialog: AlertDialog? = null
    private var updateDialogStatus: TextView? = null
    private var updateDialogProgress: ProgressBar? = null
    private var pendingUpdateFile: File? = null
    private val updateCheckIntervalMs = 24L * 60 * 60 * 1000
    private var draggingSeek = false
    private var libraryAdapter: LibraryAdapter? = null
    private var libraryCount: TextView? = null
    private var librarySummary: TextView? = null
    private var libraryHeading: TextView? = null
    private var librarySortIcon: IconView? = null
    private var libraryEmpty: View? = null
    private var errorShown: String? = null
    private var started = false
    private var renderedPage = -1
    private var activeList: ListView? = null
    private val scrollPositions = IntArray(4)
    private val scrollOffsets = IntArray(4)
    // Read-only observations for device tests; all actions still go through the real view callbacks.
    internal val displayedPage: Int get() = page
    internal val selectedTheme: MusicTheme get() = theme
    internal val searchQuery: String get() = query
    internal val selectedCategory: Int get() = category
    internal val selectedPlaylistId: Long get() = selectedPlaylist
    internal val playbackState: PlaybackState get() = state
    internal val fullscreenLyricsVisible: Boolean get() = page == 3 && fullscreenLyrics
    internal val ledStageVisible: Boolean get() = page == 3 && fullscreenLyrics && ledStage != null
    internal val ledSpectrumLevel: Float get() = ledStage?.spectrumLevel ?: 0f
    internal val ledSpectrumHasSignal: Boolean get() = ledStage?.hasSignal == true
    internal val ledSpectrumSampleCount: Long get() = SpectrumAudioTap.sampleCount
    internal val selectedSpectrumStyle: SpectrumStyle get() = spectrumStyle
    internal val selectedLyricMode: LyricMode get() = lyricMode
    internal val ledStageStyle: SpectrumStyle? get() = ledStage?.spectrumStyle
    internal val ledStageAccent: Int? get() = ledPalette?.accent
    internal val visibleLyricLines: List<String> get() = fullscreenLyricsView?.visibleLyricLines.orEmpty()
    internal val karaokeProgress: Float get() = fullscreenLyricsView?.karaokeProgress ?: 0f
    internal val selectedSongSort: SongSortSettings get() = songSort
    internal val displayedTrackIds: List<Long> get() = libraryAdapter?.displayedTracks?.map { it.id }.orEmpty()
    private val repositoryListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) {
            library = repository.snapshot()
            refreshFavorites()
            if (page == 0) { updateLibrary(); libraryAdapter?.notifyDataSetChanged() }
            else if (page != 3) renderPage()
            updatePlayback(state)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readInterfaceSettings()
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        songSort = SongSortSettings.fromPersisted(prefs.getString("library_sort", null),
            if (prefs.contains("library_sort_ascending")) prefs.getBoolean("library_sort_ascending", true) else null)
        lyricsSettings = LyricsSettings(fontSizePercent = prefs.getInt("lyrics_font_percent", 100)).normalized()
        theme = MusicTheme.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: MusicTheme.MINIMAL
        VisualClock.policy.mode = PerformanceMode.fromPersisted(prefs.getString(PerformanceMode.KEY, null))
        orbitalMode = OrbitalMode.entries.firstOrNull { it.name == prefs.getString("orbital_mode", null) } ?: OrbitalMode.MOON
        trailColor = TrailColor.entries.firstOrNull { it.name == prefs.getString("trail_color", null) } ?: TrailColor.GREEN
        spectrumStyle = selectedSpectrum()
        // Only new installs start in two-line mode. Preserve the implied default of older installs.
        lyricMode = if (prefs.all.isEmpty()) LyricMode.DUAL
            else LyricMode.fromPersisted(prefs.getString("lyric_mode", null))
        if (!prefs.contains("lyric_mode")) prefs.edit().putString("lyric_mode", lyricMode.name).apply()
        selectedLyricAppearance = LyricAppearance.read(prefs)
        page = (savedInstanceState?.getInt("page") ?: prefs.getInt("page", 0)).coerceIn(0, 3)
        category = (savedInstanceState?.getInt("category") ?: 0).coerceIn(0, 2)
        query = savedInstanceState?.getString("query") ?: ""
        selectedPlaylist = savedInstanceState?.getLong("playlist") ?: -1L
        groupKey = savedInstanceState?.getString("group")
        groupCategory = savedInstanceState?.getInt("groupCategory") ?: 0
        preservedAngle = savedInstanceState?.getFloat("recordAngle") ?: 0f
        preservedCassetteAngle = savedInstanceState?.getFloat("cassetteAngle") ?: 0f
        cassetteTrackId = savedInstanceState?.getLong("cassetteTrackId", -1L)?.takeIf { it >= 0L }
        fullscreenLyrics = savedInstanceState?.getBoolean("fullscreenLyrics") ?: false
        replacementSource = savedInstanceState?.getLong("replacement", -1L)?.takeIf { it >= 0 }
        localReplacementSource = savedInstanceState?.getLong("localReplacement", -1L)?.takeIf { it >= 0 }
        webDavStorageGrantPending = savedInstanceState?.getBoolean("webDavStorageGrantPending") ?: false
        library = repository.snapshot()
        refreshFavorites()
        playback = PlaybackClient(this)
        playback.onChanged = { updatePlayback(it) }
        updates = UpdateManager(applicationContext)
        window.setDecorFitsSystemWindows(false)
        buildShell()
        if (intent?.getBooleanExtra(EXTRA_OPEN_WEBDAV_DOWNLOADS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_WEBDAV_DOWNLOADS)
            window.decorView.post { if (!isDestroyed) openWebDav(showDownloads = true) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_WEBDAV_DOWNLOADS, false)) {
            intent.removeExtra(EXTRA_OPEN_WEBDAV_DOWNLOADS)
            openWebDav(showDownloads = true)
        }
    }

    override fun onResume() {
        super.onResume()
        configureSystemBars()
        retryPendingUpdateInstall()
    }

    override fun onStart() {
        super.onStart(); started = true
        VisualClock.resume(this)
        repository.addListener(repositoryListener)
        library = repository.snapshot(); refreshFavorites(); renderPage(); playback.connect()
        work.execute { repository.refreshSourceAvailability() }
        maybeCheckUpdateOnStart()
        record?.pageVisible = page == 3 && !fullscreenLyrics
        cassette?.pageVisible = page == 3 && !fullscreenLyrics
    }

    override fun onStop() {
        VisualClock.pause(this)
        started = false; record?.pageVisible = false; cassette?.pageVisible = false; ledStage?.active = false
        repository.removeListener(repositoryListener); playback.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        updateDialog?.dismiss(); updateDialog = null; updateDialogStatus = null; updateDialogProgress = null
        updates.close()
        lyricsRequest?.cancel(false)
        lyricsRequest = null
        lyricsDialog?.dismiss(); localPicker?.dismiss(); lyricMatchDialog?.dismiss(); lyricMatchDialog = null
        work.shutdown(); super.onDestroy()
    }

    // Aggregate counters for local Android diagnostics. No sampler, log, or playback metadata.
    override fun dump(prefix: String, fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        super.dump(prefix, fd, writer, args)
        val stage = ledStage ?: return
        writer.println("${prefix}PlayerVisuals mode=$selectedPerformanceMode " +
            "uptime=${android.os.SystemClock.uptimeMillis()} frames=${stage.renderedFrames} " +
            "requests=${stage.analysisRequests} thermal=${VisualClock.policy.thermalStatus}")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page); outState.putInt("category", category); outState.putString("query", query)
        outState.putLong("playlist", selectedPlaylist); outState.putString("group", groupKey)
        outState.putInt("groupCategory", groupCategory); outState.putLong("replacement", replacementSource ?: -1L)
        outState.putLong("localReplacement", localReplacementSource ?: -1L)
        outState.putBoolean("webDavStorageGrantPending", webDavStorageGrantPending)
        outState.putFloat("recordAngle", record?.recordAngle ?: preservedAngle)
        outState.putFloat("cassetteAngle", cassette?.reelAngle ?: preservedCassetteAngle)
        outState.putLong("cassetteTrackId", cassetteTrackId ?: -1L)
        outState.putBoolean("fullscreenLyrics", fullscreenLyrics)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Native Activity back navigation")
    override fun onBackPressed() {
        if (page == 3 && fullscreenLyrics) showFullscreenLyrics(false)
        else if (page == 0 && groupKey != null) { groupKey = null; renderPage() }
        else if (page != 0) switchPage(0)
        else super.onBackPressed()
    }

    private fun dp(value: Float) = (value * scale * resources.displayMetrics.density).toInt()
    private fun dp(value: Int) = dp(value.toFloat())
    private fun text(value: String, size: Float = 18f, color: Int = theme.text, bold: Boolean = false) = TextView(this).apply {
        this.text = value; textSize = size * scale; setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        includeFontPadding = false
    }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun horizontal() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(height)) }
    private fun card(selected: Boolean = false) = theme.card(dp(theme.cardRadiusDp).toFloat(), selected)
    private fun ripple(view: View) { view.isClickable = true; view.isFocusable = true; view.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(blend(theme.panel, theme.accent, if (theme.flatChrome) .18f else .3f)), null, GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(theme.cardRadiusDp).toFloat() }) }
    private fun iconButton(icon: String, description: String, size: Int = 50, tint: Int = theme.text, action: () -> Unit) = IconView(this, icon, tint).apply {
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)); contentDescription = description; tag = description
        ripple(this); setOnClickListener { action() }
    }
    private fun button(label: String, primary: Boolean = false, icon: String? = null, player: Boolean = false,
                       colorOverride: Int? = null, backgroundOverride: Drawable? = null,
                       minHeight: Int = 45, action: () -> Unit): LinearLayout = horizontal().apply {
        gravity = Gravity.CENTER; minimumHeight = dp(minHeight); setPadding(dp(13), dp(5), dp(13), dp(5))
        val controlRadius = dp(if (theme.flatChrome) 14 else 13).toFloat()
        background = backgroundOverride ?: when {
            primary -> GradientDrawable().apply { setColor(theme.accent); cornerRadius = controlRadius }
            buttonStyle == "MINIMAL" -> null
            buttonStyle == "FILLED" -> GradientDrawable().apply {
                setColor(blend(theme.panel, theme.accent, .17f))
                cornerRadius = controlRadius
            }
            player -> theme.playerCard(controlRadius)
            else -> theme.control(controlRadius)
        }
        contentDescription = label; tag = label; ripple(this)
        val color = colorOverride ?: if (primary) theme.accentText else if (player) theme.playerText else theme.text
        if (icon != null) addView(IconView(this@MainActivity, icon, color), LinearLayout.LayoutParams(dp(28), dp(28)))
        addView(text(label, 16f, color, primary).apply { setPadding(if (icon != null) dp(4) else 0, 0, 0, 0); gravity = Gravity.CENTER })
        setOnClickListener { action() }
    }
    private fun ledCard(palette: LedPalette, radiusDp: Int = 13) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat(); setColor(palette.card); setStroke(1, palette.outline)
    }
    private fun titleRow(title: String, trailing: View? = null): LinearLayout = horizontal().apply {
        val headings = vertical()
        headings.addView(text(title, 27f, bold = true))
        addView(headings, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) addView(trailing)
    }
    private fun contentPage(): LinearLayout = vertical().apply {
        setPadding(dp(28), dp(16), dp(28), dp(8))
    }
    private fun buildShell() {
        record?.let { preservedAngle = it.recordAngle }
        record?.pageVisible = false
        cassette?.let { preservedCassetteAngle = it.reelAngle; it.pageVisible = false }
        root = vertical().apply { background = theme.backdrop() }
        pageHost = FrameLayout(this)
        miniHost = FrameLayout(this).apply { setPadding(dp(14), 0, dp(14), dp(6)) }
        navHost = horizontal().apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = when (theme) {
                MusicTheme.TRAILS -> theme.card(dp(34).toFloat())
                MusicTheme.CITY, MusicTheme.ORBITAL -> theme.card(0f)
                else -> theme.card(dp(if (theme.flatChrome) 20 else 15).toFloat())
            }
        }
        root.addView(pageHost, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(miniHost, LinearLayout.LayoutParams(-1, -2))
        root.addView(navHost, LinearLayout.LayoutParams(-1, dp(76)).apply {
            if (theme == MusicTheme.TRAILS) setMargins(dp(16), 0, dp(16), dp(8))
        })
        root.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.displayCutout())
            // Edge-to-edge artwork may extend behind the cutout while controls stay below it.
            val fullSky = ledStage?.spectrumStyle?.edgeToEdge == true
            val headerInset = if (!fullSky && theme.artworkBehindHeader) safe.top else 0
            view.setPadding(safe.left, if (fullSky) 0 else safe.top - headerInset, safe.right, safe.bottom)
            pageHost.setPadding(0, headerInset, 0, 0)
            pageHost.clipToPadding = headerInset == 0
            insets
        }
        setContentView(root)
        configureSystemBars()
        renderPage()
    }
    private fun configureSystemBars() {
        // PhoneWindow.getInsetsController dereferences its decor on Android 11/12.
        // Request the decor first, then configure only after the content window exists.
        val decor = window.decorView
        decor.post {
            if (!isDestroyed && !isFinishing) {
                val applePlayer = theme == MusicTheme.APPLE_MUSIC && page == 3
                val ledPlayer = page == 3 && fullscreenLyrics
                val darkPlayer = applePlayer || ledPlayer
                window.statusBarColor = if (darkPlayer || (theme.artworkBehindHeader && page == 3)) Color.TRANSPARENT else theme.background
                window.navigationBarColor = if (darkPlayer) Color.TRANSPARENT else theme.background
                window.insetsController?.apply {
                    hide(WindowInsets.Type.systemBars())
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    val appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    setSystemBarsAppearance(if (theme.light && !darkPlayer) appearance else 0, appearance)
                }
            }
        }
    }
    private fun switchPage(next: Int) {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        if (next != 3) fullscreenLyrics = false
        page = next; getSharedPreferences("music_ui", MODE_PRIVATE).edit().putInt("page", next).apply()
        renderPage()
    }
    private fun openLibraryGroup(groupCategory: Int, key: String?) {
        if (key.isNullOrBlank()) return
        query = ""
        category = groupCategory
        this.groupCategory = groupCategory
        groupKey = key
        scrollPositions[0] = 0
        scrollOffsets[0] = 0
        switchPage(0)
    }
    private fun renderPage() {
        if (renderedPage in 0..3) activeList?.let {
            scrollPositions[renderedPage] = it.firstVisiblePosition
            scrollOffsets[renderedPage] = it.getChildAt(0)?.top ?: 0
        }
        activeList = null; renderedPage = page
        record?.let { preservedAngle = it.recordAngle }
        cassette?.let { preservedCassetteAngle = it.reelAngle; it.pageVisible = false }
        record?.pageVisible = false; record = null; coverRecord = null; titleView = null; artistView = null
        cassette = null
        playerArtistView = null; playerAlbumView = null; playerCreditSeparator = null
        pauseIcon = null; favoriteIcon = null
        modeIcon = null; seek = null; elapsedView = null; durationView = null; lyricViews = emptyList()
        draggingSeek = false; immersiveHost = null; futureArt = null
        songSpectrumLabel = null
        fullscreenLyricsView = null; fullscreenCover = null; albumCover = null; flatArtwork = null; ledStage = null; ledPalette = null
        libraryAdapter = null; libraryCount = null; librarySummary = null; libraryHeading = null; librarySortIcon = null; libraryEmpty = null
        miniTitle = null; miniArtist = null; miniCover = null; miniPause = null; miniProgress = null; miniTime = null
        pageHost.removeAllViews(); miniHost.removeAllViews(); navHost.removeAllViews()
        root.background = when {
            page == 3 && fullscreenLyrics -> GradientDrawable().apply {
                setColor(if (theme == MusicTheme.APPLE_MUSIC) Color.BLACK else theme.background)
            }
            theme == MusicTheme.APPLE_MUSIC && page == 3 -> appleBackdrop
            else -> theme.backdrop()
        }
        when (page) { 0 -> buildLibrary(); 1 -> buildPlaylists(); 2 -> buildSources(); else -> buildPlayer() }
        if (page != 3) buildMiniPlayer()
        miniHost.visibility = if (page == 3) View.GONE else View.VISIBLE
        navHost.visibility = if (page == 3 && (fullscreenLyrics || theme == MusicTheme.APPLE_MUSIC)) View.GONE else View.VISIBLE
        val labels = listOf("音乐库", "歌单", "来源", "播放")
        val icons = listOf("music", "playlist", "usb", "player")
        labels.forEachIndexed { index, label ->
            val activeInk = if (theme == MusicTheme.TRAILS) trailColor.accent else theme.accent
            val color = if (index == page) activeInk else theme.muted
            val tab = FrameLayout(this).apply {
                contentDescription = label
                tag = "nav_$index"
                isSelected = index == page
                val pill = vertical().apply {
                    gravity = Gravity.CENTER
                    if (index == page) background = when (theme) {
                        MusicTheme.CITY -> CutPanel(0xff291625.toInt(), withAlpha(activeInk, 110))
                        else -> GradientDrawable().apply {
                            setColor(blend(theme.panel, activeInk, if (theme.light) .12f else .16f))
                            if (theme == MusicTheme.ORBITAL) setStroke(dp(1), withAlpha(activeInk, 88))
                            cornerRadius = dp(when (theme) {
                                MusicTheme.TRAILS -> 36
                                MusicTheme.ORBITAL -> 7
                                else -> theme.navPillRadiusDp
                            }).toFloat()
                        }
                    }
                    addView(IconView(this@MainActivity, icons[index], color).apply { filled = index == page },
                        LinearLayout.LayoutParams(dp(41), dp(41)))
                    addView(text(label, 14f, color, index == page).apply { gravity = Gravity.CENTER })
                }
                addView(pill, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER).apply {
                    leftMargin = dp(14); rightMargin = dp(14)
                })
                ripple(this)
                setOnClickListener { switchPage(index) }
            }
            navHost.addView(tab, LinearLayout.LayoutParams(0, -1, 1f))
        }
        updatePlayback(state)
        root.requestApplyInsets()
        configureSystemBars()
    }

    private fun buildLibrary() {
        val body = contentPage(); pageHost.addView(body)
        librarySummary = text("${library.tracks.size} 首歌曲 · ${library.sources.size} 个来源", 13f, theme.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        body.addView(titleRow("音乐库", librarySummary))
        body.addView(space(10))
        val searchBar = horizontal().apply {
            background = card()
            setPadding(dp(4), 0, dp(3), 0)
        }
        val searchIcon = IconView(this, "search", theme.muted)
        searchBar.addView(searchIcon, LinearLayout.LayoutParams(dp(48), dp(48)))
        val input = EditText(this).apply {
            setText(query); setSelection(query.length); setSingleLine(true)
            textSize = 18f * scale; setTextColor(theme.text); setHintTextColor(theme.muted)
            hint = "搜索歌曲、歌手或专辑"; background = null; setPadding(0, 0, dp(4), 0)
            gravity = Gravity.CENTER_VERTICAL; contentDescription = "音乐搜索"; tag = "music_search"
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnFocusChangeListener { _, focused ->
                searchBar.background = card(focused)
                searchIcon.tint = if (focused) theme.accent else theme.muted
            }
        }
        searchIcon.setOnClickListener {
            input.requestFocus()
            getSystemService(InputMethodManager::class.java).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
        searchIcon.contentDescription = "搜索"
        searchBar.addView(input, LinearLayout.LayoutParams(0, -1, 1f))
        val clearSearch = iconButton("close", "清空搜索", 52, theme.muted) { input.setText("") }
        clearSearch.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        searchBar.addView(clearSearch)
        body.addView(searchBar, LinearLayout.LayoutParams(-1, dp(56)))
        body.addView(space(10))
        val categories = horizontal().apply {
            background = card()
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val icons = listOf("music", "person", "album")
        listOf("歌曲", "歌手", "专辑").forEachIndexed { index, label ->
            val selected = index == category
            val tab = button(label, selected, icons[index], minHeight = 50) {
                input.clearFocus()
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
                category = index
                groupKey = null
                activeList = null
                scrollPositions[0] = 0
                scrollOffsets[0] = 0
                renderPage()
            }.apply {
                isSelected = selected
                if (!selected) background = null
            }
            categories.addView(tab, LinearLayout.LayoutParams(0, dp(50), 1f))
        }
        body.addView(categories)
        val heading = horizontal().apply { minimumHeight = dp(68) }
        val back = iconButton("back", "返回分类", 52) { groupKey = null; renderPage() }
        heading.addView(back)
        libraryHeading = text("", 20f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        heading.addView(libraryHeading, LinearLayout.LayoutParams(0, -2, 1f))
        libraryCount = text("", 14f, theme.muted)
        heading.addView(libraryCount)
        librarySortIcon = iconButton("sort", "歌曲排序", 52, theme.muted) { songSortDialog() }
        heading.addView(librarySortIcon, LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(6) })
        val playAll = button("播放全部", true, "play", minHeight = 50) {
            libraryAdapter?.displayedTracks?.let { play(it) }
        }
        heading.addView(playAll)
        body.addView(heading)
        val host = FrameLayout(this)
        val list = songList()
        libraryAdapter = LibraryAdapter(back, playAll)
        list.adapter = libraryAdapter
        activeList = list
        host.addView(list, FrameLayout.LayoutParams(-1, -1))
        libraryEmpty = emptyPanel("还没有音乐", "添加内置存储或 U盘中的音乐文件夹\n音乐留在原目录，只建立本地索引", "添加目录") { chooseDirectory() }
        host.addView(libraryEmpty)
        body.addView(host, LinearLayout.LayoutParams(-1, 0, 1f))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString().orEmpty(); groupKey = null; updateLibrary()
                clearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if ((libraryAdapter?.count ?: 0) > 0) list.setSelection(0)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        input.setOnEditorActionListener { _, _, _ -> (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0); input.clearFocus(); true }
        updateLibrary()
        restoreScroll(list, 0)
    }

    private data class LibraryEntry(val track: Track? = null, val name: String = "", val tracks: List<Track> = emptyList())
    private inner class LibraryAdapter(val back: View, val playAll: View) : BaseAdapter() {
        var entries = emptyList<LibraryEntry>()
        var displayedTracks = emptyList<Track>()
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = entries.getOrNull(position)?.track?.id ?: position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (entries[position].track != null) 0 else 1
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val entry = entries[position]
            entry.track?.let { return trackRow(it, displayedTracks, convertView = convertView) }
            return (convertView as? LibraryGroupRow ?: LibraryGroupRow()).apply { bind(entry) }
        }
    }
    private fun updateLibrary() {
        val adapter = libraryAdapter ?: return
        val needle = query.trim().lowercase(Locale.ROOT)
        var tracks = if (needle.isEmpty()) library.tracks else library.tracks.filter {
            it.title.contains(needle, true) || it.artist.contains(needle, true) ||
                it.album.contains(needle, true) || it.fileName.contains(needle, true)
        }
        groupKey?.let { key -> tracks = tracks.filter { if (groupCategory == 1) it.artist == key else it.album == key } }
        tracks = songSort.sorted(tracks)
        adapter.displayedTracks = tracks
        librarySortIcon?.apply {
            visibility = if (category == 0 || groupKey != null) View.VISIBLE else View.GONE
            contentDescription = "歌曲排序：${songSort.sort.label}，${if (songSort.ascending) "升序" else "降序"}"
            tint = if (songSort == SongSortSettings()) theme.muted else theme.accent
        }
        librarySummary?.text = "${library.tracks.size} 首歌曲 · ${library.sources.size} 个来源"
        libraryHeading?.text = groupKey ?: if (query.isBlank()) "全部${listOf("歌曲", "歌手", "专辑")[category]}" else "搜索结果"
        adapter.entries = if (category == 0 || groupKey != null) tracks.map { LibraryEntry(track = it) }
        else tracks.groupBy { if (category == 1) it.artist else it.album }.map { (name, items) -> LibraryEntry(name = name, tracks = items) }.sortedBy { it.name }
        val songs = category == 0 || groupKey != null
        adapter.back.visibility = if (groupKey != null) View.VISIBLE else View.GONE
        adapter.playAll.visibility = if (songs && tracks.isNotEmpty()) View.VISIBLE else View.GONE
        libraryCount?.text = "${adapter.entries.size} " + when {
            songs -> "首"
            category == 1 -> "位歌手"
            else -> "张专辑"
        }
        libraryEmpty?.visibility = if (adapter.entries.isEmpty()) View.VISIBLE else View.GONE
        if (adapter.entries.isEmpty()) {
            (libraryEmpty as? LinearLayout)?.let { panel ->
                panel.removeAllViews(); panel.gravity = Gravity.CENTER
                if (library.tracks.isEmpty()) {
                    panel.addView(IconView(this, "music", theme.accent), LinearLayout.LayoutParams(dp(52), dp(52)))
                    panel.addView(text("还没有音乐", 23f, bold = true).apply { gravity = Gravity.CENTER })
                    panel.addView(text("添加内置存储或 U盘中的音乐文件夹\n音乐留在原目录，只建立本地索引", 15f, theme.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(14)); setLineSpacing(dp(6).toFloat(), 1f) })
                    panel.addView(button("添加目录", true, "plus") { chooseDirectory() }, LinearLayout.LayoutParams(-1, dp(48)))
                } else {
                    panel.addView(IconView(this, "search", theme.muted), LinearLayout.LayoutParams(dp(78), dp(78)))
                    panel.addView(text("没有找到匹配结果", 21f, bold = true)); panel.addView(text("试试其他歌名、歌手或专辑", 15f, theme.muted).apply { setPadding(0, dp(12), 0, 0) })
                }
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun songSortDialog() {
        val options = SongSort.entries
        showDialog(dialogBuilder("歌曲排序")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(songSort.sort)) { dialog, which ->
                applySongSort(songSort.selectedSort(options[which]))
                dialog.dismiss()
            }
            .setNeutralButton(if (songSort.ascending) "改为降序" else "改为升序") { _, _ ->
                applySongSort(songSort.copy(ascending = !songSort.ascending))
            }
            .setNegativeButton("取消", null))
    }

    private fun applySongSort(value: SongSortSettings) {
        songSort = value
        getSharedPreferences("music_ui", MODE_PRIVATE).edit()
            .putString("library_sort", value.sort.name).putBoolean("library_sort_ascending", value.ascending).apply()
        scrollPositions[0] = 0; scrollOffsets[0] = 0
        updateLibrary()
        activeList?.setSelection(0)
    }

    private fun emptyPanel(title: String, subtitle: String, action: String? = null, block: () -> Unit = {}): LinearLayout = vertical().apply {
        gravity = Gravity.CENTER; setPadding(dp(16), dp(16), dp(16), dp(16)); layoutParams = FrameLayout.LayoutParams(-1, -1)
        addView(IconView(this@MainActivity, "music", theme.accent), LinearLayout.LayoutParams(dp(52), dp(52)))
        addView(text(title, 23f, bold = true).apply { gravity = Gravity.CENTER })
        addView(text(subtitle, 15f, theme.muted).apply { gravity = Gravity.CENTER; setLineSpacing(dp(6).toFloat(), 1f); setPadding(0, dp(8), 0, dp(14)) })
        if (action != null) addView(button(action, true, "plus", action = block), LinearLayout.LayoutParams(-1, dp(48)))
    }

    private fun songList() = ListView(this).apply {
        divider = null
        dividerHeight = dp(5)
        setSelector(android.R.color.transparent)
        cacheColorHint = Color.TRANSPARENT
        isVerticalScrollBarEnabled = false
        setRecyclerListener { (it as? TrackRow)?.releaseMeter() }
    }

    private open inner class LibraryRow : LinearLayout(this@MainActivity) {
        val art = CoverView(this@MainActivity, theme)
        val name = text("", 18f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val subtitle = text("", 13f, theme.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(74)
            background = card()
            setPadding(dp(10), dp(8), dp(4), dp(8))
            addView(art, LayoutParams(dp(56), dp(56)))
            addView(vertical().apply {
                setPadding(dp(13), 0, dp(9), 0)
                addView(name)
                addView(subtitle)
            }, LayoutParams(0, -2, 1f))
            ripple(this)
        }
    }

    private inner class LibraryGroupRow : LibraryRow() {
        private val portrait = text("", 22f, theme.accent, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blend(theme.panel, theme.accent, .14f)) }
        }
        init {
            if (category == 1) {
                art.visibility = GONE
                addView(portrait, 0, LayoutParams(dp(56), dp(56)))
            }
            addView(IconView(this@MainActivity, "chevron-right", theme.muted), LayoutParams(dp(42), dp(42)))
            setOnClickListener {
                groupKey = name.text.toString()
                groupCategory = category
                activeList = null
                scrollPositions[0] = 0
                scrollOffsets[0] = 0
                renderPage()
            }
        }

        fun bind(entry: LibraryEntry) {
            tag = "group_${category}_${entry.name}"
            name.text = entry.name
            val count = "${entry.tracks.size} 首歌曲"
            if (category == 1) {
                portrait.text = if (entry.name.isBlank()) "♪" else entry.name.substring(0, Character.charCount(entry.name.codePointAt(0))).uppercase(Locale.ROOT)
                subtitle.text = "$count · ${entry.tracks.distinctBy { it.album }.size} 张专辑"
            } else {
                art.setCover(entry.tracks.firstNotNullOfOrNull { it.coverPath })
                val artist = entry.tracks.first().artist
                subtitle.text = "$count · " + if (entry.tracks.all { it.artist == artist }) artist else "多位歌手"
            }
        }
    }

    private inner class TrackRow : LibraryRow() {
        private lateinit var track: Track
        private var queue = emptyList<Track>()
        private var playlistId: Long? = null
        private val duration = text("", 13f, theme.muted)
        private val meter = TrackMeter(this@MainActivity, theme.accent)
        private val more = iconButton("more", "歌曲操作", 52, theme.muted) { trackMenu(track, playlistId) }
        private var highlighted = false

        init {
            addView(meter, LayoutParams(dp(24), dp(27)).apply { rightMargin = dp(10) })
            addView(duration)
            addView(more)
            setOnClickListener { play(queue, track.id) }
        }

        fun bind(item: Track, items: List<Track>, owner: Long?) {
            if (!::track.isInitialized || track.coverPath != item.coverPath) art.setCover(item.coverPath)
            track = item
            queue = items
            playlistId = owner
            tag = "track_${item.id}"
            more.tag = "${item.title}的操作"
            more.contentDescription = more.tag.toString()
            name.text = item.title
            subtitle.text = (if (item.available) "" else "来源未连接 · ") + "${item.artist} · ${item.album}"
            subtitle.setTextColor(if (item.available) theme.muted else theme.accent)
            duration.text = formatTime(item.durationMs)
            alpha = if (item.available) 1f else .65f
            updatePlaybackMarker()
        }

        fun releaseMeter() = meter.bind(false, false)

        fun updatePlaybackMarker() {
            val selected = state.track?.id == track.id
            if (highlighted != selected) {
                highlighted = selected
                background = card(selected)
                name.setTextColor(if (selected) theme.accent else theme.text)
            }
            val status = when {
                !track.available -> "，来源不可用"
                selected && state.isPlaying -> "，正在播放"
                selected -> "，已暂停"
                else -> ""
            }
            contentDescription = "${track.title}，${track.artist}$status"
            meter.bind(selected && track.available, state.isPlaying)
        }
    }

    private fun trackRow(track: Track, queue: List<Track>, playlistId: Long? = null, convertView: View?): View =
        (convertView as? TrackRow ?: TrackRow()).also { it.bind(track, queue, playlistId) }

    private fun updateVisibleTrackRows() {
        val list = activeList ?: return
        for (i in 0 until list.childCount) (list.getChildAt(i) as? TrackRow)?.updatePlaybackMarker()
    }
    private fun play(tracks: List<Track>, startId: Long? = null) {
        val selected = startId?.let { id -> tracks.firstOrNull { it.id == id } }
        if (selected != null && !selected.available) { toast("音乐来源未连接，请先连接 U盘或重新授权"); return }
        val available = tracks.filter { it.available }
        if (available.isEmpty()) { toast("没有可播放的歌曲，请检查音乐来源"); return }
        playback.playTracks(available, available.indexOfFirst { it.id == startId }.coerceAtLeast(0))
    }

    private fun buildPlaylists() {
        val body = contentPage(); pageHost.addView(body)
        body.addView(horizontal().apply {
            addView(text("我的歌单", 27f, bold = true))
            addView(text("${library.playlists.size} 个自建", 14f, theme.muted).apply {
                setPadding(dp(12), 0, dp(5), 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("新建歌单", true, "plus", minHeight = 52) { editPlaylistName() })
        })
        body.addView(space(12))
        val strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        val cards = horizontal().apply { gravity = Gravity.TOP }
        val favorites = favoriteTracks
        // Reserve room for actual songs on the 3:4 car display; taller screens can use larger artwork.
        val usableHeight = (root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - root.paddingTop - root.paddingBottom
        val screenUnits = usableHeight / (resources.displayMetrics.density * scale)
        val artSide = (screenUnits - 614f).toInt().coerceIn(84, 142)
        val allPlaylists = listOf(UserPlaylist(-1L, "我的收藏", favorites.size)) + library.playlists
        if (selectedPlaylist != -1L && allPlaylists.none { it.id == selectedPlaylist }) selectedPlaylist = -1L
        var chosen: View? = null
        allPlaylists.forEach { playlist ->
            val tile = vertical().apply {
                tag = "playlist_${playlist.id}"
                isSelected = playlist.id == selectedPlaylist
                if (isSelected) chosen = this
                background = card(isSelected)
                setPadding(dp(9), dp(9), dp(9), dp(4))
                gravity = Gravity.CENTER_HORIZONTAL
                addView(CoverView(this@MainActivity, theme).apply {
                    bindPlaylistArt(playlist)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(artSide), dp(artSide)))
                val line = horizontal().apply {
                    addView(vertical().apply {
                        addView(text(playlist.name, 16f, if (playlist.id == selectedPlaylist) theme.accent else theme.text, true).apply {
                            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                        })
                        addView(text("${playlist.count} 首", 13f, theme.muted).apply { setPadding(0, dp(3), 0, 0) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    if (playlist.id >= 0) addView(iconButton("more", "${playlist.name}的操作", 48, theme.muted) { playlistMenu(playlist) })
                }
                addView(line, LinearLayout.LayoutParams(-1, dp(56)))
                ripple(this)
                setOnClickListener {
                    if (selectedPlaylist != playlist.id) {
                        selectedPlaylist = playlist.id
                        activeList = null
                        scrollPositions[1] = 0
                        scrollOffsets[1] = 0
                        renderPage()
                    }
                }
            }
            cards.addView(tile, LinearLayout.LayoutParams(dp(maxOf(artSide + 18, 152)), -2).apply { rightMargin = dp(12) })
        }
        strip.addView(cards); body.addView(strip)
        chosen?.let { tile -> strip.post {
            if (strip.isAttachedToWindow) strip.scrollTo((tile.left + tile.right - strip.width) / 2, 0)
        } }
        body.addView(space(12))
        val selection = allPlaylists.firstOrNull { it.id == selectedPlaylist } ?: allPlaylists.first()
        val summary = text(playlistSummary(selection, 0L), 13f, theme.muted).apply {
            setPadding(0, dp(4), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        body.addView(horizontal().apply {
            addView(vertical().apply {
                addView(text(selection.name, 22f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                addView(summary)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (selection.id >= 0) addView(iconButton("more", "歌单设置", 52) { playlistMenu(selection) })
        })
        body.addView(space(10))
        val actions = horizontal()
        actions.addView(button("播放全部", true, "play") { loadPlaylistTracks(selection.id) { play(it) } }.apply {
            isEnabled = selection.count > 0
            alpha = if (isEnabled) 1f else .55f
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        if (selection.id >= 0) actions.addView(button("添加歌曲", false, "plus") { choosePlaylistSongs(selection.id) }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(10) })
        body.addView(actions)
        body.addView(space(10))
        val list = songList().apply { tag = "playlist_tracks" }
        activeList = list
        val container = FrameLayout(this)
        container.addView(list)
        val hint = text(if (selection.id == -1L) "点亮歌曲旁的爱心，把喜欢的音乐收进这里" else "歌单还没有歌曲，点击“添加歌曲”开始整理", 15f, theme.muted).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(24), dp(12), dp(24)) }
        container.addView(hint)
        body.addView(container, LinearLayout.LayoutParams(-1, 0, 1f))
        hint.visibility = if (selection.count == 0) View.VISIBLE else View.GONE
        loadPlaylistTracks(selection.id) { tracks ->
            if (page == 1 && selectedPlaylist == selection.id && list.isAttachedToWindow) {
                summary.text = playlistSummary(selection, tracks.sumOf { it.durationMs.coerceAtLeast(0L) })
                list.adapter = object : BaseAdapter() {
                    override fun getCount() = tracks.size
                    override fun getItem(position: Int) = tracks[position]
                    override fun getItemId(position: Int) = tracks[position].id
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup?) = trackRow(tracks[position], tracks, selection.id, convertView)
                }
                restoreScroll(list, 1)
            }
        }
    }
    private fun playlistSummary(playlist: UserPlaylist, durationMs: Long) = buildString {
        append("${playlist.count} 首歌曲")
        if (durationMs > 0L) {
            val hours = durationMs / 3_600_000
            append(" · ")
            if (hours > 0) append("${hours}:")
            append(formatTime(durationMs % 3_600_000))
        }
        if (playlist.updatedAtMs > 0L) {
            val date = java.text.SimpleDateFormat("yyyy.MM.dd", Locale.ROOT).format(java.util.Date(playlist.updatedAtMs))
            append(" · 更新于 $date")
        }
    }

    private fun loadPlaylistTracks(id: Long, callback: (List<Track>) -> Unit) {
        work.execute {
            val tracks = repository.tracksForPlaylist(id)
            main.post { if (!isDestroyed) callback(tracks) }
        }
    }
    private fun refreshFavorites() {
        val request = ++favoriteRefresh
        work.execute {
            val tracks = repository.tracksForPlaylist(-1L)
            main.post {
                if (!isDestroyed && request == favoriteRefresh && favoriteTracks != tracks) {
                    favoriteTracks = tracks
                    if (page == 1) renderPage()
                }
            }
        }
    }

    private fun buildSources() {
        val body = contentPage(); pageHost.addView(body)
        body.addView(titleRow("音乐来源", iconButton("settings", "设置与主题", 51) { settingsDialog() }))
        val usable = library.sources.count { it.available }
        body.addView(text("$usable 个可用来源 · ${library.tracks.count { it.available }} 首可用歌曲", 15f, theme.muted).apply { setPadding(0, dp(9), 0, dp(16)) })
        val actions = horizontal()
        actions.addView(button("添加目录", true, "plus") { chooseDirectory() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.addView(button("全部扫描", false, "refresh") { runOperation { repository.scanAll() } }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(10) })
        body.addView(actions); body.addView(space(16))
        val moreActions = horizontal()
        moreActions.addView(button("浏览本机 / U盘", false, "folder") { openLocalDirectory() }, LinearLayout.LayoutParams(0, dp(46), 1f))
        moreActions.addView(button("添加在线音乐库", false, "cloud") { showRemoteSourceDialog(null) }
            .apply { tag = "source_add_online"; contentDescription = "添加在线音乐库" }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(10) })
        moreActions.addView(button("WebDAV 下载", false, "cloud") { openWebDav(false) }
            .apply { tag = "source_webdav"; contentDescription = "WebDAV 下载" }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(10) })
        body.addView(moreActions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        if (library.sources.isEmpty()) {
            body.addView(emptyPanel("从你的音乐开始", "选择一个或多个音乐文件夹\n支持内置存储和外置 U盘\n\n请选择具体文件夹，例如 Music"), LinearLayout.LayoutParams(-1, 0, 1f))
            return
        }
        val list = ListView(this).apply { divider = null; dividerHeight = dp(12); isVerticalScrollBarEnabled = false; setSelector(android.R.color.transparent); cacheColorHint = Color.TRANSPARENT; clipToPadding = false }
        activeList = list
        list.adapter = object : BaseAdapter() {
            override fun getCount() = library.sources.size
            override fun getItem(position: Int) = library.sources[position]
            override fun getItemId(position: Int) = library.sources[position].id
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?) = sourceCard(library.sources[position])
        }
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        restoreScroll(list, 2)
    }
    private fun sourceCard(source: MusicSource): View =
        if (source.kind == SourceKind.REMOTE) remoteSourceCard(source) else localSourceCard(source)

    private fun remoteSourceCard(source: MusicSource): View = vertical().apply {
        background = card(); setPadding(dp(13), dp(14), dp(13), dp(13))
        contentDescription = "来源：${source.name}，${source.path}"; tag = "online_source_${source.id}"
        val header = horizontal()
        header.addView(IconView(this@MainActivity, "cloud", theme.muted).apply { background = theme.control(dp(11).toFloat()) }, LinearLayout.LayoutParams(dp(55), dp(55)))
        val names = vertical().apply {
            setPadding(dp(13), 0, dp(5), 0)
            addView(text(source.name, 21f, bold = true).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                contentDescription = "在线音乐库名称：${source.name}"; tag = "online_source_name_${source.id}"
            })
            addView(text(source.path, 13f, theme.muted).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(0, dp(6), 0, 0)
                contentDescription = "在线音乐库地址：${source.path}"; tag = "online_source_url_${source.id}"
            })
        }
        header.addView(names, LinearLayout.LayoutParams(0, -2, 1f)); addView(header)
        addView(space(13))
        val statusText = when (source.status) {
            SourceStatus.READY -> "已连接"
            SourceStatus.SCANNING -> "正在刷新${if (source.scanProgress >= 0) " ${source.scanProgress}%" else ""}"
            SourceStatus.OFFLINE -> "无法访问"
            SourceStatus.PERMISSION_REQUIRED, SourceStatus.AUTH_REQUIRED -> "授权失效"
            SourceStatus.ERROR -> "刷新失败"
        }
        val statusColor = if (source.status == SourceStatus.READY || source.status == SourceStatus.SCANNING) theme.accent else theme.muted
        val counts = horizontal().apply {
            addView(text("${source.songCount} 首歌曲", 14f, theme.muted), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(statusText, 14f, statusColor, true).apply {
                tag = "online_source_status_${source.id}"; contentDescription = "状态：$statusText"
            })
        }
        addView(counts)
        if (source.status == SourceStatus.SCANNING) {
            addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = source.scanProgress < 0; max = 100; progress = source.scanProgress.coerceAtLeast(0)
                progressTintList = ColorStateList.valueOf(theme.accent); indeterminateTintList = ColorStateList.valueOf(theme.accent); progressBackgroundTintList = ColorStateList.valueOf(theme.outline)
            }, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(10) })
        }
        val detail = when (source.status) {
            SourceStatus.AUTH_REQUIRED -> "授权失效，请更新令牌"
            SourceStatus.OFFLINE -> "无法连接在线音乐库，已有记录已保留"
            SourceStatus.ERROR -> source.detail.ifBlank { "刷新失败，已有记录已保留" }
            else -> source.detail
        }
        if (detail.isNotBlank() && !(source.status == SourceStatus.READY && detail.startsWith("刷新完成"))) {
            addView(text(detail, 12f, theme.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, 0) })
        }
        addView(space(12))
        val actions = horizontal()
        actions.addView(button(when (source.status) { SourceStatus.SCANNING -> "取消刷新"; else -> "刷新列表" }, false,
            if (source.status == SourceStatus.SCANNING) "close" else "refresh") {
            when (source.status) {
                SourceStatus.SCANNING -> runOperation { repository.cancelScan(source.id) }
                else -> runOperation { repository.scanSource(source.id) }
            }
        }.apply { tag = "online_source_refresh_${source.id}" }, LinearLayout.LayoutParams(0, dp(43), 1f))
        actions.addView(button("编辑令牌", false, "settings") { showRemoteSourceDialog(source) }
            .apply { tag = "online_source_edit_${source.id}" }, LinearLayout.LayoutParams(0, dp(43), 1f).apply { leftMargin = dp(8) })
        actions.addView(button("移除", false, "delete") {
            confirm("移除这个来源？", "${source.name}\n${source.path}\n\n只移除本应用中的关联，不会删除服务器上的文件。其他来源仍可访问的歌曲会保留。") {
                runOperation { repository.removeSource(source.id) }
            }
        }.apply { tag = "online_source_remove_${source.id}" }, LinearLayout.LayoutParams(0, dp(43), 1f).apply { leftMargin = dp(8) })
        addView(actions)
    }

    private fun showRemoteSourceDialog(existing: MusicSource?) {
        val nameInput = EditText(this).apply {
            setText(existing?.name.orEmpty()); hint = "例如：我的在线音乐库"; textSize = 19f * scale
            setTextColor(theme.text); setHintTextColor(theme.muted); setSingleLine(true)
            setPadding(dp(15), dp(12), dp(15), dp(12)); backgroundTintList = ColorStateList.valueOf(theme.accent)
            tag = "online_source_name_input"
        }
        val urlInput = EditText(this).apply {
            if (existing != null) { setText(existing.treeUri); isEnabled = false; alpha = .75f }
            else hint = "https://example.com/music/index.json"
            textSize = 17f * scale; setTextColor(theme.text); setHintTextColor(theme.muted); setSingleLine(true)
            setPadding(dp(15), dp(12), dp(15), dp(12)); backgroundTintList = ColorStateList.valueOf(theme.accent)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            tag = "online_source_url_input"
        }
        val tokenInput = EditText(this).apply {
            val currentToken = existing?.let { getSharedPreferences(RemoteLibrary.TOKEN_PREFS, MODE_PRIVATE).getString(RemoteLibrary.tokenKey(it.id), null) }.orEmpty()
            setText(currentToken); hint = "Bearer 令牌（可留空）"; textSize = 17f * scale
            setTextColor(theme.text); setHintTextColor(theme.muted); setSingleLine(true)
            setPadding(dp(15), dp(12), dp(15), dp(12)); backgroundTintList = ColorStateList.valueOf(theme.accent)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            tag = "online_source_token_input"
        }
        val statusView = text("", 14f, theme.muted).apply {
            setPadding(dp(2), dp(8), dp(2), 0); tag = "online_source_test_status"
            contentDescription = "在线音乐库连接状态"
        }
        fun labeled(label: String, field: View) = vertical().apply {
            addView(text(label, 13f, theme.muted).apply { setPadding(dp(2), dp(10), 0, dp(5)) })
            addView(field, LinearLayout.LayoutParams(-1, -2))
        }
        val container = vertical().apply {
            setPadding(dp(20), 0, dp(20), dp(8))
            addView(labeled("名称", nameInput))
            addView(labeled("索引地址", urlInput))
            addView(labeled("访问令牌", tokenInput))
            addView(statusView)
        }
        val dialog = showDialog(dialogBuilder(if (existing == null) "添加在线音乐库" else "编辑在线音乐库")
            .setView(container)
            .setNegativeButton("取消", null)
            .setNeutralButton("测试连接", null)
            .setPositiveButton("保存", null))
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply { tag = "online_source_test_button" }.setOnClickListener {
            val urlText = if (existing != null) existing.treeUri else urlInput.text.toString().trim()
            val normalized = try { RemoteLibrary.normalizeIndexUrl(urlText, BuildConfig.DEBUG) } catch (e: Exception) {
                statusView.text = e.message ?: "索引地址格式不正确"; return@setOnClickListener
            }
            val token = RemoteLibrary.normalizeToken(tokenInput.text.toString())
            statusView.text = "正在连接…"
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
            work.execute {
                val result = RemoteIndexClient().fetchIndex(normalized, token, allowLocalHttp = BuildConfig.DEBUG)
                val message = when (result) {
                    is RemoteFetchResult.Success -> try {
                        val index = RemoteLibrary.parseIndex(result.data.toString(Charsets.UTF_8), normalized, BuildConfig.DEBUG)
                        "连接成功 · ${index.tracks.size} 首歌曲${if (index.name.isNotBlank()) " · ${index.name}" else ""}"
                    } catch (e: Exception) { "索引格式错误：${e.message}" }
                    is RemoteFetchResult.NotModified -> "连接成功 · 1 首歌曲"
                    is RemoteFetchResult.AuthRequired -> "授权失败，请检查令牌"
                    is RemoteFetchResult.Failure -> result.message
                }
                main.post {
                    if (isDestroyed) return@post
                    statusView.text = message
                    statusView.setTextColor(if (message.startsWith("连接成功")) theme.accent else theme.muted)
                    if (dialog.isShowing) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = true
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply { tag = "online_source_save_button" }.setOnClickListener {
            val name = nameInput.text.toString().trim()
            if (name.isBlank()) { nameInput.error = "请输入来源名称"; return@setOnClickListener }
            if (name.length > 80) { nameInput.error = "来源名称最多 80 个字符"; return@setOnClickListener }
            val urlText = if (existing != null) existing.treeUri else urlInput.text.toString().trim()
            val normalized = try { RemoteLibrary.normalizeIndexUrl(urlText, BuildConfig.DEBUG) } catch (e: Exception) {
                statusView.text = e.message ?: "索引地址格式不正确"; return@setOnClickListener
            }
            val token = tokenInput.text.toString()
            dialog.dismiss()
            runOperation {
                if (existing != null) repository.updateRemoteSource(existing.id, name, token)
                else repository.addRemoteSource(name, normalized, token)
                main.post { if (!isDestroyed) toast(if (existing == null) "已添加在线音乐库，正在刷新" else "已更新在线音乐库") }
            }
        }
    }

    private fun localSourceCard(source: MusicSource): View = vertical().apply {
        background = card(); setPadding(dp(13), dp(14), dp(13), dp(13)); contentDescription = "来源：${source.name}，${source.path}"
        val header = horizontal()
        header.addView(IconView(this@MainActivity, if (source.removable) "usb" else "folder", theme.muted).apply { background = theme.control(dp(11).toFloat()) }, LinearLayout.LayoutParams(dp(55), dp(55)))
        val names = vertical().apply { setPadding(dp(13), 0, dp(5), 0); addView(text(source.name, 21f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }); addView(text(source.path, 13f, theme.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(0, dp(6), 0, 0) }) }
        header.addView(names, LinearLayout.LayoutParams(0, -2, 1f)); addView(header)
        addView(space(13))
        val status = when (source.status) {
            SourceStatus.READY -> if (source.removable) "已连接" else "扫描完成"
            SourceStatus.SCANNING -> "正在扫描${if (source.scanProgress >= 0) " ${source.scanProgress}%" else ""}"
            SourceStatus.OFFLINE -> "未连接"
            SourceStatus.PERMISSION_REQUIRED, SourceStatus.AUTH_REQUIRED -> "访问权限失效"
            SourceStatus.ERROR -> "扫描未完成"
        }
        val counts = horizontal().apply {
            addView(text("${source.songCount} 首歌曲", 14f, theme.muted), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(status, 14f, if (source.status == SourceStatus.READY || source.status == SourceStatus.SCANNING) theme.accent else theme.muted, true))
        }
        addView(counts)
        if (source.status == SourceStatus.SCANNING) {
            addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = source.scanProgress < 0; max = 100; progress = source.scanProgress.coerceAtLeast(0)
                progressTintList = ColorStateList.valueOf(theme.accent); indeterminateTintList = ColorStateList.valueOf(theme.accent); progressBackgroundTintList = ColorStateList.valueOf(theme.outline)
            }, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(10) })
        }
        val detail = if (source.status == SourceStatus.OFFLINE) "保留曲库和歌单，连接后可继续播放" else source.detail
        if (detail.isNotBlank() && !(source.status == SourceStatus.READY && detail.startsWith("扫描完成"))) addView(text(detail, 12f, theme.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, 0) })
        addView(space(12))
        val actions = horizontal()
        val rescan = button(when (source.status) { SourceStatus.SCANNING -> "取消扫描"; SourceStatus.PERMISSION_REQUIRED -> "重新授权"; else -> "重新扫描" }, false, if (source.status == SourceStatus.SCANNING) "close" else "refresh") {
            when (source.status) {
                SourceStatus.SCANNING -> runOperation { repository.cancelScan(source.id) }
                SourceStatus.PERMISSION_REQUIRED -> chooseDirectory(source.id)
                else -> runOperation { repository.scanSource(source.id) }
            }
        }
        if (source.status == SourceStatus.OFFLINE) { rescan.isEnabled = false; rescan.alpha = .45f }
        actions.addView(rescan, LinearLayout.LayoutParams(0, dp(43), 1f))
        actions.addView(button("移除", false, "delete") { confirm("移除这个来源？", "${source.name}\n${source.path}\n\n只移除本应用中的关联，不会删除音乐文件。其他来源仍可访问的歌曲会保留。") { runOperation { repository.removeSource(source.id) } } }, LinearLayout.LayoutParams(0, dp(43), 1f).apply { leftMargin = dp(8) })
        addView(actions)
    }

    @Suppress("DEPRECATION")
    private fun chooseDirectory(replacement: Long? = null) {
        val source = library.sources.find { it.id == replacement }
        if (source != null && Uri.parse(source.treeUri).scheme == "file") { openLocalDirectory(replacement); return }
        replacementSource = replacement
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        runCatching { startActivityForResult(intent, 401) }.onFailure {
            replacementSource = null
            if (replacement != null) {
                showDialog(dialogBuilder("使用内置文件夹浏览器").setMessage("此车机没有系统目录选择器。可通过内置浏览器重新添加音乐文件夹，原有来源记录会保留。")
                    .setNegativeButton("取消", null).setPositiveButton("浏览文件夹") { _, _ -> openLocalDirectory() })
            } else openLocalDirectory()
        }
    }

    private fun openLocalDirectory(replacement: Long? = null) {
        localReplacementSource = replacement
        if (!LocalStorageAccess.hasFullAccess(this) && !LocalStorageAccess.hasAudioReadAccess(this)) {
            showLocalStoragePermission()
            return
        }
        showLocalDirectoryPicker()
    }

    private fun showLocalStoragePermission() {
        showDialog(dialogBuilder("读取本机和U盘音乐").setMessage("内置浏览器无需系统文件管理器。请允许存储访问，以浏览音乐文件夹并读取音频、专辑封面和同目录歌词。\n\n完整存储访问适用于U盘及外置 LRC；也可只允许读取音频。")
            .setNegativeButton("取消", null)
            .setNeutralButton("仅访问音频") { _, _ -> requestAudioReadPermission() }
            .setPositiveButton("授权存储访问") { _, _ -> requestFullStorageAccess() })
    }

    @Suppress("DEPRECATION")
    private fun requestFullStorageAccess() {
        if (LocalStorageAccess.hasFullAccess(this)) { afterStorageGranted(); return }
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        for (intent in intents) {
            try { startActivityForResult(intent, 402); return } catch (_: android.content.ActivityNotFoundException) { }
            catch (_: SecurityException) { }
        }
        // Some car firmwares omit the special-access settings screen as well as DocumentsUI.
        requestAudioReadPermission()
    }

    private fun requestAudioReadPermission() {
        if (LocalStorageAccess.hasFullAccess(this) || LocalStorageAccess.hasAudioReadAccess(this)) {
            afterStorageGranted(); return
        }
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        requestPermissions(arrayOf(permission), 403)
    }

    private fun showLocalDirectoryPicker() {
        if (isDestroyed || isFinishing) return
        val replacement = localReplacementSource
        val initial = library.sources.find { it.id == replacement }?.treeUri?.let(Uri::parse)
            ?.takeIf { it.scheme == "file" }?.path?.let(::File)
        localPicker?.dismiss()
        localPicker = LocalDirectoryPicker(this, theme, scale, { showLocalStoragePermission() }) { directory ->
            localReplacementSource = null
            runOperation {
                repository.addFileSource(directory, replacement)
                main.post { if (!isDestroyed) switchPage(2) }
            }
        }.also { it.show(initial) }
    }

    private fun afterStorageGranted() {
        val action = pendingStorageAction
        pendingStorageAction = null
        val webDavPending = webDavStorageGrantPending
        webDavStorageGrantPending = false
        if (action != null) action()
        else if (webDavPending) toast("WebDAV 下载目录选择已中断，请重新选择")
        else {
            repository.refreshSourceAvailability()
            showLocalDirectoryPicker()
        }
    }

    private fun openWebDav(showDownloads: Boolean) {
        val ui = WebDavUi(
            this, theme, scale, (application as MusicApplication).webDavManager,
            pickFolder = { callback -> chooseWebDavFolder(callback) },
            ensureNotifications = { action -> ensureDownloadNotification(action) },
        )
        webdavUi = ui
        if (showDownloads) ui.showDownloads() else ui.showMounts()
    }

    private fun chooseWebDavFolder(onPicked: (WebDavDestination?) -> Unit) {
        webdavDestinationCallback = onPicked
        val labels = arrayOf(
            "应用下载目录（无需存储权限）",
            "本机 / U盘（内置浏览器）",
            "系统文件夹选择器",
        )
        lateinit var dialog: AlertDialog
        dialog = showDialog(
            dialogBuilder("选择下载文件夹")
                .setItems(labels) { _, which ->
                    dialog.dismiss()
                    when (which) {
                        0 -> useWebDavAppDirectory()
                        1 -> pickWebDavFilePath()
                        else -> pickWebDavTree()
                    }
                }
                .setNegativeButton("取消", null)
        )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            webdavDestinationCallback = null
            dialog.dismiss()
        }
        dialog.setOnCancelListener { webdavDestinationCallback = null }
    }

    /** App-owned download folder under Android/media/<package>; works without any storage permission. */
    private fun useWebDavAppDirectory(message: String? = null) {
        val callback = webdavDestinationCallback
        webdavDestinationCallback = null
        if (callback == null) return
        val folder = LocalStorageAccess.appDownloadDirectory(this)
        if (folder == null) {
            toast("无法创建应用下载目录，请检查存储空间后重试")
            return
        }
        if (!message.isNullOrBlank()) toast(message)
        callback(WebDavDestination(Uri.fromFile(folder).toString(), folder.absolutePath))
    }

    private fun showWebDavAppDirectoryOffer(message: String) {
        val folder = LocalStorageAccess.appDownloadDirectory(this)
        val dialog = showDialog(
            dialogBuilder("使用应用下载目录")
                .setMessage("$message\n\n应用下载目录无需存储权限：\n${folder?.absolutePath ?: "应用私有目录"}")
                .setNegativeButton("取消", null)
                .setPositiveButton("使用应用下载目录", null)
        )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            webdavDestinationCallback = null
            dialog.dismiss()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            useWebDavAppDirectory()
        }
        dialog.setOnCancelListener { webdavDestinationCallback = null }
    }

    private fun showWebDavLocalAccessDialog() {
        val folder = LocalStorageAccess.appDownloadDirectory(this)
        val dialog = showDialog(
            dialogBuilder("选择本机 / U盘文件夹")
                .setMessage("写入内置存储或 U 盘中的文件夹需要开启“所有文件访问”权限。\n\n如果车机没有系统文件夹选择器或无法开启该权限，可使用应用下载目录（无需存储权限）：\n${folder?.absolutePath ?: "应用私有目录"}")
                .setNegativeButton("取消", null)
                .setNeutralButton("应用下载目录", null)
                .setPositiveButton("授权完整访问", null)
        )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            webdavDestinationCallback = null
            dialog.dismiss()
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            dialog.dismiss()
            useWebDavAppDirectory()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            webDavStorageGrantPending = true
            pendingStorageAction = {
                if (LocalStorageAccess.hasFullAccess(this)) startWebDavFilePicker()
                else showWebDavAppDirectoryOffer("未获得完整存储访问权限，无法写入内置存储或 U 盘文件夹。")
            }
            requestFullStorageAccess()
        }
        dialog.setOnCancelListener { webdavDestinationCallback = null }
    }

    private fun pickWebDavFilePath() {
        if (LocalStorageAccess.hasFullAccess(this)) {
            startWebDavFilePicker()
            return
        }
        showWebDavLocalAccessDialog()
    }

    private fun startWebDavFilePicker() {
        if (isDestroyed || isFinishing) return
        val initial = File(android.os.Environment.getExternalStorageDirectory(), "Music").takeIf { it.isDirectory }
            ?: android.os.Environment.getExternalStorageDirectory()
        localPicker?.dismiss()
        localPicker = LocalDirectoryPicker(this, theme, scale, {
            showWebDavLocalAccessDialog()
        }) { directory ->
            val callback = webdavDestinationCallback
            webdavDestinationCallback = null
            if (callback != null) {
                runCatching { directory.canonicalFile }.onSuccess { folder ->
                    callback(WebDavDestination(Uri.fromFile(folder).toString(), folder.absolutePath))
                }.onFailure { toast("无法读取所选文件夹") }
            }
        }.also { it.show(initial) }
    }

    @Suppress("DEPRECATION")
    private fun pickWebDavTree() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
        try {
            startActivityForResult(intent, 404)
        } catch (_: android.content.ActivityNotFoundException) {
            // Car head units often ship without DocumentsUI; use the permission-free app folder.
            useWebDavAppDirectory("此车机没有系统文件夹选择器，已改用应用下载目录（无需存储权限）")
        } catch (e: Exception) {
            webdavDestinationCallback = null
            toast("无法打开系统文件夹选择器：${e.message ?: "请改用应用下载目录"}")
        }
    }

    private fun ensureDownloadNotification(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            action()
            return
        }
        pendingNotificationAction = action
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 405)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 405) {
            val action = pendingNotificationAction
            pendingNotificationAction = null
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                toast("未允许通知，下载仍会继续，进度可在下载中心查看")
            }
            action?.invoke()
            return
        }
        if (requestCode != 403) return
        if (LocalStorageAccess.hasFullAccess(this) || LocalStorageAccess.hasAudioReadAccess(this) || pendingStorageAction != null) afterStorageGranted()
        else if (webDavStorageGrantPending) {
            webDavStorageGrantPending = false
            toast("WebDAV 下载目录选择已中断，请重新选择")
        } else {
            pendingStorageAction = null
            toast("未获得音乐读取权限，可在来源页再次授权")
        }
    }
    @Deprecated("SAF result supported on API 30+")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 402) {
            if (LocalStorageAccess.hasFullAccess(this) || LocalStorageAccess.hasAudioReadAccess(this) || pendingStorageAction != null) {
                afterStorageGranted()
            } else if (webDavStorageGrantPending) {
                webDavStorageGrantPending = false
                toast("WebDAV 下载目录选择已中断，请重新选择")
            } else {
                pendingStorageAction = null
                toast("尚未允许存储访问，可使用“浏览本机 / U盘”再次授权")
            }
            return
        }
        if (requestCode == 404) {
            if (resultCode != RESULT_OK) { webdavDestinationCallback = null; return }
            val uri = data?.data ?: run { webdavDestinationCallback = null; return }
            val callback = webdavDestinationCallback ?: return
            webdavDestinationCallback = null
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val docId = runCatching { android.provider.DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
                val label = docId.substringAfter(':', docId).ifBlank { "系统文件夹" }
                callback(WebDavDestination(uri.toString(), label))
            } catch (e: SecurityException) {
                toast("系统没有授予这个文件夹的写入权限，请重新选择")
            }
            return
        }
        if (requestCode != 401) return
        val replacement = replacementSource; replacementSource = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runOperation {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val id = repository.addSource(uri, replacement)
            repository.scanSource(id)
            main.post { if (!isDestroyed) switchPage(2) }
        }
    }

    private fun posterView(option: MusicTheme, preview: Boolean): ImageView = when (option) {
        MusicTheme.BLADE_WORLD -> BladePoster(this, preview)
        MusicTheme.TREASURY -> TreasuryPoster(this, preview)
        MusicTheme.SABER -> SaberPoster(this, preview)
        else -> error("No poster for $option")
    }

    private fun buildPlayer() {
        val led = fullscreenLyrics
        val palette = if (led) spectrumStyle.fixedPalette else null
        ledPalette = palette
        val body = contentPage()
        val future = !led && theme.playerArtwork == PlayerArtworkStyle.FUTURE
        val blade = !led && theme == MusicTheme.BLADE_WORLD
        val treasury = !led && theme == MusicTheme.TREASURY
        val saber = !led && theme == MusicTheme.SABER
        val poster = !led && theme.hasPoster
        val showSongScene = !led && theme.hasSongSpectra
        if (future) body.clipToPadding = false
        val art = if (future) FutureArtworkView(this, theme, orbitalMode, trailColor).apply {
            tag = when {
                blade -> "blade_pulse"
                treasury -> "treasury_pulse"
                saber -> "saber_pulse"
                else -> "future_artwork"
            }
            contentDescription = "播放主题，点击打开全屏歌词"
            isClickable = true
            isFocusable = true
            setOnClickListener { showFullscreenLyrics(true) }
            futureArt = this
        } else null
        val headerArt = if (poster) posterView(theme, preview = false).apply {
            tag = "future_artwork"
            contentDescription = "${theme.label}，点击打开全屏歌词"
            setOnClickListener { showFullscreenLyrics(true) }
        } else art
        var fullscreenHeader: View? = null
        if (led) {
            val host = ImmersivePlayer(this, hideControlsMs).apply { setBackgroundColor(palette!!.background) }
            immersiveHost = host
            ledStage = LedStageView(this, palette!!, scale, spectrumStyle, lyricMode == LyricMode.SPECTRUM_ONLY).apply {
                tag = "led_stage"; playing = state.isPlaying; active = started
            }
            host.addView(ledStage, FrameLayout.LayoutParams(-1, -1))
            host.addView(body, FrameLayout.LayoutParams(-1, -1))
            pageHost.addView(host, FrameLayout.LayoutParams(-1, -1))
        } else {
            if (theme.artworkBehindHeader && headerArt != null) {
                pageHost.addView(headerArt, FrameLayout.LayoutParams(-1, dp(380)))
            }
            pageHost.addView(body)
        }
        val apple = theme == MusicTheme.APPLE_MUSIC
        val tape = theme == MusicTheme.CASSETTE
        val vinyl = theme.playerArtwork == PlayerArtworkStyle.VINYL
        val ink = palette?.text ?: theme.playerText
        val muted = palette?.muted ?: theme.playerMuted
        val accent = palette?.accent ?: playerAccent
        if (led) body.setPadding(dp(18), dp(12), dp(18), dp(26))
        else if (apple) body.setPadding(dp(32), dp(17), dp(32), dp(20))
        if (led && spectrumStyle.edgeToEdge) {
            body.setOnApplyWindowInsetsListener { controls, insets ->
                val top = insets.getInsets(WindowInsets.Type.displayCutout()).top
                controls.setPadding(dp(18), dp(12) + top, dp(18), dp(26))
                insets
            }
        }
        if (fullscreenLyrics) {
            val header = horizontal()
            fullscreenHeader = header
            header.addView(iconButton(if (apple) "chevron-down" else "back", when {
                apple -> "返回封面"; tape -> "返回磁带"; vinyl -> "返回唱片"; else -> "返回封面"
            }, 52, ink) { showFullscreenLyrics(false) }.apply { tag = "返回唱片" })
            fullscreenCover = CoverView(this, theme).apply {
                tag = "fullscreen_album_cover"; contentDescription = "当前歌曲专辑封面"
                setCover(state.track?.coverPath)
            }
            header.addView(fullscreenCover, LinearLayout.LayoutParams(dp(58), dp(58)).apply { leftMargin = dp(8); rightMargin = dp(5) })
            val words = vertical().apply { setPadding(dp(10), 0, dp(10), 0) }
            titleView = FadingSongTitle(this, ink, scale)
            artistView = text("", 13f, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, 0) }
            words.addView(titleView); words.addView(artistView)
            header.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            header.addView(iconButton("search", "搜索歌词", 50, ink) { state.track?.let(::showLyricMatchDialog) })
            header.addView(iconButton("queue", "播放队列", 50, ink) { queueDialog() })
            val spectrumButton = iconButton("spectrum", "全屏频谱样式", 50, ink) { spectrumStyleDialog() }
            header.addView(spectrumButton)
            header.addView(iconButton("lyrics", "全屏歌词样式", 50, ink) { lyricsStyleDialog() })
            // The text-size entry is an icon-like control: bare glyph and ripple,
            // matching the neighbouring header icons instead of a bordered chip.
            header.addView(text("Aa", 20f, ink, bold = true).apply {
                gravity = Gravity.CENTER
                tag = "全屏歌词设置"; contentDescription = "全屏歌词设置"
                ripple(this)
                setOnClickListener { lyricsSettingsDialog() }
            }, LinearLayout.LayoutParams(dp(50), dp(50)))
            header.addView(iconButton("settings", "全屏歌词主题", 50, ink) { settingsDialog() })
            body.addView(header, LinearLayout.LayoutParams(-1, dp(76)))
            fullscreenLyricsView = FullscreenLyricsView(this, theme, scale, lyricMode) {
                playback.seekTo(lyricsSettings.playbackPosition(it))
            }.apply {
                onSearchLyrics = { state.track?.let(::showLyricMatchDialog) }
                setFontSizePercent(lyricsSettings.fontSizePercent)
                setAppearance(selectedLyricAppearance)
                setTrackDuration(state.durationMs)
                setPlaying(state.isPlaying)
            }
            // The spectrum sits behind the lyrics. Every style uses the same viewport.
            body.addView(fullscreenLyricsView, LinearLayout.LayoutParams(-1, 0, 1f))
            val lyricStage = ledStage
            val lyricsPage = fullscreenLyricsView
            if (lyricStage != null && lyricsPage != null) {
                // The body and the stage share an origin. Follow the actual controls, including font scaling.
                lyricsPage.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, _ ->
                    lyricStage.setLyricsBottom(bottom)
                }
                lyricStage.lyricAnchorSource = LedStageView.LyricAnchorSource { out ->
                    lyricsPage.readActiveLineAnchor(out)
                }
                if (!selectedLyricAppearance.reducedMotion) lyricStage.onBands = spectrumButton::showSpectrum
                if (lyricMode == LyricMode.CONCERT || lyricMode == LyricMode.WAVE) {
                    lyricStage.onEnergy = lyricsPage::setEnergy
                }
                lyricsPage.onGapChanged = { lyricStage.instrumentalBreak = it }
                if (!selectedLyricAppearance.reducedMotion) lyricsPage.onActiveLineChanged = { lyricStage.pulse() }
            }
        } else {
            val tools = horizontal()
            if (future) tools.addView(FutureSignal(this, theme, accent, true),
                LinearLayout.LayoutParams(dp(29), dp(30)).apply { rightMargin = dp(10) })
            if (apple) tools.addView(iconButton("chevron-down", "收起播放器", 48, ink) { switchPage(0) })
            tools.addView(text(if (showSongScene) theme.label else "正在播放", if (apple || future) 20f else 26f,
                if (showSongScene) accent else ink, true).apply {
                if (showSongScene) {
                    letterSpacing = .09f
                    setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
                }
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            fun tool(label: String, symbol: String, action: () -> Unit): View {
                val tinted = when {
                    buttonStyle == "MINIMAL" -> android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                    future -> theme.instrumentButton(false, true, accent, dp(1f).toFloat().coerceAtLeast(1f))
                    apple -> theme.playerCard(dp(17).toFloat())
                    else -> theme.control(dp(17).toFloat())
                }
                return button(label, icon = symbol, player = true, colorOverride = ink,
                    backgroundOverride = tinted, minHeight = 48, action = action)
            }
            tools.addView(tool("加入歌单", "playlist-add") {
                state.track?.let { addToPlaylistDialog(listOf(it.id)) } ?: toast("先从音乐库选择歌曲")
            })
            tools.addView(tool(if (treasury) "宝库" else "队列", "queue") { queueDialog() }.apply {
                if (apple || treasury) { tag = "播放队列"; contentDescription = "播放队列" }
            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
            body.addView(tools)
            body.addView(space(10))
            fun addStage() {
                if (art == null) return
                if (theme.artworkBehindHeader && headerArt != null) {
                    // The poster and skyline fill the header, including the cutout.
                    val space = View(this).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        setOnClickListener { showFullscreenLyrics(true) }
                        addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, _ ->
                            val inset = pageHost.paddingTop
                            val h = bottom + (if (poster) 0 else dp(55)) + inset
                            val params = headerArt.layoutParams as FrameLayout.LayoutParams
                            if (params.height != h || params.topMargin != -inset) {
                                params.topMargin = -inset
                                params.height = h
                                headerArt.layoutParams = params
                            }
                        }
                    }
                    body.addView(space, LinearLayout.LayoutParams(-1, 0, 1f))
                    if (poster) body.addView(art, LinearLayout.LayoutParams(-1, dp(34)))
                } else {
                    body.addView(art, LinearLayout.LayoutParams(-1, 0, 1f).apply {
                        leftMargin = -body.paddingLeft
                        rightMargin = -body.paddingRight
                    })
                }
            }
            if (art != null) {
                if (theme != MusicTheme.TRAILS) addStage()
            } else if (apple) {
                val artwork = AlbumArtworkView(this, theme).apply {
                    contentDescription = "专辑封面，点击打开全屏歌词"
                    isClickable = true; isFocusable = true; setOnClickListener { showFullscreenLyrics(true) }
                }
                albumCover = artwork.cover.apply { setCover(state.track?.coverPath) }
                body.addView(artwork, LinearLayout.LayoutParams(-1, 0, 1f))
            } else {
                when (theme.playerArtwork) {
                    PlayerArtworkStyle.CASSETTE -> {
                        cassette = CassetteView(this).apply {
                            title = state.track?.title ?: "本地音乐"
                            restoreAngle(preservedCassetteAngle); pageVisible = started
                            contentDescription = "磁带与专辑封面，点击打开全屏歌词"; tag = "cassette_artwork"
                            isClickable = true; isFocusable = true; setOnClickListener { showFullscreenLyrics(true) }
                        }
                        body.addView(cassette, LinearLayout.LayoutParams(-1, 0, 1f))
                    }
                    PlayerArtworkStyle.VINYL -> {
                        record = RecordView(this).apply {
                            theme = this@MainActivity.theme; restoreAngle(preservedAngle); pageVisible = started
                            contentDescription = "专辑封面唱片，点击打开全屏歌词"; tag = "vinyl_record"
                            isClickable = true; isFocusable = true; setOnClickListener { showFullscreenLyrics(true) }
                        }
                        body.addView(record, LinearLayout.LayoutParams(-1, 0, 1f))
                    }
                    else -> {
                        val artwork = FlatArtworkView(this, theme, scale).apply {
                            contentDescription = "专辑封面，点击打开全屏歌词"
                            isClickable = true; isFocusable = true; setOnClickListener { showFullscreenLyrics(true) }
                        }
                        flatArtwork = artwork
                        albumCover = artwork.cover.apply { setCover(state.track?.coverPath) }
                        body.addView(artwork, LinearLayout.LayoutParams(-1, 0, 1f))
                    }
                }
            }
            val inline = theme.artworkBehindHeader || theme == MusicTheme.TRAILS
            val info = vertical().apply { gravity = Gravity.CENTER_VERTICAL }
            val align = if (inline) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
            titleView = text("", when {
                inline -> 36f
                apple -> 32f
                else -> 31f
            }, ink, bold = true).apply {
                gravity = align
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (inline) setPadding(dp(3), 0, 0, 0)
                if (theme == MusicTheme.ORBITAL) letterSpacing = .06f
            }
            info.addView(titleView, LinearLayout.LayoutParams(-1, -2))
            val credit = horizontal().apply { gravity = align }
            val creditMaxWidth = (resources.displayMetrics.widthPixels * if (inline) .21f else .38f).toInt()
            val artist = text("", if (apple) 18f else 15f, if (theme == MusicTheme.ORBITAL) theme.secondary else muted).apply {
                gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                maxWidth = creditMaxWidth; minimumHeight = dp(45); setPadding(dp(4), 0, dp(4), 0); tag = "player_artist"
                ripple(this)
                setOnClickListener { state.track?.artist?.let { openLibraryGroup(1, it) } }
            }
            playerArtistView = artist
            val separator = text(" · ", if (apple) 18f else 15f, muted)
            playerCreditSeparator = separator
            val album = text("", if (apple) 18f else 15f, if (theme == MusicTheme.ORBITAL) theme.secondary else muted).apply {
                gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                maxWidth = creditMaxWidth; minimumHeight = dp(45); setPadding(dp(4), 0, dp(4), 0); tag = "player_album"
                ripple(this)
                setOnClickListener { state.track?.album?.let { openLibraryGroup(2, it) } }
            }
            playerAlbumView = album
            credit.addView(artist)
            credit.addView(separator)
            credit.addView(album)
            info.addView(credit)
            if (inline && art != null) {
                val band = horizontal()
                albumCover = CoverView(this, theme).apply {
                    setCover(state.track?.coverPath)
                    tag = "player_cover"
                    contentDescription = "专辑封面，点击打开全屏歌词"
                    setOnClickListener { showFullscreenLyrics(true) }
                }
                band.addView(albumCover, LinearLayout.LayoutParams(dp(81), dp(81)).apply { rightMargin = dp(13) })
                band.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                val signal = FutureSignal(this, theme, accent)
                art.onFrame = { frame ->
                    signal.sample(frame)
                    if (blade) (pauseIcon?.background as? BladePlayFace)?.pulse(frame.audioPulse)
                    if (treasury) (pauseIcon?.background as? TreasuryPlayFace)?.pulse(frame.audioPulse)
                    if (saber) (pauseIcon?.background as? SaberPlayFace)?.pulse(frame.audioPulse)
                }
                if (showSongScene) {
                    val scenes = vertical().apply {
                        gravity = Gravity.CENTER
                        tag = if (saber) "saber_scene" else "treasury_scene"
                        contentDescription = "选择本曲频谱"
                        ripple(this)
                        setOnClickListener { spectrumStyleDialog() }
                    }
                    scenes.addView(signal, LinearLayout.LayoutParams(dp(46), dp(44)))
                    songSpectrumLabel = text(spectrumStyle.shortLabel, 13f, accent).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    scenes.addView(songSpectrumLabel, LinearLayout.LayoutParams(-1, -2))
                    band.addView(scenes, LinearLayout.LayoutParams(dp(92), dp(74)))
                } else band.addView(signal, LinearLayout.LayoutParams(dp(if (theme == MusicTheme.CITY) 112 else 74), dp(62)))
                body.addView(band, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(if (theme.artworkBehindHeader) 0 else 19) })
                if (theme == MusicTheme.TRAILS) addStage()
                else body.addView(View(this).apply { setBackgroundColor(withAlpha(muted, 62)) },
                    LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(7) })
            } else {
                body.addView(info, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (future) 6 else 12) })
            }
            val lyricsBox = vertical().apply {
                gravity = Gravity.CENTER; contentDescription = "歌词，点击打开全屏歌词"; tag = "lyrics_preview"
                isClickable = true; isFocusable = true; setOnClickListener { showFullscreenLyrics(true) }
            }
            lyricViews = listOf(text("", 16f, muted), text("", 19f, accent, true), text("", 16f, muted)).onEach {
                it.gravity = if (theme == MusicTheme.CITY) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
                if (theme == MusicTheme.CITY) it.setPadding(dp(17), 0, 0, 0)
                it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END
                lyricsBox.addView(it, LinearLayout.LayoutParams(-1, dp(29)))
            }
            if (theme == MusicTheme.CITY) {
                val marker = GradientDrawable().apply {
                    setColor(accent)
                    cornerRadius = dp(2).toFloat()
                    setSize(dp(4), dp(25))
                }
                lyricViews[1].apply {
                    setPadding(0,0,0,0)
                    setCompoundDrawablesWithIntrinsicBounds(marker, null, null, null)
                    compoundDrawablePadding = dp(13)
                }
            }
            if (apple) { lyricViews[0].visibility = View.GONE; lyricViews[2].visibility = View.GONE }
            body.addView(lyricsBox, LinearLayout.LayoutParams(-1, dp(if (apple) 48 else 102)).apply {
                topMargin = dp(6); bottomMargin = dp(6)
            })
        }
        val transport = vertical()
        val progressRow = horizontal()
        val peek = SeekPreview(pageHost, scale)
        val rail = if (palette != null || apple) withAlpha(muted, 116) else blend(theme.background, ink, .23f)
        seek = PlayerTimeline(this, accent, rail, scale, if (future || theme.hasSongSpectra) theme else null).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    draggingSeek = true
                    highlight(true)
                }
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    seekBar.invalidate()
                    if (fromUser) {
                        val position = progress.toLong() * state.durationMs / 1000
                        elapsedView?.text = formatTime(position)
                        if (draggingSeek) {
                            val index = lyrics.currentIndex(lyricsSettings.lyricPosition(position))
                            peek.show(seekBar, formatTime(position), lyrics.lines.getOrNull(index)?.text)
                        }
                        // Accessibility and keyboard changes have no touch-stop callback.
                        if (!draggingSeek) playback.seekTo(position)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    draggingSeek = false
                    highlight(false)
                    peek.hide()
                    playback.seekTo(seekBar.progress.toLong() * state.durationMs / 1000)
                }
            })
        }
        elapsedView = text("00:00", 14f, muted)
        durationView = text("00:00", 14f, muted)
        progressRow.addView(elapsedView)
        val hitHeight = maxOf(dp(50), kotlin.math.ceil(48 * resources.displayMetrics.density).toInt())
        progressRow.addView(seek, LinearLayout.LayoutParams(0, hitHeight, 1f).apply {
            leftMargin = dp(5); rightMargin = dp(5)
        })
        progressRow.addView(durationView)
        transport.addView(progressRow, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(9); rightMargin = dp(9)
        })
        val controls = horizontal().apply { gravity = Gravity.CENTER; tag = "transport_controls" }
        val mechanical = tape && palette == null && buttonStyle == "AUTO"
        fun addControl(key: IconView, primary: Boolean = false) {
            val side = key.layoutParams.width
            val designed = future && buttonStyle == "AUTO"
            val deckKey = designed && (theme == MusicTheme.ORBITAL || primary ||
                (theme == MusicTheme.TRAILS && (key.icon == "previous" || key.icon == "next")))
            key.background = when {
                blade && deckKey && primary -> BladePlayFace()
                theme == MusicTheme.TREASURY && buttonStyle == "AUTO" && primary -> TreasuryPlayFace()
                theme == MusicTheme.SABER && buttonStyle == "AUTO" && primary -> SaberPlayFace()
                deckKey -> theme.instrumentButton(primary, false, accent, scale * resources.displayMetrics.density)
                mechanical -> theme.cassetteKey(dp(if (primary) 20 else 15).toFloat(), primary)
                primary -> GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accent)
                }
                buttonStyle == "FILLED" -> GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(withAlpha(ink, if (palette != null || apple) 37 else 24))
                }
                else -> null
            }
            val host = FrameLayout(this)
            val width = when {
                !deckKey -> side
                primary && theme == MusicTheme.CITY -> dp(100)
                theme == MusicTheme.ORBITAL -> dp(if (primary) 90 else 69)
                else -> side
            }
            val height = when {
                !deckKey -> side
                theme == MusicTheme.ORBITAL -> dp(if (primary) 72 else 56)
                primary && theme == MusicTheme.CITY -> dp(70)
                else -> side
            }
            host.addView(key, FrameLayout.LayoutParams(width, height, Gravity.CENTER))
            // Keep the original accessible control and forward touches on the rest of its equal-width slot.
            host.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                v.touchDelegate = android.view.TouchDelegate(android.graphics.Rect(0, 0, v.width, v.height), key)
            }
            controls.addView(host, LinearLayout.LayoutParams(0, dp(88), 1f))
        }
        modeIcon = iconButton("repeat", "切换播放模式", 56, ink) { cycleMode() }
        addControl(modeIcon!!)
        addControl(iconButton("previous", "上一首", if (mechanical) 60 else 66, ink) { playback.previous() })
        val playInk = palette?.onAccent ?: if (apple) 0xff25212a.toInt() else theme.accentText
        pauseIcon = iconButton("play", "播放或暂停", 82, playInk) { playback.toggle() }
        addControl(pauseIcon!!, primary = true)
        addControl(iconButton("next", "下一首", if (mechanical) 60 else 66, ink) { playback.next() })
        favoriteIcon = iconButton("heart", "收藏当前歌曲", 56, ink) {
            state.track?.let { track -> runOperation { repository.toggleFavorite(track.id) } }
        }
        addControl(favoriteIcon!!)
        transport.addView(controls, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(3); bottomMargin = dp(if (led || apple) 12 else 7)
        })
        body.addView(transport)
        fullscreenHeader?.let { immersiveHost?.bind(it, transport) }
        applyLyricFontSize()
        lyricPosition = Int.MIN_VALUE
    }

    private fun buildMiniPlayer() {
        val mini = horizontal().apply { background = card(); setPadding(dp(8), dp(6), dp(6), dp(6)); contentDescription = "迷你播放器，点击打开播放页"; setOnClickListener { switchPage(if (state.track == null) 2 else 3) } }
        miniCover = CoverView(this, theme); mini.addView(miniCover, LinearLayout.LayoutParams(dp(46), dp(46)))
        val words = vertical().apply { setPadding(dp(10), 0, dp(6), 0) }
        miniTitle = text("", 17f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        miniArtist = text("", 11f, theme.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, dp(3)) }
        words.addView(miniTitle); words.addView(miniArtist)
        val progressLine = horizontal()
        miniProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = ColorStateList.valueOf(theme.accent); progressBackgroundTintList = ColorStateList.valueOf(theme.outline) }
        progressLine.addView(miniProgress, LinearLayout.LayoutParams(0, dp(3), 1f))
        miniTime = text("", 10f, theme.muted).apply { setPadding(dp(6), 0, 0, 0) }; progressLine.addView(miniTime)
        words.addView(progressLine); mini.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        miniPause = iconButton("play", "迷你播放器播放或暂停", 46, theme.accentText) { playback.toggle() }.apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.accent) } }
        mini.addView(miniPause)
        mini.addView(iconButton("next", "迷你播放器下一首", 44) { playback.next() })
        miniHost.addView(mini)
        miniCover?.setCover(state.track?.coverPath)
    }

    private fun updatePlayback(next: PlaybackState) {
        val changedSong = state.track?.id != next.track?.id
        val changedTrack = state.track?.id != next.track?.id || state.track?.coverPath != next.track?.coverPath
        val playingChanged = state.isPlaying != next.isPlaying
        state = next
        if (changedSong && theme.hasSongSpectra) {
            val selected = selectedSpectrum()
            if (selected != spectrumStyle) {
                spectrumStyle = selected
                songSpectrumLabel?.text = selected.shortLabel
                if (ledStage != null) {
                    // renderPage binds the new track too, with the new palette and lyric anchor.
                    renderPage()
                    return
                }
            }
        }
        if (changedTrack || playingChanged) updateVisibleTrackRows()
        val songTitle = next.track?.title ?: "选择一首歌曲"
        if (titleView?.text != songTitle) titleView?.text = songTitle
        artistView?.text = next.track?.let { "${it.artist} · ${it.album}${if (!it.available) " · 来源不可用" else ""}" } ?: "从音乐库开始你的旅程"
        playerArtistView?.apply {
            text = next.track?.artist ?: "从音乐库开始你的旅程"
            isClickable = next.track != null
            isFocusable = next.track != null
            contentDescription = next.track?.let { "歌手：${it.artist}，查看该歌手的歌曲" }
        }
        playerAlbumView?.apply {
            text = next.track?.let { it.album + if (!it.available) " · 来源不可用" else "" }.orEmpty()
            visibility = if (next.track == null) View.GONE else View.VISIBLE
            contentDescription = next.track?.let { "专辑：${it.album}，查看该专辑的歌曲" }
        }
        playerCreditSeparator?.visibility = if (next.track == null) View.GONE else View.VISIBLE
        pauseIcon?.apply { icon = if (next.isPlaying) "pause" else "play"; contentDescription = if (next.isPlaying) "暂停" else "播放" }
        miniPause?.apply { icon = if (next.isPlaying) "pause" else "play" }
        miniTitle?.text = next.track?.title ?: "添加音乐，开始旅程"
        miniArtist?.text = next.track?.artist ?: "内置存储与 U盘 · 完全离线"
        val fraction = if (next.durationMs > 0) ((next.positionMs.coerceAtMost(next.durationMs) * 1000) / next.durationMs).toInt() else 0
        if (!draggingSeek) { seek?.progress = fraction; elapsedView?.text = formatTime(next.positionMs) }
        seek?.isEnabled = next.track != null && next.durationMs > 0
        durationView?.text = formatTime(next.durationMs); miniProgress?.progress = fraction; miniTime?.text = if (next.track == null) "" else "${formatTime(next.positionMs)} / ${formatTime(next.durationMs)}"
        record?.playing = next.isPlaying
        val resetCassette = changedSong && cassetteTrackId != next.track?.id
        if (changedSong) {
            if (resetCassette) preservedCassetteAngle = 0f
            cassetteTrackId = next.track?.id
        }
        cassette?.apply {
            title = next.track?.title ?: "本地音乐"
            if (resetCassette) restoreAngle(0f)
            progress = if (next.durationMs > 0) (next.positionMs.toDouble() / next.durationMs).toFloat().coerceIn(0f, 1f) else 0f
            playing = next.isPlaying
        }
        futureArt?.bind(next)
        immersiveHost?.playing = next.isPlaying
        ledStage?.playing = next.isPlaying
        fullscreenLyricsView?.setPlaying(next.isPlaying)
        fullscreenLyricsView?.setTrackDuration(next.durationMs)
        val ledMode = ledPalette
        modeIcon?.apply {
            icon = when (next.mode) { PlayMode.SHUFFLE -> "shuffle"; PlayMode.REPEAT_ONE -> "repeat-one"; else -> "repeat" }
            tint = if (next.mode == PlayMode.SEQUENTIAL) ledMode?.muted ?: theme.playerMuted else ledMode?.accent ?: playerAccent
        }
        favoriteIcon?.apply {
            icon = if (next.track?.let { repository.isFavorite(it.id) } == true) "heart-filled" else "heart"
            tint = when {
                icon != "heart-filled" -> ledMode?.text ?: theme.playerText
                theme.hasSongSpectra -> theme.secondary
                else -> ledMode?.hot ?: playerAccent
            }
        }
        if (theme == MusicTheme.APPLE_MUSIC && backdropCoverPath != next.track?.coverPath) {
            val path = next.track?.coverPath
            backdropCoverPath = path
            CoverLoader.load(path) { if (backdropCoverPath == path) appleBackdrop.setArtwork(it) }
        }
        if (changedTrack || coverRecord !== record) {
            val expected = next.track?.id; val target = record
            coverRecord = target
            CoverLoader.load(next.track?.coverPath) { if (state.track?.id == expected && record === target) target?.cover = it }
            if (changedTrack) { miniCover?.setCover(next.track?.coverPath) }
        }
        if (changedTrack || coverCassette !== cassette) {
            val expected = next.track?.id; val expectedPath = next.track?.coverPath; val target = cassette
            coverCassette = target
            if (target != null) {
                target.cover = null
                CoverLoader.load(expectedPath) {
                    if (state.track?.id == expected && state.track?.coverPath == expectedPath && cassette === target) target.cover = it
                }
            }
        }
        if (changedTrack) { fullscreenCover?.setCover(next.track?.coverPath); albumCover?.setCover(next.track?.coverPath) }
        val key = next.track?.lyricKey
        if (lyricsKey != key) {
            val offset = next.track?.id?.let { getSharedPreferences("music_ui", MODE_PRIVATE).getInt("lyrics_offset_$it", 0) } ?: 0
            lyricsSettings = lyricsSettings.copy(timeOffsetMs = offset).normalized()
            lyricsRequest?.cancel(false)
            lyricsKey = key
            lyrics = Lyrics()
            lyricPosition = Int.MIN_VALUE
            val request = next.track?.takeIf { it.available }?.let(repository::requestLyrics)
            lyricsRequest = request
            lyricsLoading = request != null
            request?.thenAccept { loaded ->
                main.post {
                    // A → B → A can post two results with the same key. Only the latest subscription owns the UI.
                    if (isDestroyed || lyricsRequest !== request || lyricsKey != key) return@post
                    lyricsRequest = null
                    lyrics = loaded
                    lyricsLoading = false
                    lyricPosition = Int.MIN_VALUE
                    refreshLyricsDialog?.invoke()
                    updateLyrics()
                }
            }
            refreshLyricsDialog?.invoke()
        }
        updateLyrics()
        if (next.errorMessage != null && next.errorMessage != errorShown) { errorShown = next.errorMessage; toast(next.errorMessage) }
        if (next.errorMessage == null) errorShown = null
    }

    private fun updateLyrics() {
        val lyricTime = lyricsSettings.lyricPosition(state.positionMs)
        fullscreenLyricsView?.apply { setLyrics(lyrics, lyricsLoading); updatePosition(lyricTime) }
        if (lyricViews.size != 3) return
        val index = lyrics.currentIndex(lyricTime)
        if (index == lyricPosition) return
        lyricPosition = index
        if (lyrics.synced) {
            val at = index.coerceAtLeast(0)
            lyricViews[0].text = lyrics.lines.getOrNull(at - 1)?.text.orEmpty()
            lyricViews[1].text = lyrics.lines.getOrNull(at)?.text.orEmpty()
            lyricViews[2].text = lyrics.lines.getOrNull(at + 1)?.text.orEmpty()
            lyricViews[1].setTextColor(if (index >= 0) { if (theme == MusicTheme.ORBITAL) theme.playerText else playerAccent } else theme.playerMuted)
        } else {
            val plain = lyrics.plainText.lineSequence().filter { it.isNotBlank() }.take(2).toList()
            lyricViews[0].text = if (plain.isNotEmpty()) "静态歌词 · 点击查看全文" else ""
            lyricViews[1].text = plain.firstOrNull() ?: when {
                state.track == null -> "你的音乐，随时相伴"
                lyricsLoading -> "正在读取歌词…"
                else -> "暂无歌词"
            }
            lyricViews[2].text = plain.getOrNull(1).orEmpty()
            lyricViews[1].setTextColor(if (plain.isEmpty()) theme.playerMuted else theme.playerText)
        }
    }
    private fun cycleMode() { playback.setMode(when (state.mode) { PlayMode.SEQUENTIAL -> PlayMode.SHUFFLE; PlayMode.SHUFFLE -> PlayMode.REPEAT_ONE; PlayMode.REPEAT_ONE -> PlayMode.SEQUENTIAL }) }
    private fun formatTime(ms: Long): String { val seconds = ms.coerceAtLeast(0) / 1000; return "%02d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60) }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    private fun restoreScroll(list: ListView, pageIndex: Int) {
        list.post {
            if (!isDestroyed && page == pageIndex && (list.adapter?.count ?: 0) > 0) {
                list.setSelectionFromTop(scrollPositions[pageIndex], scrollOffsets[pageIndex])
            }
        }
    }
    private fun runOperation(block: () -> Unit) {
        work.execute { runCatching(block).onFailure { error -> main.post { if (!isDestroyed) toast(error.message ?: "操作失败，请重试") } } }
    }

    private fun showDialog(builder: AlertDialog.Builder): AlertDialog = showPreparedDialog(builder.create())

    /** Native dialog text must use the same width-based scaling as the surrounding UI. */
    private fun showPreparedDialog(dialog: AlertDialog, widthFraction: Float = .9f, height: Int = -2): AlertDialog {
        dialog.show()
        dialog.window?.setBackgroundDrawable(theme.card(dp(theme.dialogRadiusDp).toFloat()))
        for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.apply {
                setTextColor(theme.accent); textSize = 20f * scale
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                minHeight = dp(56); minWidth = dp(80)
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        }
        dialog.findViewById<TextView>(android.R.id.message)?.apply { setTextColor(theme.text); textSize = 17f * scale }
        dialog.listView?.apply {
            divider = null; cacheColorHint = theme.panel
            val original = adapter
            if (original != null && original !is DialogListAdapter) {
                // Replacing an adapter clears AbsListView's checked state; keep native choice behavior.
                val checked = checkedItemPositions?.clone()
                val selected = selectedItemPosition
                adapter = DialogListAdapter(original)
                if (checked != null) for (i in 0 until checked.size()) setItemChecked(checked.keyAt(i), checked.valueAt(i))
                if (selected >= 0) setSelection(selected)
            }
        }
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * widthFraction).toInt(), height)
        return dialog
    }

    private inner class DialogListAdapter(private val original: ListAdapter) : ListAdapter by original {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = original.getView(position, convertView, parent)
            val label = row as? TextView ?: row.findViewById<TextView>(android.R.id.text1)
            label?.apply {
                textSize = 20f * scale; setTextColor(theme.text)
                setSingleLine(false); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPaddingRelative(dp(20), dp(10), dp(20), dp(10))
                minimumHeight = dp(64)
            }
            row.minimumHeight = maxOf(row.minimumHeight, dp(64))
            row.layoutParams?.let { it.height = ViewGroup.LayoutParams.WRAP_CONTENT; row.layoutParams = it }
            return row
        }
    }
    private fun dialogBuilder(title: String): AlertDialog.Builder = AlertDialog.Builder(this, if (theme.light) android.R.style.Theme_Material_Light_Dialog_Alert else android.R.style.Theme_Material_Dialog_Alert).setCustomTitle(text(title, 23f, bold = true).apply { setPadding(dp(22), dp(21), dp(22), dp(17)) })
    private fun confirm(title: String, message: String, action: () -> Unit) { showDialog(dialogBuilder(title).setMessage(message).setNegativeButton("取消", null).setPositiveButton("确认") { _, _ -> action() }) }

    private fun trackMenu(track: Track, playlistId: Long?) {
        val favorite = repository.isFavorite(track.id)
        val remote = RemoteLibrary.isRemoteTrack(track)
        val matched = if (remote) null else repository.matchedLyrics(track.identity)
        val canEmbed = !remote && repository.canEmbedMp3(track)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("立即播放" to { play(listOf(track), track.id) })
        actions.add("加入歌单" to { addToPlaylistDialog(listOf(track.id)) })
        actions.add((if (favorite) "取消收藏" else "收藏歌曲") to { runOperation { repository.toggleFavorite(track.id) } })
        if (playlistId != null) {
            actions.add((if (playlistId == -1L) "移出收藏" else "移出歌单") to {
                runOperation {
                    if (playlistId == -1L) {
                        if (repository.isFavorite(track.id)) repository.toggleFavorite(track.id)
                    } else repository.removeFromPlaylist(playlistId, track.id)
                }
            })
        }
        if (!remote) {
            actions.add((if (matched == null) "搜索歌词" else "更换歌词") to { showLyricMatchDialog(track) })
            if (matched != null && canEmbed) {
                actions.add((if (matched.embeddedAt > 0L) "重新嵌入到 MP3" else "嵌入歌词到 MP3") to { embedMatchedLyrics(track) })
            }
            if (matched != null) {
                actions.add("移除匹配歌词" to {
                    confirm("移除匹配歌词？", "仅移除应用内为这首歌保存的匹配歌词；已写入 MP3 的歌词不会删除。") {
                        runOperation { repository.removeMatchedLyrics(track) }
                    }
                })
            }
        }
        showDialog(dialogBuilder(track.title).setItems(actions.map { it.first }.toTypedArray()) { _, which ->
            actions.getOrNull(which)?.second?.invoke()
        }.setNegativeButton("关闭", null))
    }

    private fun showLyricMatchDialog(track: Track) {
        if (RemoteLibrary.isRemoteTrack(track)) {
            toast("在线音乐库曲目请使用来源提供的歌词")
            return
        }
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        val settings = LyricMatchSettingsStore.read(prefs)
        if (settings.enabledProviders.isEmpty()) {
            toast("请先在 设置与主题 → 歌词源与匹配 中启用至少一个歌词源")
            return
        }
        lyricMatchDialog?.dismiss()
        lyricMatchDialog = LyricMatchDialog(
            activity = this,
            theme = theme,
            scale = scale,
            track = track,
            repository = repository,
            matched = repository.matchedLyrics(track.identity),
            canEmbedMp3 = repository.canEmbedMp3(track),
            settings = settings,
        ).also { it.show() }
    }

    private fun embedMatchedLyrics(track: Track) {
        work.execute {
            val result = runCatching { repository.embedMatchedLyricsToMp3(track) }
            main.post {
                if (isDestroyed) return@post
                result.onSuccess { outcome ->
                    toast(if (outcome.embedded) "歌词已写入 MP3 标签" else outcome.embedMessage ?: "写入 MP3 标签失败")
                }.onFailure { error -> toast(error.message ?: "写入 MP3 标签失败") }
            }
        }
    }

    private fun lyricSourceSettingsDialog() {
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        var settings = LyricMatchSettingsStore.read(prefs)
        fun save(next: LyricMatchSettings) {
            settings = next
            LyricMatchSettingsStore.write(prefs, next)
        }
        val holder = vertical().apply { setPadding(dp(22), 0, dp(22), dp(12)) }
        LyricProviderId.entries.forEach { provider ->
            val box = CheckBox(this).apply {
                text = provider.label + if (provider.experimental) "（实验性）" else ""
                textSize = 16f * scale
                setTextColor(theme.text)
                buttonTintList = ColorStateList.valueOf(theme.accent)
                isChecked = provider in settings.enabledProviders
                tag = "lyric_source_${provider.name}"
                setOnCheckedChangeListener { _, checked ->
                    val next = if (checked) settings.enabledProviders + provider else settings.enabledProviders - provider
                    save(settings.copy(enabledProviders = next))
                }
            }
            holder.addView(box)
            val note = when (provider) {
                LyricProviderId.NETEASE -> "music.163.com；支持逐字与翻译歌词。"
                LyricProviderId.KUGOU -> "kugou.com；提供同步 LRC 歌词。"
                LyricProviderId.LRCLIB -> "开放的 lrclib.net；请求会发送歌名与歌手。"
                LyricProviderId.QQ, LyricProviderId.KUWO -> "实验性来源，当前可能无结果或请求失败。"
            }
            holder.addView(text(note, 12f, theme.muted).apply {
                setPadding(dp(34), 0, 0, dp(10))
                setLineSpacing(dp(3).toFloat(), 1f)
            })
        }
        holder.addView(CheckBox(this).apply {
            text = "同时下载翻译歌词（如有）"
            textSize = 16f * scale
            setTextColor(theme.text)
            buttonTintList = ColorStateList.valueOf(theme.accent)
            isChecked = settings.includeTranslation
            tag = "lyric_include_translation"
            setOnCheckedChangeListener { _, checked -> save(settings.copy(includeTranslation = checked)) }
        })
        holder.addView(text("仅在手动搜索或应用歌词时联网，不发送曲库信息，不含遥测。关闭所有来源后无法搜索歌词。", 12f, theme.muted).apply {
            setPadding(0, dp(10), 0, dp(4))
            setLineSpacing(dp(4).toFloat(), 1f)
        })
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(holder) }
        showDialog(dialogBuilder("歌词源与匹配").setView(scroll).setNegativeButton("完成", null))
    }
    private fun editPlaylistName(playlist: UserPlaylist? = null, afterCreate: ((Long) -> Unit)? = null) {
        val input = EditText(this).apply { setText(playlist?.name.orEmpty()); hint = "例如：夜间驾驶"; textSize = 19f * scale; setTextColor(theme.text); setHintTextColor(theme.muted); setSingleLine(true); selectAll(); setPadding(dp(15), dp(12), dp(15), dp(12)); backgroundTintList = ColorStateList.valueOf(theme.accent) }
        val container = vertical().apply { setPadding(dp(20), 0, dp(20), dp(8)); addView(input) }
        val dialog = showDialog(dialogBuilder(if (playlist == null) "新建歌单" else "重命名歌单").setView(container).setNegativeButton("取消", null).setPositiveButton("保存", null))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isBlank()) { input.error = "请输入歌单名称"; return@setOnClickListener }
            if (name.length > 80) { input.error = "歌单名称最多 80 个字符"; return@setOnClickListener }
            dialog.dismiss()
            runOperation {
                if (playlist != null) repository.renamePlaylist(playlist.id, name)
                else {
                    val id = repository.createPlaylist(name)
                    main.post { selectedPlaylist = id; if (afterCreate != null) afterCreate(id) else if (page == 1) { library = repository.snapshot(); renderPage() } }
                }
            }
        }
    }
    private fun playlistMenu(playlist: UserPlaylist) {
        showDialog(dialogBuilder(playlist.name).setItems(arrayOf("重命名", "添加歌曲", "删除歌单")) { _, which ->
            when (which) {
                0 -> editPlaylistName(playlist)
                1 -> choosePlaylistSongs(playlist.id)
                2 -> confirm("删除歌单？", "“${playlist.name}”将被删除，音乐文件会保留。") { runOperation { repository.deletePlaylist(playlist.id) } }
            }
        }.setNegativeButton("取消", null))
    }
    private fun addToPlaylistDialog(ids: List<Long>) {
        val playlists = library.playlists
        if (playlists.isEmpty()) { editPlaylistName(afterCreate = { id -> runOperation { repository.addToPlaylist(id, ids) }; toast("已加入歌单") }); return }
        showDialog(dialogBuilder("加入歌单").setAdapter(PlaylistPickerAdapter(this, theme, scale, playlists)) { _, which ->
            if (which == playlists.size) editPlaylistName(afterCreate = { id -> runOperation { repository.addToPlaylist(id, ids) }; toast("已加入歌单") })
            else runOperation { repository.addToPlaylist(playlists[which].id, ids); main.post { toast("已加入“${playlists[which].name}”") } }
        }.setNegativeButton("取消", null))
    }
    private fun choosePlaylistSongs(id: Long) {
        if (library.tracks.isEmpty()) { toast("音乐库为空，请先添加音乐目录"); return }
        loadPlaylistTracks(id) { existing ->
            val tracks = library.tracks
            val chosen = mutableSetOf<Long>()
            val builder = dialogBuilder("添加歌曲").setMultiChoiceItems(tracks.map { "${it.title} · ${it.artist}${if (existing.any { e -> e.id == it.id }) "（已在歌单）" else ""}" }.toTypedArray(), BooleanArray(tracks.size)) { _, index, checked -> if (checked) chosen.add(tracks[index].id) else chosen.remove(tracks[index].id) }
                .setNegativeButton("取消", null).setPositiveButton("加入歌单") { _, _ -> if (chosen.isNotEmpty()) runOperation { repository.addToPlaylist(id, chosen.toList()) } }
            val dialog = showDialog(builder)
            dialog.window?.setLayout((resources.displayMetrics.widthPixels * .92f).toInt(), (resources.displayMetrics.heightPixels * .8f).toInt())
        }
    }

    private fun queueDialog() {
        if (state.queue.isEmpty()) { toast("播放队列为空，请先从音乐库播放歌曲"); return }
        val queue = state.queue.toList()
        val list = object : ListView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (resources.displayMetrics.heightPixels * .56f).toInt()
                val height = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) limit
                    else minOf(limit, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            }
        }.apply { divider = null; dividerHeight = dp(5); cacheColorHint = theme.panel }
        val title = if (theme == MusicTheme.TREASURY) "宝库" else "播放队列"
        val dialog = dialogBuilder("$title · ${queue.size} 首").setView(list).setNegativeButton("关闭", null).create()
        list.adapter = object : BaseAdapter() {
            override fun getCount() = queue.size
            override fun getItem(position: Int) = queue[position]
            override fun getItemId(position: Int) = queue[position].id
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = vertical().apply {
                setPadding(dp(20), dp(15), dp(20), dp(15)); minimumHeight = dp(70)
                addView(text("${if (position == state.queueIndex) "▶  " else ""}${queue[position].title}", 19f, if (position == state.queueIndex) theme.accent else theme.text, position == state.queueIndex))
                val track = queue[position]
                val credit = if (theme.hasSongSpectra) "${track.artist} · ${selectedSpectrum(track.id).shortLabel}" else track.artist
                addView(text(credit, 13f, theme.muted).apply { setPadding(0, dp(6), 0, 0) })
                ripple(this); setOnClickListener { if (queue[position].available) { playback.queueJump(position); dialog.dismiss() } else toast("此歌曲的来源未连接") }
            }
        }
        showPreparedDialog(dialog); list.setSelection(state.queueIndex)
    }

    private fun showFullscreenLyrics(show: Boolean) {
        if (fullscreenLyrics == show) return
        fullscreenLyrics = show
        renderPage()
    }

    private fun applyLyricFontSize() {
        fullscreenLyricsView?.setFontSizePercent(lyricsSettings.fontSizePercent)
        lyricViews.forEachIndexed { index, view ->
            view.textSize = (if (index == 1) 21f else 15f) * scale * lyricsSettings.fontScale
            view.layoutParams = view.layoutParams.apply { height = dp(33f * lyricsSettings.fontScale.coerceAtLeast(1f)) }
        }
        (lyricViews.firstOrNull()?.parent as? LinearLayout)?.let { preview ->
            val baseHeight = if (theme == MusicTheme.APPLE_MUSIC) 48f else 102f
            preview.layoutParams = preview.layoutParams.apply { height = dp(baseHeight * lyricsSettings.fontScale.coerceAtLeast(1f)) }
        }
    }

    private fun saveLyricsSettings(value: LyricsSettings) {
        lyricsSettings = value.normalized()
        val editor = getSharedPreferences("music_ui", MODE_PRIVATE).edit()
            .putInt("lyrics_font_percent", lyricsSettings.fontSizePercent)
        state.track?.id?.let { id ->
            if (lyricsSettings.timeOffsetMs == 0) editor.remove("lyrics_offset_$id")
            else editor.putInt("lyrics_offset_$id", lyricsSettings.timeOffsetMs)
        }
        editor.apply()
        applyLyricFontSize()
        lyricPosition = Int.MIN_VALUE
        refreshLyricsDialog?.invoke()
        updateLyrics()
    }

    private fun lyricsSettingsDialog() {
        if (lyricsDialog?.isShowing == true) return
        val holder = vertical().apply { setPadding(dp(22), 0, dp(22), dp(12)) }
        fun heading(label: String, value: TextView) = horizontal().apply {
            addView(text(label, 19f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(value)
        }
        fun controls(first: View, second: View) = horizontal().apply {
            addView(first, LinearLayout.LayoutParams(0, dp(49), 1f).apply { rightMargin = dp(12) })
            addView(second, LinearLayout.LayoutParams(0, dp(49), 1f))
        }
        val fontValue = text("", 19f, theme.accent, true).apply { tag = "lyrics_font_value" }
        holder.addView(heading("歌词字号", fontValue))
        holder.addView(text("所有主题共用，同时应用于预览和全屏歌词。", 13f, theme.muted).apply { setPadding(0, dp(8), 0, dp(14)) })
        val smaller = button("字号减小") {
            saveLyricsSettings(lyricsSettings.copy(fontSizePercent = lyricsSettings.fontSizePercent - LyricsSettings.FONT_STEP))
        }.apply { tag = "lyrics_font_smaller" }
        val larger = button("字号增大") {
            saveLyricsSettings(lyricsSettings.copy(fontSizePercent = lyricsSettings.fontSizePercent + LyricsSettings.FONT_STEP))
        }.apply { tag = "lyrics_font_larger" }
        holder.addView(controls(smaller, larger))
        holder.addView(space(25))
        val offsetValue = text("", 19f, theme.accent, true).apply { tag = "lyrics_offset_value" }
        holder.addView(heading("歌词时间", offsetValue))
        val song = text("", 14f, theme.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, 0) }
        holder.addView(song)
        val help = text("", 13f, theme.muted).apply {
            tag = "lyrics_offset_help"; setPadding(0, dp(8), 0, dp(14)); setLineSpacing(dp(4).toFloat(), 1f)
        }
        holder.addView(help)
        val earlier = button("提前 0.5 秒") {
            saveLyricsSettings(lyricsSettings.copy(timeOffsetMs = lyricsSettings.timeOffsetMs - LyricsSettings.OFFSET_STEP))
        }.apply { tag = "lyrics_earlier" }
        val later = button("延后 0.5 秒") {
            saveLyricsSettings(lyricsSettings.copy(timeOffsetMs = lyricsSettings.timeOffsetMs + LyricsSettings.OFFSET_STEP))
        }.apply { tag = "lyrics_later" }
        holder.addView(controls(earlier, later))
        holder.addView(space(20))
        holder.addView(button("恢复默认") { saveLyricsSettings(LyricsSettings()) }.apply { tag = "lyrics_reset" })
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(holder) }
        fun enable(view: View, value: Boolean) { view.isEnabled = value; view.alpha = if (value) 1f else .4f }
        refreshLyricsDialog = {
            fontValue.text = "${lyricsSettings.fontSizePercent}%"
            fontValue.contentDescription = "歌词字号 ${lyricsSettings.fontSizePercent}%"
            offsetValue.text = lyricsSettings.offsetLabel
            offsetValue.contentDescription = "歌词时间 ${lyricsSettings.offsetLabel}"
            song.text = state.track?.let { "当前歌曲：${it.title}" } ?: "尚未选择歌曲"
            help.text = when {
                state.track == null -> "选择带时间标签的歌曲后可调节歌词时间。"
                lyricsLoading -> "正在读取歌词，读取完成后可调节时间。"
                !lyrics.synced -> "当前为静态歌词或暂无歌词，无需调节时间。"
                else -> "仅对当前歌曲保存，范围 ±30 秒。\n歌词出现太早请延后，出现太晚请提前。"
            }
            enable(smaller, lyricsSettings.fontSizePercent > LyricsSettings.FONT_MIN)
            enable(larger, lyricsSettings.fontSizePercent < LyricsSettings.FONT_MAX)
            enable(earlier, lyrics.synced && !lyricsLoading && lyricsSettings.timeOffsetMs > LyricsSettings.OFFSET_MIN)
            enable(later, lyrics.synced && !lyricsLoading && lyricsSettings.timeOffsetMs < LyricsSettings.OFFSET_MAX)
        }
        refreshLyricsDialog?.invoke()
        lyricsDialog = showDialog(dialogBuilder("歌词设置").setView(scroll).setNegativeButton("完成", null)).apply {
            setOnDismissListener { lyricsDialog = null; refreshLyricsDialog = null }
        }
    }

    private fun lyricsStyleDialog() {
        val editor = LyricStyleEditor(this, theme, scale, lyricMode, selectedLyricAppearance)
        val dialog = dialogBuilder("歌词样式")
            .setView(editor)
            .setNegativeButton("取消", null)
            .setPositiveButton("应用") { _, _ ->
                if (editor.mode != lyricMode || editor.appearance != selectedLyricAppearance) {
                    lyricMode = editor.mode
                    selectedLyricAppearance = editor.appearance
                    val prefs = getSharedPreferences("music_ui", MODE_PRIVATE).edit()
                    prefs.putString("lyric_mode", lyricMode.name)
                    selectedLyricAppearance.save(prefs)
                    prefs.apply()
                    renderPage()
                }
            }.create()
        showPreparedDialog(dialog, .94f, (resources.displayMetrics.heightPixels * .90f).toInt())
    }

    private fun selectedSpectrum(trackId: Long? = state.track?.id): SpectrumStyle {
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        trackId?.let(theme::songSpectrumKey)?.let { key ->
            val saved = prefs.getString(key, null)
            if (saved != null) SpectrumStyle.entries.firstOrNull { it.name == saved }?.let { return it }
        }
        return theme.spectrumSelection(prefs.getString(theme.spectrumKey, null))
    }

    private fun spectrumStyleDialog() {
        // Capture the song now. Playback may advance while the picker is open.
        val song = state.track?.takeIf { theme.hasSongSpectra }
        val songKey = song?.let { theme.songSpectrumKey(it.id) }
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        val defaultStyle = selectedSpectrum(null)
        var pendingStyle = spectrumStyle
        val holder = vertical().apply { setPadding(dp(15), dp(4), dp(15), dp(15)) }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(holder) }

        val styleRows = HashMap<SpectrumStyle, View>()
        val styleChecks = HashMap<SpectrumStyle, IconView>()

        fun refreshSelection() {
            val rowRadius = dp(13).toFloat()
            styleRows.forEach { (style, row) ->
                val selected = style == pendingStyle
                row.background = if (selected) theme.card(rowRadius, true) else theme.control(rowRadius)
                styleChecks[style]?.apply {
                    icon = if (selected) "check" else "album"
                    tint = style.fixedPalette.accent
                }
            }
        }

        if (song != null) {
            holder.addView(text("应用到《${song.title}》 · 主题默认「${defaultStyle.shortLabel}」", 14f, theme.muted).apply {
                setPadding(dp(5), dp(4), dp(5), dp(6))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        val choices = when (theme) {
            MusicTheme.TREASURY -> SpectrumStyle.entries.sortedBy { !it.isTreasuryScene }
            MusicTheme.SABER -> SpectrumStyle.entries.sortedBy { !it.isSaberScene }
            else -> SpectrumStyle.entries
        }
        choices.forEach { style ->
            val section = when (style) {
                SpectrumStyle.SPRING -> "四季"
                SpectrumStyle.LED_EQUALIZER -> "经典频谱"
                SpectrumStyle.LYRA_DYNAMIC -> "LyraFlow 演唱会"
                SpectrumStyle.BLADE_RIDGE -> "无限剑制"
                SpectrumStyle.TREASURY_GATES -> "王之财宝"
                SpectrumStyle.SABER_LIGHT -> "誓约胜利"
                else -> null
            }
            if (section != null) {
                holder.addView(text(section, 19f, bold = true).apply {
                    setPadding(dp(5), dp(if (style == choices.first()) 4 else 14), dp(5), dp(8))
                })
            }
            val palette = style.fixedPalette
            val row = horizontal().apply {
                val rowRadius = dp(13).toFloat()
                background = if (pendingStyle == style) theme.card(rowRadius, true) else theme.control(rowRadius)
                minimumHeight = dp(74); setPadding(dp(10), dp(8), dp(10), dp(8))
                addView(
                    SpectrumPreviewView(this@MainActivity, style, palette, scale),
                    LinearLayout.LayoutParams(dp(84), dp(54)),
                )
                addView(vertical().apply {
                    setPadding(dp(13), 0, dp(8), 0)
                    addView(text(style.label, 18f, theme.text, true))
                    addView(text(style.description, 12f, theme.muted).apply { setPadding(0, dp(5), 0, 0) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                val check = IconView(this@MainActivity, if (pendingStyle == style) "check" else "album", palette.accent)
                addView(check, LinearLayout.LayoutParams(dp(30), dp(30)))
                styleRows[style] = this
                styleChecks[style] = check
                ripple(this)
                tag = "spectrum_style_${style.name}"
                contentDescription = "频谱样式：${style.label}"
                setOnClickListener {
                    pendingStyle = style
                    refreshSelection()
                }
            }
            holder.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }

        fun save(asDefault: Boolean) {
            prefs.edit().apply {
                if (asDefault || songKey == null) putString(theme.spectrumKey, pendingStyle.name)
                if (songKey != null) {
                    if (asDefault || pendingStyle == defaultStyle) remove(songKey)
                    else putString(songKey, pendingStyle.name)
                }
            }.apply()
            val active = selectedSpectrum()
            if (active != spectrumStyle) {
                spectrumStyle = active
                renderPage()
            }
        }
        val builder = dialogBuilder("频谱动效")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("应用") { _, _ -> save(false) }
        if (songKey != null) builder.setNeutralButton("设为默认") { _, _ -> save(true) }
        val dialog = builder.create()
        showPreparedDialog(dialog, .93f, (resources.displayMetrics.heightPixels * .88f).toInt())
    }

    private fun performanceSettings() = vertical().apply {
        val updates = mutableListOf<() -> Unit>()
        val columns = if (resources.displayMetrics.widthPixels >= dp(460)) 2 else 1
        for (pair in PerformanceMode.entries.chunked(columns)) {
            val line = horizontal()
            for ((i, profile) in pair.withIndex()) {
                val indicator = IconView(this@MainActivity, "check", theme.accent)
                val choice = horizontal().apply {
                    minimumHeight = dp(74)
                    setPadding(dp(13), dp(9), dp(10), dp(9))
                    addView(vertical().apply {
                        addView(text(profile.label, 18f, theme.text, true))
                        addView(text(profile.summary, 13f, theme.muted).apply { setPadding(0, dp(5), 0, 0) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(indicator, LinearLayout.LayoutParams(dp(29), dp(29)))
                    ripple(this)
                    tag = "performance_${profile.name}"
                    contentDescription = "性能档位：${profile.label}"
                    setOnClickListener {
                        if (selectedPerformanceMode != profile) {
                            VisualClock.policy.mode = profile
                            getSharedPreferences("music_ui", MODE_PRIVATE).edit()
                                .putString(PerformanceMode.KEY, profile.name).apply()
                            ledStage?.refreshPerformance()
                            updates.forEach { refresh -> refresh() }
                        }
                    }
                }
                updates += {
                    val selected = selectedPerformanceMode == profile
                    choice.isSelected = selected
                    choice.background = GradientDrawable().apply {
                        cornerRadius = dp(13).toFloat()
                        setColor(if (selected) blend(theme.panel, theme.accent, .15f)
                            else blend(theme.panel, theme.text, .055f))
                        if (selected) setStroke(dp(2), theme.accent)
                    }
                    indicator.visibility = if (selected) View.VISIBLE else View.INVISIBLE
                }
                line.addView(choice, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i == 1) leftMargin = dp(8)
                })
            }
            addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        updates.forEach { refresh -> refresh() }
        addView(text("仅调整播放动效，音质不变。设备过热时自动降帧。", 13f, theme.muted)
            .apply { setPadding(dp(4), 0, dp(4), dp(4)) })
    }

    private fun settingsDialog() {
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        val center = SettingsCenter(this, theme, scale)
        val holder = center.body
        val dialog = dialogBuilder("设置与主题").setView(center).setNegativeButton("关闭", null).create()
        center.section("性能", "性能档位")
        holder.addView(performanceSettings())

        center.section("主题", "播放器主题")
        val columns = if (resources.displayMetrics.widthPixels >= dp(530)) 2 else 1
        var row = horizontal()
        MusicTheme.entries.forEachIndexed { index, option ->
            if (index % columns == 0) {
                if (index > 0) row = horizontal()
                holder.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            val preview = horizontal().apply {
                val rowRadius = dp(if (option.flatChrome) 16 else 13).toFloat()
                background = when {
                    theme == option -> option.card(rowRadius, true)
                    option == MusicTheme.APPLE_MUSIC -> GradientDrawable().apply {
                        cornerRadius = rowRadius; setColor(blend(option.panel, option.text, .04f))
                    }
                    option == MusicTheme.AURORA -> option.card(rowRadius)
                    else -> option.control(rowRadius)
                }
                minimumHeight = dp(84)
                setPadding(dp(9), dp(9), dp(7), dp(9))
                isSelected = theme == option
                val sample = FrameLayout(this@MainActivity).apply { background = option.backdrop() }
                when (option.playerArtwork) {
                    PlayerArtworkStyle.APPLE -> {
                        sample.background = AppleMusicBackdrop()
                        sample.addView(CoverView(this@MainActivity, option), FrameLayout.LayoutParams(dp(47), dp(47), Gravity.CENTER))
                    }
                    PlayerArtworkStyle.CASSETTE -> sample.addView(
                        CassetteView(this@MainActivity).apply { title = ""; progress = .35f }, FrameLayout.LayoutParams(-1, -1))
                    PlayerArtworkStyle.VINYL -> sample.addView(
                        RecordView(this@MainActivity).apply { this.theme = option }, FrameLayout.LayoutParams(-1, -1))
                    PlayerArtworkStyle.FUTURE -> sample.addView(
                        if (option.hasPoster) posterView(option, preview = true)
                        else FutureArtworkView(this@MainActivity, option, orbitalMode, trailColor, true),
                        FrameLayout.LayoutParams(-1, -1))
                    PlayerArtworkStyle.FLAT_COVER -> sample.addView(
                        CoverView(this@MainActivity, option, 14f), FrameLayout.LayoutParams(dp(47), dp(47), Gravity.CENTER))
                }
                addView(sample, LinearLayout.LayoutParams(dp(62), dp(58)))
                addView(vertical().apply {
                    setPadding(dp(9), 0, 0, 0)
                    addView(text(option.label, 16f, option.text, true))
                    addView(text(option.description, 12f, option.muted).apply { setPadding(0, dp(4), 0, 0) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (theme == option) addView(IconView(this@MainActivity, "check", option.accent),
                    LinearLayout.LayoutParams(dp(25), dp(25)))
                ripple(this); contentDescription = "主题：${option.label}"; tag = "theme_${option.name}"
                setOnClickListener {
                    dialog.dismiss()
                    if (theme != option) {
                        theme = option
                        spectrumStyle = selectedSpectrum()
                        prefs.edit().putString("theme", option.name).apply()
                        buildShell()
                        toast("已切换为${option.label}")
                    }
                }
            }
            row.addView(preview, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index % columns != 0) leftMargin = dp(8)
            })
        }
        if (theme == MusicTheme.ORBITAL) {
            center.options("orbital_mode", "仪表模式", OrbitalMode.entries.map { it to it.label }, orbitalMode) {
                orbitalMode = it
                prefs.edit().putString("orbital_mode", it.name).apply()
                dialog.dismiss()
                renderPage()
            }
        } else if (theme == MusicTheme.TRAILS) {
            center.options("trail_color", "光轨颜色", TrailColor.entries.map { it to it.label }, trailColor) {
                trailColor = it
                prefs.edit().putString("trail_color", it.name).apply()
                dialog.dismiss()
                renderPage()
            }
        }
        center.note("主题即时应用。星舰仪表和霓虹光轨可在选中后单独设置表盘与配色。")

        center.section("界面", "界面与操作")
        center.options("ui_button_style", "按钮风格",
            listOf("AUTO" to "跟随主题", "MINIMAL" to "极简", "FILLED" to "实色"),
            prefs.getString("ui_button_style", "AUTO") ?: "AUTO") { style ->
            prefs.edit().putString("ui_button_style", style).apply()
            applyInterfaceSettings()
        }
        center.options("ui_scale_percent", "界面缩放",
            listOf(90 to "90%", 100 to "100%", 110 to "110%"),
            prefs.getInt("ui_scale_percent", 100)) { percent ->
            dialog.dismiss()
            prefs.edit().putInt("ui_scale_percent", percent).apply()
            applyInterfaceSettings()
        }
        center.options("immersive_seconds", "沉浸模式",
            listOf(0 to "常显", 5 to "5 秒", 10 to "10 秒", 15 to "15 秒", 30 to "30 秒"),
            prefs.getInt("immersive_seconds", 0)) { seconds ->
            prefs.edit().putInt("immersive_seconds", seconds).apply()
            applyInterfaceSettings()
        }
        center.note("全屏歌词播放时，控件会在所选时间后隐藏。轻触屏幕可再次显示。")

        center.section("歌词", "歌词与频谱")
        center.entry("lyrics", "歌词样式", "${lyricMode.label} · ${selectedLyricAppearance.font.label} · ${selectedLyricAppearance.ink.label}") {
            dialog.dismiss()
            lyricsStyleDialog()
        }
        center.entry("spectrum", "频谱样式", spectrumStyle.label) {
            dialog.dismiss()
            spectrumStyleDialog()
        }
        center.entry("settings", "歌词设置", "字号 ${lyricsSettings.fontSizePercent}% · 歌词时间 ${lyricsSettings.offsetLabel}") {
            dialog.dismiss()
            lyricsSettingsDialog()
        }
        val matchSettings = LyricMatchSettingsStore.read(prefs)
        center.entry("search", "歌词源与匹配", "${matchSettings.summary} · 翻译${if (matchSettings.includeTranslation) "开" else "关"}") {
            dialog.dismiss()
            lyricSourceSettingsDialog()
        }

        center.section("来源", "音乐库与扫描")
        center.entry("folder", "音乐来源管理",
            "${library.sources.count { it.available }} 个可用来源 · ${library.tracks.count { it.available }} 首可用歌曲") {
            dialog.dismiss()
            switchPage(2)
        }
        center.entry("refresh", "扫描设置", "全部扫描、刷新在线库或取消扫描") {
            dialog.dismiss()
            val sources = library.sources
            if (sources.isEmpty()) {
                showDialog(dialogBuilder("扫描设置")
                    .setMessage("添加音乐目录后会自动扫描其中的歌曲。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("添加目录") { _, _ -> switchPage(2); chooseDirectory() })
            } else {
                val actions = mutableListOf("全部扫描")
                for (source in sources) {
                    val action = when (source.status) {
                        SourceStatus.SCANNING -> if (source.kind == SourceKind.REMOTE) "取消刷新" else "取消扫描"
                        SourceStatus.PERMISSION_REQUIRED, SourceStatus.AUTH_REQUIRED ->
                            if (source.kind == SourceKind.REMOTE) "更新令牌" else "重新授权"
                        SourceStatus.OFFLINE -> if (source.kind == SourceKind.REMOTE) "刷新在线库" else "查看离线来源"
                        else -> if (source.kind == SourceKind.REMOTE) "刷新列表" else "重新扫描"
                    }
                    actions += "$action · ${source.name}"
                }
                showDialog(dialogBuilder("扫描设置").setItems(actions.toTypedArray()) { _, index ->
                    switchPage(2)
                    if (index == 0) {
                        runOperation { repository.scanAll() }
                        return@setItems
                    }
                    val source = sources[index - 1]
                    when {
                        source.status == SourceStatus.SCANNING -> runOperation { repository.cancelScan(source.id) }
                        source.kind == SourceKind.REMOTE && (source.status == SourceStatus.PERMISSION_REQUIRED || source.status == SourceStatus.AUTH_REQUIRED) -> showRemoteSourceDialog(source)
                        source.status == SourceStatus.PERMISSION_REQUIRED -> chooseDirectory(source.id)
                        source.kind == SourceKind.REMOTE -> runOperation { repository.scanSource(source.id) }
                        source.status == SourceStatus.OFFLINE -> Unit
                        else -> runOperation { repository.scanSource(source.id) }
                    }
                }.setNegativeButton("取消", null))
            }
        }

        center.section("车机", "车机集成")
        val media = getSharedPreferences("flyme_media", MODE_PRIVATE)
        val supported = DirectInstrumentBridge.isSupported(this)
        val mediaStatus = center.note("").apply { tag = "settings_media_status" }
        val instrumentStatus = center.note("").apply { tag = "settings_instrument_status" }
        fun refreshVehicleStatus() {
            val status = media.getString("status", null) ?: "尚未连接，请播放一首歌曲"
            mediaStatus.text = "媒体中心  ·  $status"
            val instrument = when {
                !supported -> "当前设备不支持仪表兼容模式"
                !DirectInstrumentBridge.isEnabled(this) -> "兼容模式已关闭"
                else -> media.getString("instrumentStatus", null) ?: "已开启，等待播放"
            }
            instrumentStatus.text = "仪表  ·  $instrument"
        }
        refreshVehicleStatus()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "status" || key == "instrumentStatus") refreshVehicleStatus()
        }
        media.registerOnSharedPreferenceChangeListener(listener)
        dialog.setOnDismissListener { media.unregisterOnSharedPreferenceChangeListener(listener) }
        if (supported) {
            holder.addView(CheckBox(this).apply {
                text = "仪表显示兼容模式（试验）"
                textSize = 17f * scale
                minimumHeight = dp(52)
                setTextColor(theme.text)
                buttonTintList = ColorStateList.valueOf(theme.accent)
                isChecked = DirectInstrumentBridge.isEnabled(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    DirectInstrumentBridge.setEnabled(this@MainActivity, checked)
                    refreshVehicleStatus()
                    toast(if (checked) "已开启，请播放歌曲并观察仪表" else "已关闭仪表显示兼容模式")
                }
            })
            center.note("尝试显示歌名、封面和进度。切换其他播放器时停止发送。")
        }
        center.entry("player", "车机媒体诊断", "查看注册、播放控制和进度上报记录") {
            dialog.dismiss()
            showFlymeDiagnostics()
        }
        center.section("关于", "关于本地音乐")
        center.note("本地音乐  ${BuildConfig.VERSION_NAME}  ·  构建 ${BuildConfig.VERSION_CODE}\nAndroid ${Build.VERSION.RELEASE}  ·  ${Build.MODEL}")
            .tag = "settings_version"
        center.entry("refresh", "检查更新", prefs.getString("update_last_status", null) ?: "通过更新清单检查新版本") {
            dialog.dismiss()
            showUpdateDialog()
        }.tag = "settings_update"
        holder.addView(CheckBox(this).apply {
            text = "启动时自动检查更新"
            textSize = 17f * scale
            minimumHeight = dp(52)
            setTextColor(theme.text)
            buttonTintList = ColorStateList.valueOf(theme.accent)
            isChecked = prefs.getBoolean("update_auto_check", true)
            tag = "settings_auto_update"
            contentDescription = "启动时自动检查更新"
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("update_auto_check", checked).apply()
                toast(if (checked) "已开启启动时自动检查更新" else "已关闭自动检查更新")
            }
        })
        center.note("仅访问更新清单和安装包地址检查与下载更新，不发送曲库或播放数据；关闭后不发起网络请求。")
        holder.addView(space(16))
        showPreparedDialog(dialog, .93f, (resources.displayMetrics.heightPixels * .88f).toInt())
    }

    private fun maybeCheckUpdateOnStart() {
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        if (!prefs.getBoolean("update_auto_check", true)) return
        val now = System.currentTimeMillis()
        val last = prefs.getLong("update_last_check_ms", 0L)
        if (last > 0L && now - last < updateCheckIntervalMs) return
        prefs.edit().putLong("update_last_check_ms", now).apply()
        updates.checkForUpdate { result ->
            if (isDestroyed || isFinishing) return@checkForUpdate
            when (result) {
                is UpdateManager.CheckResult.Available -> {
                    prefs.edit().putString("update_last_status", "发现新版本 ${result.release.versionName}").apply()
                    if (result.release.forceUpdate) {
                        if (updateDialog?.isShowing != true) showUpdateDialog()
                    } else if (updateDialog?.isShowing != true) {
                        toast("发现新版本 ${result.release.versionName}，可在设置中检查更新")
                    }
                }
                is UpdateManager.CheckResult.UpToDate ->
                    prefs.edit().putString("update_last_status", "已是最新版本").apply()
                is UpdateManager.CheckResult.Failure ->
                    prefs.edit().putString("update_last_status", "检查更新失败：${result.message}").apply()
            }
        }
    }

    private fun retryPendingUpdateInstall() {
        val file = pendingUpdateFile ?: return
        if (!packageManager.canRequestPackageInstalls()) return
        pendingUpdateFile = null
        updateDialogStatus?.text = "已获得授权，正在打开系统安装界面…"
        updates.install(file) { result ->
            if (isDestroyed || isFinishing) return@install
            when (result) {
                UpdateManager.InstallResult.Started ->
                    updateDialogStatus?.text = "已打开系统安装界面，请按提示完成安装。"
                UpdateManager.InstallResult.NeedsPermission -> pendingUpdateFile = file
                is UpdateManager.InstallResult.Failure -> {
                    updateDialogStatus?.text = "无法安装更新：${result.message}"
                    toast("无法安装更新：${result.message}")
                }
            }
        }
    }

    private fun dialogUpdateAction(label: String?, action: (() -> Unit)?) {
        val dialog = updateDialog ?: return
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE) ?: return
        if (label == null || action == null) {
            button.visibility = View.GONE
        } else {
            button.text = label
            button.visibility = View.VISIBLE
            button.setOnClickListener { action() }
        }
    }

    private fun showUpdateDialog() {
        if (updateDialog?.isShowing == true) return
        val container = vertical().apply { setPadding(dp(20), dp(6), dp(20), dp(8)) }
        val status = text("正在检查更新…", 17f, theme.text).apply {
            tag = "update_status"
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            tag = "update_progress"
            progressTintList = ColorStateList.valueOf(theme.accent)
        }
        container.addView(status, LinearLayout.LayoutParams(-1, -2))
        container.addView(progress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val dialog = showDialog(dialogBuilder("检查更新").setView(container).setNegativeButton("关闭", null).setPositiveButton("重试", null))
        updateDialog = dialog
        updateDialogStatus = status
        updateDialogProgress = progress
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.visibility = View.GONE
        dialog.setOnDismissListener {
            if (updateDialog === dialog) {
                updateDialog = null
                updateDialogStatus = null
                updateDialogProgress = null
                pendingUpdateFile = null
            }
        }
        startUpdateCheck()
    }

    private fun startUpdateCheck() {
        if (updateDialog?.isShowing != true) return
        val status = updateDialogStatus ?: return
        val prefs = getSharedPreferences("music_ui", MODE_PRIVATE)
        status.text = "正在检查更新…"
        updateDialogProgress?.visibility = View.GONE
        dialogUpdateAction(null, null)
        updateDialog?.setCancelable(true)
        updateDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
            visibility = View.VISIBLE
            isEnabled = true
        }
        updates.checkForUpdate { result ->
            if (isDestroyed || isFinishing || updateDialog?.isShowing != true) return@checkForUpdate
            when (result) {
                is UpdateManager.CheckResult.Available -> {
                    prefs.edit().putString("update_last_status", "发现新版本 ${result.release.versionName}").apply()
                    val size = UpdateLogic.formatSize(result.release.apkSize)
                    val notes = result.release.notes.take(1200).ifBlank { "暂无更新说明" }
                    val tail = if (result.release.forceUpdate) {
                        "此版本为强制更新，请完成更新后继续使用。"
                    } else {
                        "安装更新会关闭应用并中断当前播放；更新后播放队列恢复为暂停。"
                    }
                    status.text = "发现新版本 ${result.release.versionName}\n当前版本 ${BuildConfig.VERSION_NAME}" +
                        (if (size.isNotEmpty()) " · $size" else "") +
                        "\n\n$notes\n\n$tail"
                    if (result.release.forceUpdate) {
                        updateDialog?.setCancelable(false)
                        updateDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.visibility = View.GONE
                    }
                    dialogUpdateAction("下载并安装") { startUpdateDownload(result.release) }
                }
                is UpdateManager.CheckResult.UpToDate -> {
                    prefs.edit().putString("update_last_status", "已是最新版本").apply()
                    status.text = "当前已是最新版本（${BuildConfig.VERSION_NAME}）"
                    dialogUpdateAction("重新检查") { startUpdateCheck() }
                }
                is UpdateManager.CheckResult.Failure -> {
                    prefs.edit().putString("update_last_status", "检查更新失败：${result.message}").apply()
                    status.text = "检查更新失败：${result.message}"
                    dialogUpdateAction("重试") { startUpdateCheck() }
                }
            }
        }
    }

    private fun startUpdateDownload(release: UpdateRelease) {
        if (updateDialog?.isShowing != true) return
        val status = updateDialogStatus ?: return
        val progress = updateDialogProgress
        progress?.visibility = View.VISIBLE
        progress?.progress = 0
        status.text = "正在下载 ${release.versionName}…\n0%"
        dialogUpdateAction(null, null)
        updateDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false
        updates.downloadUpdate(release, { percent ->
            if (!isDestroyed && updateDialog?.isShowing == true) {
                updateDialogProgress?.progress = percent
                updateDialogStatus?.text = "正在下载 ${release.versionName}…\n$percent%"
            }
        }) { result ->
            if (isDestroyed || isFinishing || updateDialog?.isShowing != true) return@downloadUpdate
            updateDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = true
            when (result) {
                is UpdateManager.DownloadResult.Ready -> {
                    updateDialogProgress?.visibility = View.GONE
                    startUpdateInstall(result.file)
                }
                is UpdateManager.DownloadResult.Failure -> {
                    updateDialogProgress?.visibility = View.GONE
                    status.text = "下载失败：${result.message}"
                    dialogUpdateAction("重试") { startUpdateDownload(release) }
                }
            }
        }
    }

    private fun startUpdateInstall(file: File) {
        val status = updateDialogStatus ?: return
        if (updateDialog?.isShowing != true) return
        status.text = "正在准备安装…"
        dialogUpdateAction(null, null)
        updateDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false
        updates.install(file) { result ->
            if (isDestroyed || isFinishing) return@install
            updateDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = true
            when (result) {
                UpdateManager.InstallResult.Started -> {
                    status.text = "已打开系统安装界面，请按提示完成安装。"
                    dialogUpdateAction(null, null)
                }
                UpdateManager.InstallResult.NeedsPermission -> {
                    pendingUpdateFile = file
                    status.text = "需要允许“本地音乐”安装未知应用。授权后返回本应用继续安装。"
                    dialogUpdateAction("去授权") {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                        }.onFailure { toast("无法打开安装权限设置，请手动在系统设置中授权") }
                    }
                }
                is UpdateManager.InstallResult.Failure -> {
                    status.text = "无法安装更新：${result.message}"
                    dialogUpdateAction("重试安装") { startUpdateInstall(file) }
                }
            }
        }
    }

    private fun showFlymeDiagnostics() {
        val report = FlymeMediaBridge.diagnostic(this)
        showDialog(dialogBuilder("车机媒体诊断").setMessage(report)
            .setNegativeButton("关闭", null)
            .setNeutralButton("刷新") { _, _ -> showFlymeDiagnostics() }
            .setPositiveButton("复制信息") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(
                    android.content.ClipData.newPlainText("本地音乐车机媒体诊断", report))
                toast("诊断信息已复制")
            })
    }

    }
