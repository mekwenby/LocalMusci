package com.mek.carmusic

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** UI actions use production views and SAF-indexed audio; fixtures live only in the test APK. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MusicUiDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val captureScreenshots get() = InstrumentationRegistry.getArguments().getString("captureScreenshots", "true") != "false"
    private val repository get() = (context.applicationContext as MusicApplication).repository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var activity: MainActivity? = null
    private var lastSeekDiagnostic = "none"
    private var nightPlaylist = -1L
    private var weekendPlaylist = -1L
    private var usbSource = -1L
    private var mp3 = -1L
    private val themeVariants = listOf(
        MusicTheme.MINIMAL to "01-minimal-dark", MusicTheme.RETRO to "02-retro-vinyl",
        MusicTheme.AURORA to "03-aurora-glass", MusicTheme.WARM to "04-warm-light",
        MusicTheme.APPLE_MUSIC to "05-apple-music",
    )

    @Before fun seedRealDocumentsAndPlaylists() {
        context.stopService(Intent(context, PlaybackService::class.java))
        SystemClock.sleep(250)
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.snapshot().playlists.forEach { repository.deletePlaylist(it.id) }
        repository.tracksForPlaylist(-1L).forEach { if (repository.isFavorite(it.id)) repository.toggleFavorite(it.id) }
        repository.saveQueue(SavedQueue())
        call("reset")
        val primary = repository.addSource(tree("primary:Music"))
        usbSource = repository.addSource(tree("USB:Music"))
        await("six real audio fixtures to be indexed") {
            val snapshot = repository.snapshot()
            snapshot.sources.find { it.id == primary }?.let { it.status == SourceStatus.READY && it.songCount == 3 && it.scannedAt > 0 } == true &&
                snapshot.sources.find { it.id == usbSource }?.let { it.status == SourceStatus.READY && it.songCount == 3 && it.scannedAt > 0 } == true &&
                snapshot.tracks.size == 6
        }
        val tracks = repository.snapshot().tracks
        mp3 = tracks.single { it.fileName == "晚风.mp3" }.id
        nightPlaylist = repository.createPlaylist("夜间驾驶")
        weekendPlaylist = repository.createPlaylist("周末出发")
        repository.addToPlaylist(nightPlaylist, tracks.filter { it.fileName in setOf("晚风.mp3", "沿途.m4a") }.map { it.id })
        repository.addToPlaylist(weekendPlaylist, tracks.filter { it.fileName in setOf("微光.flac", "雨后.ogg") }.map { it.id })
        tracks.forEach { if (repository.isFavorite(it.id)) repository.toggleFavorite(it.id) }
        repository.toggleFavorite(mp3)
        context.getSharedPreferences("music_ui", 0).edit().clear().putString("theme", MusicTheme.MINIMAL.name).putInt("page", 0).commit()
    }

    @After fun stopFixturePlayback() {
        scenario?.let { active ->
            runCatching { edit { activity -> if (activity.playbackState.isPlaying) findTag(activity.window.decorView, "播放或暂停")?.performClick() } }
            active.close()
        }
        scenario = null
        activity = null
        call("reconnect", "USB:Music")
        repository.refreshSourceAvailability()
        context.stopService(Intent(context, PlaybackService::class.java))
    }

    @Test fun librarySortChoicesAndBothDirectionsWorkInAllFiveThemes() {
        seedSongSortStatistics()
        launch()
        val ascendingFiles = mapOf(
            SongSort.NAME to listOf("慢慢.wav", "晚风.mp3", "微光.flac", "沿途.m4a", "夜航.aac", "雨后.ogg"),
            SongSort.ADDED_TIME to listOf("夜航.aac", "慢慢.wav", "沿途.m4a", "雨后.ogg", "晚风.mp3", "微光.flac"),
            SongSort.PLAY_COUNT to listOf("微光.flac", "晚风.mp3", "夜航.aac", "雨后.ogg", "沿途.m4a", "慢慢.wav"),
        )
        themeVariants.forEach { (theme, _) ->
            nav(2)
            selectTheme(theme)
            nav(0)
            setQuery("")
            clickTag("歌曲")
            SongSort.entries.forEach { sort ->
                selectLibrarySort(sort)
                val defaultAscending = sort == SongSort.NAME
                assertEquals("${theme.name} ${sort.name} uses its default direction", defaultAscending,
                    read { it.selectedSongSort.ascending })
                val files = ascendingFiles.getValue(sort)
                assertLibrarySongOrder(if (defaultAscending) files else files.reversed())
                reverseLibrarySort()
                assertLibrarySongOrder(if (defaultAscending) files.reversed() else files)
                selectLibrarySort(sort)
                assertEquals("${theme.name} reselecting ${sort.name} keeps its direction", !defaultAscending,
                    read { it.selectedSongSort.ascending })
                assertLibrarySongOrder(if (defaultAscending) files.reversed() else files)
                val prefs = context.getSharedPreferences("music_ui", 0)
                assertEquals(sort.name, prefs.getString("library_sort", null))
                assertEquals(!defaultAscending, prefs.getBoolean("library_sort_ascending", defaultAscending))
                assertFalse("changing sort starts no playback", playback().isPlaying)
                assertTrue("changing sort creates no playback queue", playback().queue.isEmpty())
            }
        }
    }

    @Test fun librarySortSurvivesSearchGroupsAndRestartAndCountUpdatesPreserveQueue() {
        seedSongSortStatistics()
        val descendingCountFiles = listOf("慢慢.wav", "沿途.m4a", "雨后.ogg", "夜航.aac", "晚风.mp3", "微光.flac")
        val artistFiles = repository.snapshot().tracks.filter { it.artist == "林屿" }.map { it.fileName }.toSet()
        assertTrue("fixture artist has multiple songs", artistFiles.size >= 2)
        launch()
        nav(0)
        selectLibrarySort(SongSort.PLAY_COUNT)
        setQuery("林屿")
        assertLibrarySongOrder(descendingCountFiles.filter { it in artistFiles })
        reverseLibrarySort()
        assertLibrarySongOrder(descendingCountFiles.reversed().filter { it in artistFiles })
        clickTag("歌手")
        assertFalse("artist group list hides song sort", read { findTag(it.window.decorView, "歌曲排序")?.isShown == true })
        clickTag("group_1_林屿")
        assertLibrarySongOrder(descendingCountFiles.reversed().filter { it in artistFiles })
        selectLibrarySort(SongSort.ADDED_TIME)
        assertLibrarySongOrder(listOf("微光.flac", "晚风.mp3", "雨后.ogg", "沿途.m4a", "慢慢.wav", "夜航.aac").filter { it in artistFiles })

        setQuery("城市夜航")
        clickTag("专辑")
        assertFalse("album group list hides song sort", read { findTag(it.window.decorView, "歌曲排序")?.isShown == true })
        clickTag("group_2_城市夜航")
        val albumFiles = repository.snapshot().tracks.filter { it.album == "城市夜航" }.map { it.fileName }.toSet()
        assertTrue("fixture album contains multiple songs", albumFiles.size >= 2)
        selectLibrarySort(SongSort.PLAY_COUNT)
        assertLibrarySongOrder(descendingCountFiles.filter { it in albumFiles })
        reverseLibrarySort()
        assertLibrarySongOrder(descendingCountFiles.reversed().filter { it in albumFiles })
        scenario!!.recreate()
        await("recreated Activity restores sort inside a searched album group") {
            read {
                it.playbackState.connected && it.selectedCategory == 2 && it.searchQuery == "城市夜航" &&
                    it.selectedSongSort == SongSortSettings(SongSort.PLAY_COUNT, true)
            }
        }
        assertLibrarySongOrder(descendingCountFiles.reversed().filter { it in albumFiles })
        setQuery("")
        clickTag("歌曲")
        assertLibrarySongOrder(descendingCountFiles.reversed())
        reverseLibrarySort()
        assertLibrarySongOrder(descendingCountFiles)

        scenario!!.close()
        scenario = null
        activity = null
        launch()
        nav(0)
        assertEquals("fresh Activity reads sort preferences", SongSortSettings(SongSort.PLAY_COUNT, false),
            read { it.selectedSongSort })
        assertLibrarySongOrder(descendingCountFiles)

        // Starting a row takes a snapshot of the displayed order for the playback queue.
        edit { activity -> findList(activity.window.decorView)!!.setSelectionFromTop(4, 0) }
        clickTag("track_$mp3")
        await("sorted library row starts real playback") { playback().track?.id == mp3 && playback().isPlaying }
        await("real playback activation persists its count") { repository.resolveTrack(mp3)?.playCount == 3L }
        val queue = playback().queue.map { it.id }
        assertEquals(descendingCountFiles.map { file -> repository.snapshot().tracks.single { it.fileName == file }.id }, queue)
        selectLibrarySort(SongSort.NAME)
        assertEquals("changing sort preserves the active queue", queue, playback().queue.map { it.id })
        assertTrue("changing sort preserves active playback", playback().isPlaying)
        selectLibrarySort(SongSort.PLAY_COUNT)
        assertEquals("returning to count sort preserves the active queue", queue, playback().queue.map { it.id })
        assertTrue("returning to count sort preserves active playback", playback().isPlaying)
        nav(3)
        clickTag("播放或暂停")
        await("pause before observing a repository count update") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        val pausedPosition = playback().positionMs
        nav(0)
        val promoted = repository.snapshot().tracks.single { it.fileName == "微光.flac" }
        repeat(7) { repository.recordPlay(promoted.id) }
        await("background play-count updates reach library snapshot") { repository.resolveTrack(promoted.id)?.playCount == 8L }
        assertLibrarySongOrder(listOf("微光.flac", "慢慢.wav", "沿途.m4a", "雨后.ogg", "晚风.mp3", "夜航.aac"))
        assertEquals("count updates preserve playback queue order", queue, playback().queue.map { it.id })
        assertEquals(mp3, playback().track?.id)
        assertFalse("count updates preserve pause", playback().isPlaying)
        assertTrue("count updates preserve playback progress", abs(playback().positionMs - pausedPosition) < 100)
        assertEquals(SongSortSettings(SongSort.PLAY_COUNT, false), read { it.selectedSongSort })
    }

    @Test fun searchCategoriesAndPlaylistEditingUseActualViewCallbacks() {
        launch()
        nav(0)
        setQuery("晚风")
        assertEquals(1, read { findList(it.window.decorView)?.adapter?.count })
        assertTrue(read { collectText(it.window.decorView).any { text -> text == "晚风" } })
        setQuery("林屿")
        val matched = repository.snapshot().tracks.filter { "${it.title}\n${it.artist}\n${it.album}\n${it.fileName}".contains("林屿") }
        assertEquals(matched.size, read { findList(it.window.decorView)?.adapter?.count })
        clickTag("歌手")
        assertEquals(1, read { it.selectedCategory })
        clickTag("group_1_林屿")
        assertTrue(read { findList(it.window.decorView)?.adapter?.count ?: 0 } >= 2)
        setQuery("城市夜航")
        clickTag("专辑")
        assertEquals(2, read { it.selectedCategory })
        clickTag("group_2_城市夜航")
        assertTrue(read { collectText(it.window.decorView).contains("晚风") })
        setQuery("")
        clickTag("歌曲")
        assertEquals(6, read { findList(it.window.decorView)?.adapter?.count })

        nav(1)
        clickTag("新建歌单")
        setDialogInput("测试歌单")
        clickNodeText("保存")
        await("playlist creation") { repository.snapshot().playlists.any { it.name == "测试歌单" } }
        val playlist = repository.snapshot().playlists.single { it.name == "测试歌单" }
        await("new playlist selected") { read { it.selectedPlaylistId == playlist.id } }
        clickTag("添加歌曲")
        clickNodeText("晚风 · 林屿", startsWith = true)
        clickNodeText("沿途 · 许禾", startsWith = true)
        clickNodeText("加入歌单")
        await("chosen music saved to playlist") { repository.tracksForPlaylist(playlist.id).size == 2 }
        clickTag("歌单设置")
        clickNodeText("重命名")
        setDialogInput("出发前的歌")
        clickNodeText("保存")
        await("playlist rename") { repository.snapshot().playlists.any { it.id == playlist.id && it.name == "出发前的歌" } }
        clickTag("歌单设置")
        clickNodeText("删除歌单")
        clickNodeText("确认")
        await("playlist deletion") { repository.snapshot().playlists.none { it.id == playlist.id } }
        assertEquals(6, repository.snapshot().tracks.size)
    }

    @Test fun carDialogMenusAndCloseButtonsUseAppScaleInAllFiveThemes() {
        val metrics = context.resources.displayMetrics
        val output = captureDirectory("dialog-scaling-${metrics.densityDpi}")
        val measurements = JSONArray()
        val screenshots = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before testing dialog dimensions") { !playback().isPlaying }
        val queue = playback().queue.map { it.id }
        val extraTrack = repository.snapshot().tracks.single { it.fileName == "微光.flac" }

        themeVariants.forEach { (theme, prefix) ->
            nav(2)
            selectTheme(theme)
            clickTag("设置与主题")
            awaitNode { it.text?.toString() == "设置与主题" }
            measurements.put(assertScaledDialogText(theme, "theme-close", "关闭", minimumHeight = 56, minimumWidth = 80))
            screenshots.put(capture(output, "$prefix-01-theme-picker.png", theme.name, 2, requireMainFocus = false))
            clickNodeText("关闭")
            await("theme picker closes") { read { it.window.decorView.hasWindowFocus() } }

            nav(1)
            clickPlaylist(nightPlaylist)
            clickTag("歌单设置")
            listOf("重命名", "添加歌曲", "删除歌单").forEach { label ->
                measurements.put(assertScaledDialogText(theme, "playlist-menu", label, minimumHeight = 64))
            }
            measurements.put(assertScaledDialogText(theme, "playlist-cancel", "取消", minimumHeight = 56, minimumWidth = 80))
            screenshots.put(capture(output, "$prefix-02-playlist-menu.png", theme.name, 1, requireMainFocus = false))

            clickNodeText("重命名")
            measurements.put(assertScaledDialogText(theme, "rename-save", "保存", minimumHeight = 56, minimumWidth = 80))
            measurements.put(assertScaledDialogText(theme, "rename-cancel", "取消", minimumHeight = 56, minimumWidth = 80))
            clickNodeText("取消")
            await("cancel rename returns to playlist") { read { it.window.decorView.hasWindowFocus() } }
            assertEquals("cancel rename preserves playlist name", "夜间驾驶",
                repository.snapshot().playlists.single { it.id == nightPlaylist }.name)

            clickTag("歌单设置")
            clickNodeText("删除歌单")
            measurements.put(assertScaledDialogText(theme, "delete-confirm", "确认", minimumHeight = 56, minimumWidth = 80))
            clickNodeText("取消")
            await("cancel deletion returns to playlist") { read { it.window.decorView.hasWindowFocus() } }
            assertTrue("cancel deletion preserves playlist", repository.snapshot().playlists.any { it.id == nightPlaylist })

            clickTag("歌单设置")
            clickNodeText("添加歌曲")
            measurements.put(assertScaledDialogText(theme, "multi-choice-row", "微光 · ", minimumHeight = 64, startsWith = true))
            measurements.put(assertScaledDialogText(theme, "multi-choice-save", "加入歌单", minimumHeight = 56, minimumWidth = 80))
            assertFalse("new song starts unchecked", awaitNode { it.text?.toString()?.startsWith("微光 · ") == true }.isChecked)
            clickNodeText("微光 · ", startsWith = true)
            await("scaled multi-choice row checks") { awaitNode { it.text?.toString()?.startsWith("微光 · ") == true }.isChecked }
            clickNodeText("微光 · ", startsWith = true)
            await("scaled multi-choice row unchecks") { !awaitNode { it.text?.toString()?.startsWith("微光 · ") == true }.isChecked }
            clickNodeText("微光 · ", startsWith = true)
            screenshots.put(capture(output, "$prefix-03-add-songs.png", theme.name, 1, requireMainFocus = false))
            clickNodeText("加入歌单")
            await("checked song added through real dialog callback") { repository.tracksForPlaylist(nightPlaylist).any { it.id == extraTrack.id } }
            repository.removeFromPlaylist(nightPlaylist, extraTrack.id)
            await("test fixture playlist restored") { repository.tracksForPlaylist(nightPlaylist).size == 2 }

            clickTag("晚风的操作")
            listOf("立即播放", "加入歌单", "取消收藏", "移出歌单").forEach { label ->
                measurements.put(assertScaledDialogText(theme, "track-menu", label, minimumHeight = 64))
            }
            measurements.put(assertScaledDialogText(theme, "track-close", "关闭", minimumHeight = 56, minimumWidth = 80))
            clickNodeText("加入歌单")
            measurements.put(assertScaledDialogText(theme, "playlist-chooser", "夜间驾驶", minimumHeight = 80,
                touchTargetTag = "playlist_choice_$nightPlaylist"))
            measurements.put(assertScaledDialogText(theme, "playlist-chooser-new", "＋ 新建歌单", minimumHeight = 80,
                touchTargetTag = "playlist_choice_new"))
            clickNodeText("取消")
            await("playlist chooser closes") { read { it.window.decorView.hasWindowFocus() } }

            nav(3)
            clickTag(queueTag(theme))
            measurements.put(assertScaledDialogText(theme, "queue-close", "关闭", minimumHeight = 56, minimumWidth = 80))
            screenshots.put(capture(output, "$prefix-04-queue.png", theme.name, 3, requireMainFocus = false))
            clickNodeText("关闭")
            await("queue closes") { read { it.window.decorView.hasWindowFocus() } }
            assertEquals("dialog actions preserve playback queue", queue, playback().queue.map { it.id })
            assertEquals(mp3, playback().track?.id)
            assertFalse("dialog actions preserve paused playback", playback().isPlaying)
        }
        if (captureScreenshots) File(output, "dialog-scaling-report.json").writeText(JSONObject()
            .put("source", "Production Android TextViews measured through the public WindowInspector API")
            .put("densityDpi", metrics.densityDpi).put("widthPixels", metrics.widthPixels)
            .put("fontScale", context.resources.configuration.fontScale)
            .put("themes", themeVariants.size).put("measurements", measurements).put("screenshots", screenshots).toString(2))
    }

    @Test fun playbackRecordThemeAndPageSelectionSurviveRealUiChangesAndRecreation() {
        launch()
        playMp3FromLibrary()
        nav(2); selectTheme(MusicTheme.RETRO); nav(3)
        await("rotating record") { read { (findTag(it.window.decorView, "vinyl_record") as? RecordView)?.recordAngle ?: 0f } > 1f }
        seekThroughAccessibility(6_000)
        clickTag("播放或暂停")
        await("pause") { !playback().isPlaying }
        // Use a distinct target: Android legitimately rejects a no-op progress action.
        seekThroughAccessibility(7_000)
        await("LRC current lyric displayed at frozen seek position") { read { collectText(it.window.decorView).contains("把今天轻轻唱给你听") } }
        val pausedAngle = read { (findTag(it.window.decorView, "vinyl_record") as RecordView).recordAngle }
        SystemClock.sleep(400)
        assertEquals(pausedAngle, read { (findTag(it.window.decorView, "vinyl_record") as RecordView).recordAngle }, .02f)
        clickTag("播放或暂停")
        await("resume") { playback().isPlaying }
        val oldRecord = read { findTag(it.window.decorView, "vinyl_record") as RecordView }
        nav(2)
        val offPageAngle = ui { oldRecord.recordAngle }
        SystemClock.sleep(400)
        assertEquals(offPageAngle, ui { oldRecord.recordAngle }, .02f)
        assertTrue(playback().isPlaying)

        nav(1); clickPlaylist(nightPlaylist)
        val before = playback()
        nav(2); selectTheme(MusicTheme.AURORA)
        assertTrue(playback().isPlaying)
        assertEquals(before.track?.id, playback().track?.id)
        assertEquals(before.queue.map { it.id }, playback().queue.map { it.id })
        assertTrue(playback().positionMs >= before.positionMs)
        nav(1); assertEquals(nightPlaylist, read { it.selectedPlaylistId })
        nav(0); setQuery("林屿"); clickTag("歌手")
        val beforeRecreate = playback()
        scenario!!.recreate()
        await("Activity recreation with saved page and query") { read { it.displayedPage == 0 && it.searchQuery == "林屿" && it.selectedCategory == 1 && it.selectedTheme == MusicTheme.AURORA } }
        await("controller reconnect after Activity recreation") { playback().connected }
        assertEquals(beforeRecreate.track?.id, playback().track?.id)
        assertEquals(beforeRecreate.queue.map { it.id }, playback().queue.map { it.id })
        assertTrue(playback().isPlaying)
        nav(1); assertEquals(nightPlaylist, read { it.selectedPlaylistId })
    }

    @Test fun legacyThemeControlsAndPlaylistCardsStayAlignedAndQueueFitsContent() {
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before checking legacy layouts") { !playback().isPlaying }
        assertEquals("filtered library playback creates a short queue", 1, playback().queue.size)

        themeVariants.filter { it.first != MusicTheme.APPLE_MUSIC }.forEach { (theme, _) ->
            nav(2)
            selectTheme(theme)
            nav(3)
            val transportTags = listOf("切换播放模式", "上一首", "播放或暂停", "下一首", "收藏当前歌曲")
            await("${theme.name} transport controls laid out") {
                read { activity ->
                    val controls = findTag(activity.window.decorView, "transport_controls")
                    controls?.isShown == true && controls.height > 0 &&
                        transportTags.all { (findTag(controls, it)?.height ?: 0) > 0 }
                }
            }
            read { activity ->
                val controls = findTag(activity.window.decorView, "transport_controls")!!
                val centers = transportTags.map { tag ->
                    val button = findTag(controls, tag)!!
                    val origin = IntArray(2).also { button.getLocationOnScreen(it) }
                    origin[1] + button.height / 2f
                }
                assertTrue("${theme.name} transport buttons share one center line: $centers",
                    centers.maxOrNull()!! - centers.minOrNull()!! <= 2f)
            }

            nav(1)
            clickPlaylist(nightPlaylist)
            verifyPlaylistPreview()
            val playlistTags = listOf("playlist_-1", "playlist_$nightPlaylist", "playlist_$weekendPlaylist")
            await("${theme.name} playlist cards laid out") {
                read { activity -> playlistTags.all { tag ->
                    val tile = findTag(activity.window.decorView, tag) as? ViewGroup
                    tile != null && tile.height > 0 && tile.getChildAt(0).height > 0
                } }
            }
            read { activity ->
                val tiles = playlistTags.map { findTag(activity.window.decorView, it) as ViewGroup }
                val covers = tiles.map { it.getChildAt(0) as CoverView }
                fun edges(view: View): Pair<Int, Int> {
                    val origin = IntArray(2).also { view.getLocationOnScreen(it) }
                    return origin[1] to origin[1] + view.height
                }
                val cardEdges = tiles.map(::edges)
                val coverEdges = covers.map(::edges)
                assertEquals("${theme.name} playlist cards have aligned top and bottom edges", 1, cardEdges.distinct().size)
                assertEquals("${theme.name} playlist covers have aligned top and bottom edges", 1, coverEdges.distinct().size)
                assertEquals("${theme.name} playlist covers have equal width", 1, covers.map { it.width }.distinct().size)
            }

            nav(3)
            clickTag("队列")
            var queueBounds: Rect? = null
            await("${theme.name} short queue window visible") {
                queueBounds = instrumentation.uiAutomation.windows.firstNotNullOfOrNull { window ->
                    val root = window.root ?: return@firstNotNullOfOrNull null
                    if (root.packageName?.toString() == context.packageName &&
                        findNode(root) { it.text?.toString() == "播放队列 · 1 首" } != null)
                        Rect().also { window.getBoundsInScreen(it) }
                    else null
                }
                queueBounds?.let { it.height() > 0 } == true && read { !it.window.decorView.hasWindowFocus() }
            }
            val bounds = queueBounds!!
            assertTrue("${theme.name} one-song queue fits its content: $bounds",
                bounds.height() <= context.resources.displayMetrics.heightPixels / 2)
            clickNodeText("关闭")
            await("${theme.name} queue closes and restores the player") {
                read { it.displayedPage == 3 && it.window.decorView.hasWindowFocus() }
            }
            assertFalse("${theme.name} layout inspection preserves paused music", playback().isPlaying)
            assertEquals(mp3, playback().track?.id)
        }
    }

    @Test fun appleMusicThemeKeepsPlaybackAndSupportsAlbumCoverLyricsSeekAndRecreation() {
        val output = captureDirectory("apple-music-update")
        if (captureScreenshots) output.listFiles()?.filter { it.extension == "png" || it.name == "screenshot-manifest.json" }?.forEach { it.delete() }
        val captured = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(2)
        val beforeTheme = playback()
        selectTheme(MusicTheme.APPLE_MUSIC)
        assertTrue("theme selection preserves active playback", playback().isPlaying)
        assertEquals(beforeTheme.track?.id, playback().track?.id)
        val savedQueue = beforeTheme.queue.map { it.id }
        assertEquals(savedQueue, playback().queue.map { it.id })
        assertTrue("theme selection preserves advancing progress", playback().positionMs >= beforeTheme.positionMs)
        nav(0)
        captured.put(capture(output, "01-apple-music-library.png", MusicTheme.APPLE_MUSIC.name, 0))

        nav(3)
        assertSquareAlbumCover()
        val cover = read { findTag(it.window.decorView, "album_cover") as CoverView }
        SystemClock.sleep(400)
        assertEquals("album cover stays still during playback", 0f, ui { cover.rotation }, .001f)
        assertTrue(playback().isPlaying)
        clickTag("播放或暂停")
        await("Apple Music player pauses") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        clickTag("收藏当前歌曲")
        await("Apple Music favorite control removes favorite") { !repository.isFavorite(mp3) }
        clickTag("收藏当前歌曲")
        await("Apple Music favorite control restores favorite") { repository.isFavorite(mp3) }

        clickTag("album_artwork")
        awaitFullscreenLyrics()
        awaitCurrentLyric(1, "把今天轻轻唱给你听")
        assertEquals(LyricInk.ICE.active, read { (findTag(it.window.decorView, "lyric_line_1") as TextView).currentTextColor })
        clickLyricLine(2)
        await("Apple Music lyric tap seeks while paused") { !playback().isPlaying && abs(playback().positionMs - 8_200) < 500 }
        awaitCurrentLyric(2, "让心事慢慢落在云里")
        scenario!!.recreate()
        await("Apple Music theme and fullscreen lyrics survive recreation") {
            read { it.selectedTheme == MusicTheme.APPLE_MUSIC && it.fullscreenLyricsVisible && it.playbackState.connected }
        }
        awaitFullscreenLyrics()
        awaitCurrentLyric(2, "让心事慢慢落在云里")
        assertFalse("recreation preserves paused playback", playback().isPlaying)
        assertEquals(mp3, playback().track?.id)
        assertEquals(savedQueue, playback().queue.map { it.id })
        assertTrue(abs(playback().positionMs - 8_200) < 500)
        captured.put(capture(output, "02-apple-music-fullscreen-lyrics.png", MusicTheme.APPLE_MUSIC.name, 3).put("mode", "fullscreen-lyrics"))

        clickTag("返回唱片")
        assertSquareAlbumCover()
        dragPlaybackProgress(24_000)
        await("Apple Music visible current lyric follows touch seek") {
            read { activity ->
                val preview = findTag(activity.window.decorView, "lyrics_preview") as? ViewGroup
                val current = preview?.getChildAt(1) as? TextView
                current?.isShown == true && current.text.toString() == "把今天轻轻唱给你听"
            }
        }
        assertFalse(playback().isPlaying)
        assertEquals(savedQueue, playback().queue.map { it.id })
        instrumentation.waitForIdleSync()
        SystemClock.sleep(150)
        captured.put(capture(output, "03-apple-music-album-cover.png", MusicTheme.APPLE_MUSIC.name, 3).put("mode", "album-cover"))
        clickTag("播放或暂停")
        await("Apple Music player resumes after recreation and seeking") { playback().isPlaying }
        clickTag("album_artwork")
        awaitFullscreenLyrics()
        assertTrue("opening lyrics keeps playback active", playback().isPlaying)
        edit { it.onBackPressed() }
        assertSquareAlbumCover()
        assertTrue("system back from lyrics keeps playback active", playback().isPlaying)
        val manifest = JSONObject().put("source", "Android UiAutomation screenshots of production native views")
            .put("themes", 1).put("screenshots", captured)
        if (captureScreenshots) File(output, "screenshot-manifest.json").writeText(manifest.toString(2))
    }

    @Test fun uiCapturesAllThemes() {
        val output = captureDirectory("ui2")
        val captures = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("freeze the MP3 before comparing pages") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        await("paused lyric position") { abs(playback().positionMs - 6_000) < 500 }
        nav(0)
        setQuery("")
        clickTag("歌曲")
        nav(1)
        clickPlaylist(nightPlaylist)
        val pages = listOf("library", "playlists", "sources", "player", "fullscreen")
        for (theme in MusicTheme.entries) {
            nav(2)
            selectTheme(theme)
            val prefix = "${(theme.ordinal + 1).toString().padStart(2, '0')}-${theme.name.lowercase()}"
            for ((index, name) in pages.withIndex()) {
                if (index == 4) openFullscreenLyrics() else nav(index)
                when (index) {
                    0 -> await("library contains all six tracks") { read { it.displayedTrackIds.size == 6 } }
                    1 -> verifyPlaylistPreview()
                    2 -> await("source actions visible") {
                        read { findTag(it.window.decorView, "全部扫描")?.isShown == true }
                    }
                    3 -> awaitPreviewLyric("把今天轻轻唱给你听")
                    4 -> awaitCurrentLyric(1, "把今天轻轻唱给你听")
                }
                assertEquals(theme, read { it.selectedTheme })
                assertFalse("switching to $theme/$name resumed music", playback().isPlaying)
                assertEquals(mp3, playback().track?.id)
                captures.put(capture(output, "$prefix-0${index + 1}-$name.png", theme.name, minOf(3, index))
                    .put("mode", name))
            }
            clickTag("返回唱片")
            if (theme == MusicTheme.APPLE_MUSIC) clickTag("收起播放器")
            await("left fullscreen for $theme") { read { findTag(it.window.decorView, "nav_2")?.isShown == true } }
        }
        assertEquals(MusicTheme.entries.size * 5, captures.length())
        if (captureScreenshots) {
            val manifest = JSONObject().put("themes", MusicTheme.entries.size)
                .put("pagesPerTheme", pages.size).put("screenshots", captures)
            File(output, "screenshot-manifest.json").writeText(manifest.toString(2))
        }
    }

    @Test fun cityArtworkFillsPlayer() {
        val output = captureDirectory("city-coverage")
        context.getSharedPreferences("music_ui", 0).edit().putString("theme", MusicTheme.CITY.name).commit()
        launch()
        assertEquals(MusicTheme.CITY, read { it.selectedTheme })
        capture(output, "library.png", MusicTheme.CITY.name, 0)
        playMp3FromLibrary()
        nav(3)
        await("city skyline reaches the top of the window") {
            read {
                val art = findTag(it.window.decorView, "future_artwork") ?: return@read false
                val location = IntArray(2)
                art.getLocationInWindow(location)
                art.isShown && art.height > 0 && location[1] == 0
            }
        }
        capture(output, "player.png", MusicTheme.CITY.name, 3)
        openFullscreenLyrics()
        capture(output, "fullscreen.png", MusicTheme.CITY.name, 3)

        // An opaque root background would hide gaps in a composited screenshot. Draw the
        // plate over transparency at both extremes of the player's available aspect ratio.
        val city = CyberCityArtwork(context)
        val frame = SpectrumFrame()
        for ((w, h) in listOf(360 to 560, 480 to 320, 720 to 248)) {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                city.resize(w, h)
                city.draw(Canvas(bitmap), frame, null, 0f)
                val row = IntArray(w)
                for (y in intArrayOf(0, h / 8, h / 3)) {
                    bitmap.getPixels(row, 0, w, 0, y, w, 1)
                    assertTrue("City sky gap at ${w}x$h row $y", row.all { it ushr 24 == 255 })
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun bladeWorldPairsSpectrumAndKeepsIndependentChoices() {
        val output = captureDirectory("blade-world")
        val theme = MusicTheme.BLADE_WORLD
        val ridge = SpectrumStyle.BLADE_RIDGE
        val field = SpectrumStyle.BLADE_FIELD
        val original = SpectrumStyle.LYRA_ROCK
        val custom = SpectrumStyle.BLADE_PROJECTION
        val prefs = context.getSharedPreferences("music_ui", 0)
        prefs.edit().putString("spectrum_style", original.name).putString("lyric_mode", LyricMode.SCROLL.name).commit()
        assertFalse(prefs.contains("blade_world_spectrum_style"))
        assertEquals(12, MusicTheme.entries.size)
        assertEquals("无限剑制", theme.label)
        launch()
        nav(2)
        selectTheme(theme)
        assertEquals(ridge, read { it.selectedSpectrumStyle })
        assertEquals(original.name, prefs.getString("spectrum_style", null))
        clickTag("设置与主题")
        clickNodeDescription("前往播放器主题")
        assertTrue(visibleDescription("主题：${theme.label}").isSelected)
        capture(output, "theme-picker.png", theme.name, 2, requireMainFocus = false)
        clickNodeText("关闭")

        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before inspecting the player") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        val queue = playback().queue.map { it.id }
        nav(0)
        setQuery("")
        await("all songs in the themed library") { read { it.displayedTrackIds.size == 6 } }
        capture(output, "library.png", theme.name, 0)
        nav(3)
        awaitPreviewLyric("把今天轻轻唱给你听")
        fun verifyControls() {
            val controls = listOf("播放或暂停", "上一首", "下一首", "收藏当前歌曲", "切换播放模式", "playback_seek")
            await("visible and enabled playback controls") {
                read { activity ->
                    controls.all { tag ->
                        val view = findTag(activity.window.decorView, tag)
                        view != null && view.isShown && view.isEnabled && view.getGlobalVisibleRect(Rect())
                    }
                }
            }
        }
        verifyControls()
        capture(output, "player.png", theme.name, 3)
        openFullscreenLyrics()
        awaitCurrentLyric(1, "把今天轻轻唱给你听")
        assertEquals(ridge, read { it.ledStageStyle })
        clickTag("播放或暂停")
        for (style in listOf(ridge, SpectrumStyle.BLADE_GEAR, field, custom)) {
            if (style != ridge) {
                applySpectrumStyle(style)
                assertEquals(style.name, prefs.getString("blade_world_spectrum_style", null))
                assertEquals(original.name, prefs.getString("spectrum_style", null))
            }
            await("live ${style.name} behind the lyrics") {
                read { it.playbackState.isPlaying && it.ledSpectrumHasSignal && it.ledStageStyle == style &&
                    it.selectedLyricMode == LyricMode.SCROLL }
            }
            verifyControls()
            capture(output, "${style.name.lowercase()}.png", theme.name, 3)
        }
        applyLyricMode(LyricMode.SPECTRUM_ONLY)
        await("paired spectrum expands without lyrics") {
            read { it.ledStageStyle == custom && it.ledSpectrumHasSignal && findTag(it.window.decorView, "lyrics_hidden") != null }
        }
        verifyControls()
        capture(output, "solo.png", theme.name, 3)
        clickTag("播放或暂停")
        await("solo transport pauses the song") { !playback().isPlaying }
        clickTag("全屏频谱样式")
        awaitNode { it.text?.toString() == theme.label }
        clickNodeDescription("频谱样式：${field.label}")
        capture(output, "spectrum-picker.png", theme.name, 3, requireMainFocus = false)
        clickNodeText("取消")

        await("dismiss spectrum picker without changing the style") { read { it.window.decorView.hasWindowFocus() } }
        assertEquals(custom, read { it.ledStageStyle })
        assertEquals(custom.name, prefs.getString("blade_world_spectrum_style", null))
        assertEquals(original.name, prefs.getString("spectrum_style", null))
        scenario!!.recreate()
        awaitFullscreenLyrics()
        assertEquals(custom, read { it.ledStageStyle })
        fun switchFullscreenTheme(next: MusicTheme, expected: SpectrumStyle) {
            clickTag("全屏歌词主题")
            clickNodeDescription("主题：${next.label}")
            await("restore ${expected.name} on ${next.name}") {
                read { it.selectedTheme == next && it.selectedSpectrumStyle == expected && it.ledStageStyle == expected }
            }
            assertEquals(LyricMode.SPECTRUM_ONLY, read { it.selectedLyricMode })
        }
        switchFullscreenTheme(MusicTheme.MINIMAL, original)
        applySpectrumStyle(field)
        assertEquals(field.name, prefs.getString("spectrum_style", null))
        assertEquals(custom.name, prefs.getString("blade_world_spectrum_style", null))
        switchFullscreenTheme(theme, custom)
        scenario!!.close()
        scenario = null
        activity = null
        launch()
        assertEquals(theme, read { it.selectedTheme })
        assertEquals(custom, read { it.selectedSpectrumStyle })
        nav(3)
        openFullscreenLyrics()
        switchFullscreenTheme(MusicTheme.MINIMAL, field)
        assertEquals(queue, playback().queue.map { it.id })
        assertEquals(mp3, playback().track?.id)
        assertFalse("theme changes and restarts preserve pause", playback().isPlaying)
    }

    @Test fun treasuryRemembersTheAppliedSceneForEachSongAcrossThemeChangesAndRecreation() {
        val theme = MusicTheme.TREASURY
        val gates = SpectrumStyle.TREASURY_GATES
        val chain = SpectrumStyle.TREASURY_CHAIN
        val rift = SpectrumStyle.TREASURY_RIFT
        val original = SpectrumStyle.LYRA_ROCK
        val blade = SpectrumStyle.BLADE_PROJECTION
        val prefs = context.getSharedPreferences("music_ui", 0)
        prefs.edit().putString("spectrum_style", original.name)
            .putString("blade_world_spectrum_style", blade.name).commit()
        assertEquals("王之财宝", theme.label)
        launch()
        nav(2)
        selectTheme(theme)
        assertEquals(gates, read { it.selectedSpectrumStyle })

        fun expectScene(expected: SpectrumStyle) = expectThemeScene(theme, expected)
        openSongForScene("晚风.mp3")
        expectScene(gates)
        applySpectrumStyle(chain)
        expectScene(chain)
        clickTag("返回唱片")
        clickTag(queueTag(theme))
        awaitNode { it.text?.toString() == "宝库 · 1 首" }
        awaitNode { it.text?.toString()?.endsWith(" · 天之锁") == true }
        clickNodeText("关闭")
        await("treasury queue dismissed") { read { it.window.decorView.hasWindowFocus() } }
        openSongForScene("慢慢.wav")
        expectScene(gates)
        applySpectrumStyle(rift)
        expectScene(rift)
        clickTag("返回唱片")
        openSongForScene("晚风.mp3")
        expectScene(chain)
        clickTag("全屏频谱样式")
        clickNodeDescription("频谱样式：${gates.label}")
        clickNodeText("取消")
        await("spectrum dialog dismissed") { read { it.window.decorView.hasWindowFocus() } }
        expectScene(chain)
        switchSceneTheme(MusicTheme.BLADE_WORLD, blade)
        switchSceneTheme(MusicTheme.MINIMAL, original)
        switchSceneTheme(theme, chain)
        scenario!!.recreate()
        await("original track reconnected") { playback().connected && playback().track?.id == mp3 }
        awaitFullscreenLyrics()
        expectScene(chain)
        clickTag("返回唱片")
        openSongForScene("慢慢.wav")
        expectScene(rift)
        assertEquals(original.name, prefs.getString("spectrum_style", null))
        assertEquals(blade.name, prefs.getString("blade_world_spectrum_style", null))
    }

    @Test fun saberScenesCenterVerticalAndScrollingLyricsBetweenHeaderAndProgress() {
        verifyCenteredLyrics(MusicTheme.SABER, listOf(SpectrumStyle.SABER_LIGHT,
            SpectrumStyle.SABER_WIND, SpectrumStyle.SABER_AVALON))
    }

    @Test fun treasuryScenesCenterVerticalAndScrollingLyricsBetweenHeaderAndProgress() {
        verifyCenteredLyrics(MusicTheme.TREASURY, listOf(SpectrumStyle.TREASURY_GATES,
            SpectrumStyle.TREASURY_CHAIN, SpectrumStyle.TREASURY_RIFT))
    }

    private fun verifyCenteredLyrics(theme: MusicTheme, scenes: List<SpectrumStyle>) {
        context.getSharedPreferences("music_ui", 0).edit()
            .putString("theme", theme.name)
            .putString("lyric_mode", LyricMode.VERTICAL.name).commit()
        launch()
        assertEquals(theme, read { it.selectedTheme })
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause for lyric positioning") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        val line = "把今天轻轻唱给你听"
        awaitPreviewLyric(line)
        openFullscreenLyrics()

        val styles = listOf(SpectrumStyle.SPRING) + scenes
        for (mode in listOf(LyricMode.VERTICAL, LyricMode.SCROLL)) {
            if (read { it.selectedLyricMode } != mode) applyLyricMode(mode)
            for (style in styles) {
                applySpectrumStyle(style)
                expectThemeScene(theme, style)
                if (mode == LyricMode.SCROLL) awaitCurrentLyric(1, line)
                else await("vertical verse loaded for $style") { read { line in it.visibleLyricLines } }

                // Edge-to-edge and inset stages have different origins. The active-line anchor
                // uses window coordinates, so measure both control rows in the same window.
                val xy = IntArray(2)
                val anchor = FloatArray(3)
                await("$mode lyrics centered between the header and progress row on $style", 5_000) {
                    read { activity ->
                        val root = activity.window.decorView
                        val header = findTag(root, "fullscreen_album_cover")?.parent as? View ?: return@read false
                        val progress = findTag(root, "playback_seek")?.parent as? View ?: return@read false
                        val lyrics = findTag(root, "fullscreen_lyrics") as? FullscreenLyricsView ?: return@read false
                        if (!lyrics.isLaidOut || !lyrics.readActiveLineAnchor(anchor)) return@read false
                        header.getLocationInWindow(xy)
                        val top = xy[1] + header.height
                        progress.getLocationInWindow(xy)
                        val bottom = xy[1]
                        lyrics.getLocationInWindow(xy)
                        bottom > top && abs(xy[1] - top) <= 2 && abs(xy[1] + lyrics.height - bottom) <= 2 &&
                            abs(anchor[0] - (top + bottom) * .5f) <= 3f * root.resources.displayMetrics.density
                    }
                }
            }
        }
    }

    @Test fun saberAndTreasuryKeepSeparateDefaultsAndPerSongScenes() {
        val saber = MusicTheme.SABER
        val treasury = MusicTheme.TREASURY
        val light = SpectrumStyle.SABER_LIGHT
        val wind = SpectrumStyle.SABER_WIND
        val avalon = SpectrumStyle.SABER_AVALON
        val chain = SpectrumStyle.TREASURY_CHAIN
        val rift = SpectrumStyle.TREASURY_RIFT
        assertEquals("誓约胜利", saber.label)
        launch()
        nav(2)
        selectTheme(saber)
        openSongForScene("晚风.mp3")
        expectThemeScene(saber, light)
        applySpectrumStyle(wind, asDefault = true)
        applySpectrumStyle(avalon)
        expectThemeScene(saber, avalon)
        switchSceneTheme(treasury, SpectrumStyle.TREASURY_GATES)
        applySpectrumStyle(chain, asDefault = true)
        applySpectrumStyle(rift)
        switchSceneTheme(saber, avalon)
        clickTag("返回唱片")
        clickTag("队列")
        awaitNode { it.text?.toString() == "播放队列 · 1 首" }
        clickNodeText("关闭")
        await("Saber queue dismissed") { read { it.window.decorView.hasWindowFocus() } }

        openSongForScene("慢慢.wav")
        expectThemeScene(saber, wind)
        switchSceneTheme(treasury, chain)
        switchSceneTheme(saber, wind)
        clickTag("返回唱片")
        openSongForScene("晚风.mp3")
        expectThemeScene(saber, avalon)
        scenario!!.recreate()
        await("Saber song reconnected") { playback().connected && playback().track?.id == mp3 }
        awaitFullscreenLyrics()
        expectThemeScene(saber, avalon)
        switchSceneTheme(treasury, rift)
    }

    @Test fun futureThemeOptionsPersistAndStayIndependent() {
        val prefs = context.getSharedPreferences("music_ui", 0)
        prefs.edit().putString("lyric_mode", LyricMode.SINGLE.name)
            .putString("spectrum_style", SpectrumStyle.LED_EQUALIZER.name)
            .putString("performance_mode", PerformanceMode.ECO.name).commit()
        launch()
        nav(2)
        selectTheme(MusicTheme.ORBITAL)
        selectFutureOption("仪表模式：雷达")
        assertEquals("RADAR", prefs.getString("orbital_mode", null))
        selectTheme(MusicTheme.TRAILS)
        selectFutureOption("光轨颜色：电光紫")
        fun verifySelections() {
            assertEquals("RADAR", prefs.getString("orbital_mode", null))
            assertEquals("PURPLE", prefs.getString("trail_color", null))
            assertEquals(LyricMode.SINGLE.name, prefs.getString("lyric_mode", null))
            assertEquals(SpectrumStyle.LED_EQUALIZER.name, prefs.getString("spectrum_style", null))
            assertEquals(PerformanceMode.ECO.name, prefs.getString("performance_mode", null))
            assertEquals(LyricMode.SINGLE, read { it.selectedLyricMode })
            assertEquals(SpectrumStyle.LED_EQUALIZER, read { it.selectedSpectrumStyle })
            assertEquals(PerformanceMode.ECO, read { it.selectedPerformanceMode })
        }
        verifySelections()
        selectTheme(MusicTheme.CITY)
        verifySelections()
        scenario!!.recreate()
        await("City theme and sources restored after recreation") {
            read { it.selectedTheme == MusicTheme.CITY && it.displayedPage == 2 && it.playbackState.connected }
        }
        verifySelections()
        selectTheme(MusicTheme.ORBITAL)
        verifySelections()
        selectTheme(MusicTheme.TRAILS)
        verifySelections()
    }

    @Test fun futureVariants() {
        val output = captureDirectory("future-variants")
        val captures = JSONArray()
        val variants = listOf(
            Triple(MusicTheme.ORBITAL, "仪表模式", listOf("专辑", "月球", "星球", "雷达", "时钟", "频谱")),
            Triple(MusicTheme.TRAILS, "光轨颜色", listOf("极光绿", "冰川蓝", "电光紫", "霓虹红", "熔岩橙", "彩虹")),
        )
        // The first tap in each group must change the selection, even when it is the factory default.
        val prefs = context.getSharedPreferences("music_ui", 0)
        prefs.edit().putString("orbital_mode", "RADAR").putString("trail_color", "PURPLE").commit()
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before configuring variants") { !playback().isPlaying }
        nav(2)
        for ((theme, label, options) in variants) {
            selectTheme(theme)
            for ((i, option) in options.withIndex()) {
                val description = "$label：$option"
                selectFutureOption(description)
                if (theme == MusicTheme.ORBITAL) {
                    assertEquals(description, OrbitalMode.entries.single { it.label == option }.name,
                        prefs.getString("orbital_mode", null))
                } else {
                    assertEquals(description, TrailColor.entries.single { it.label == option }.name,
                        prefs.getString("trail_color", null))
                }
                nav(3)
                await("$description has a visible artwork surface") {
                    read { it.selectedTheme == theme && findTag(it.window.decorView, "future_artwork")?.isShown == true }
                }
                // Use the same verse and a live PCM stream, including for the spectrum dial.
                seekThroughAccessibility(6_000)
                clickTag("播放或暂停")
                await("$description playing the comparison track") {
                    playback().let { it.isPlaying && it.track?.id == mp3 && it.positionMs >= 6_250 }
                }
                val name = "${theme.name.lowercase()}-0${i + 1}.png"
                captures.put(capture(output, name, theme.name, 3).put("variant", option))
                clickTag("播放或暂停")
                await("pause after $description") { !playback().isPlaying }
                nav(2)
            }
        }
        assertEquals(12, captures.length())
        if (captureScreenshots) {
            val manifest = JSONObject().put("themes", variants.size).put("screenshots", captures)
            File(output, "screenshot-manifest.json").writeText(manifest.toString(2))
        }
    }

    private fun selectFutureOption(description: String) {
        clickTag("设置与主题")
        // clickNodeDescription requests ACTION_SHOW_ON_SCREEN before activating an off-screen row.
        clickNodeDescription(description)
        await("$description closes settings") { read { it.window.decorView.hasWindowFocus() } }
    }

    @Test fun ui2ControlsAndListAlignment() {
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("stable player layout") { !playback().isPlaying }
        nav(0)
        setQuery("")
        clickTag("歌曲")
        val tags = listOf("切换播放模式", "上一首", "播放或暂停", "下一首", "收藏当前歌曲")
        val density = context.resources.displayMetrics.density

        fun bounds(view: View): Rect {
            val origin = IntArray(2)
            view.getLocationOnScreen(origin)
            return Rect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height)
        }
        fun assertAligned(label: String, positions: List<Rect>) {
            val centers = positions.map { it.exactCenterY() }
            assertTrue("$label $centers", centers.maxOrNull()!! - centers.minOrNull()!! <= 2f)
        }
        fun checkSongs(label: String) {
            await("$label has visible rows") {
                read { (findList(it.window.decorView)?.childCount ?: 0) >= 2 }
            }
            val rows = read { activity ->
                val list = findList(activity.window.decorView)!!
                (0 until list.childCount).mapNotNull { index ->
                    val row = list.getChildAt(index) as? ViewGroup ?: return@mapNotNull null
                    if (row.tag?.toString()?.startsWith("track_") != true) return@mapNotNull null
                    val content = (0 until row.childCount).map { row.getChildAt(it) }
                        .filter { it.isShown && it.width > 0 }.map(::bounds)
                    listOf(bounds(row)) + content
                }
            }
            assertTrue("$label shows two actual songs", rows.size >= 2)
            for (row in rows) {
                assertTrue("$label has art, title, duration and action", row.size >= 5)
                assertAligned(label, row)
            }
            assertEquals("$label equal row widths", 1, rows.map { it.first().width() }.distinct().size)
            assertEquals("$label aligned artwork", 1, rows.map { it[1].left }.distinct().size)
            assertEquals("$label aligned row actions", 1, rows.map { it.last().right }.distinct().size)
        }
        fun checkPlayer(theme: MusicTheme, fullscreen: Boolean) {
            val queueTag = queueTag(theme, fullscreen)
            await("$theme playback controls measured") {
                read { (findTag(it.window.decorView, "playback_seek")?.height ?: 0) > 0 }
            }
            val (buttons, slots, seekHeight) = read { activity ->
                val decor = activity.window.decorView
                val strip = findTag(decor, "transport_controls") as ViewGroup
                Triple(tags.map { bounds(findTag(strip, it)!!) },
                    (0 until strip.childCount).map { bounds(strip.getChildAt(it)) },
                    findTag(decor, "playback_seek")!!.height)
            }
            assertEquals("$theme playback slots", tags.size, slots.size)
            assertAligned("$theme transport centerline", buttons)
            val widths = slots.map { it.width() }
            assertTrue("$theme equal slot widths $widths", widths.maxOrNull()!! - widths.minOrNull()!! <= 2)
            for (i in buttons.indices) assertEquals("$theme centered ${tags[i]}",
                slots[i].exactCenterX(), buttons[i].exactCenterX(), 2f)
            assertTrue("$theme progress touch height $seekHeight", seekHeight >= (48 * density).toInt())
            val queue = read { bounds(findTag(it.window.decorView, queueTag)!!) }
            assertTrue("$theme queue is in the header", queue.bottom < buttons[2].top)
            if (!fullscreen) {
                val add = read { bounds(findTag(it.window.decorView, "加入歌单")!!) }
                assertAligned("$theme header buttons", listOf(queue, add))
            }
        }
        for (theme in MusicTheme.entries) {
            nav(2)
            selectTheme(theme)
            nav(0)
            checkSongs("$theme library")
            nav(1)
            clickPlaylist(nightPlaylist)
            verifyPlaylistPreview()
            checkSongs("$theme playlist")
            val cards = read { activity ->
                listOf("playlist_-1", "playlist_$nightPlaylist", "playlist_$weekendPlaylist")
                    .map { bounds(findTag(activity.window.decorView, it)!!) }
            }
            assertAligned("$theme playlist cards", cards)
            assertEquals("$theme equal card widths", 1, cards.map { it.width() }.distinct().size)
            nav(3)
            checkPlayer(theme, fullscreen = false)
            openFullscreenLyrics()
            checkPlayer(theme, fullscreen = true)
            clickTag("返回唱片")
        }
    }

    @Test fun ui2InterfaceSettingsPersistAndImmersiveWakes() {
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause for interface settings") { !playback().isPlaying }
        openFullscreenLyrics()
        clickTag("全屏歌词主题")
        clickNodeDescription("按钮风格：实色")
        clickNodeDescription("沉浸模式：5 秒")
        clickNodeDescription("界面缩放：90%")
        await("scale change closes settings") { read { it.window.decorView.hasWindowFocus() } }
        scenario!!.recreate()
        awaitFullscreenLyrics()
        val prefs = context.getSharedPreferences("music_ui", 0)
        assertEquals("FILLED", prefs.getString("ui_button_style", null))
        assertEquals(90, prefs.getInt("ui_scale_percent", -1))
        assertEquals(5, prefs.getInt("immersive_seconds", -1))
        fun controlsVisible() = read { findTag(it.window.decorView, "transport_controls")?.isShown == true }
        await("paused controls visible") { playback().connected && !playback().isPlaying && controlsVisible() }
        clickTag("播放或暂停")
        await("resumed with controls visible") { playback().isPlaying && controlsVisible() }
        await("five-second timeout hides transport", 9_000) { !controlsVisible() }
        val center = read {
            val lyrics = findTag(it.window.decorView, "fullscreen_lyrics")!!
            val xy = IntArray(2)
            lyrics.getLocationOnScreen(xy)
            (xy[0] + lyrics.width * .5f) to (xy[1] + lyrics.height * .5f)
        }
        val before = playback().positionMs
        val downAt = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, center.first, center.second, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue("wake via a real touch", instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        await("first touch reveals controls", 2_000) { controlsVisible() }
        assertTrue("wake preserves playback", playback().isPlaying)
        assertEquals(mp3, playback().track?.id)
        assertTrue("first touch did not seek back to the lyric start", playback().positionMs >= before - 100)
    }

    @Test fun fiveThemesCaptureTwentyActualAppPagesAndDisconnectedUsbState() {
        val output = captureDirectory("screenshots")
        if (captureScreenshots) output.listFiles()?.filter { it.extension == "png" || it.name == "screenshot-manifest.json" }?.forEach { it.delete() }
        val captured = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(3)
        // Freeze the real short fixture before the accessibility round-trip and screenshot setup.
        // The separate playback test still verifies seeking while audio is actively playing.
        clickTag("播放或暂停")
        await("pause before screenshot setup") { !playback().isPlaying }
        while (playback().mode != PlayMode.REPEAT_ONE) {
            val previousMode = playback().mode
            clickTag("切换播放模式")
            await("play mode selection") { playback().mode != previousMode }
        }
        seekThroughAccessibility(6_000)
        await("paused screenshot position") { !playback().isPlaying && abs(playback().positionMs - 6_000) < 500 }
        nav(0); setQuery("林屿"); clickTag("歌曲")
        nav(1); clickPlaylist(nightPlaylist)
        val pages = listOf(3 to "01-player", 0 to "02-library", 1 to "03-playlists", 2 to "04-sources")
        themeVariants.forEach { (theme, prefix) ->
            nav(2); selectTheme(theme)
            assertEquals(theme, read { it.selectedTheme })
            assertEquals(mp3, playback().track?.id)
            assertFalse("theme selection must not resume paused music", playback().isPlaying)
            assertEquals(nightPlaylist, read { it.selectedPlaylistId })
            assertEquals("林屿", read { it.searchQuery })
            pages.forEach { (page, suffix) ->
                nav(page)
                if (page == 3) await("current lyric ready for $prefix") { read { collectText(it.window.decorView).contains("把今天轻轻唱给你听") } }
                if (page == 1) verifyPlaylistPreview()
                SystemClock.sleep(250)
                captured.put(capture(output, "$prefix-$suffix.png", theme.name, page))
            }
        }
        nav(2)
        call("disconnect", "USB:Music"); repository.refreshSourceAvailability()
        await("USB marked offline in UI") {
            repository.snapshot().sources.find { it.id == usbSource }?.status == SourceStatus.OFFLINE &&
                read { collectText(it.window.decorView).contains("未连接") }
        }
        SystemClock.sleep(2_200)
        captured.put(capture(output, "06-source-usb-offline.png", read { it.selectedTheme.name }, 2))
        val manifest = JSONObject().put("source", "Android UiAutomation screenshots of production native views")
            .put("fixtures", "test APK only; original real MP3/FLAC/M4A/OGG/WAV/AAC audio via SAF provider")
            .put("themes", themeVariants.size).put("pagesPerTheme", pages.size).put("screenshots", captured)
        if (captureScreenshots) File(output, "screenshot-manifest.json").writeText(manifest.toString(2))
        if (captureScreenshots) assertEquals(themeVariants.size * pages.size + 1, output.listFiles()?.count { it.extension == "png" })
    }

    @Test fun fullscreenLyricsFollowPlaybackAndSeekThenReturnToFrozenRecord() {
        launch()
        playMp3FromLibrary()
        nav(2); selectTheme(MusicTheme.RETRO); nav(3)
        await("record rotates before entering lyrics") {
            read { (findTag(it.window.decorView, "vinyl_record") as? RecordView)?.recordAngle ?: 0f } > 1f
        }
        clickTag("播放或暂停")
        await("pause before opening fullscreen lyrics") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        val recordBeforeLyrics = read { findTag(it.window.decorView, "vinyl_record") as RecordView }
        val frozenAngle = ui { recordBeforeLyrics.recordAngle }
        val queueBeforeLyrics = playback().queue.map { it.id }
        clickTag("vinyl_record")
        awaitFullscreenLyrics()
        awaitCurrentLyric(1, "把今天轻轻唱给你听")
        assertEquals("opening lyrics preserves queue", queueBeforeLyrics, playback().queue.map { it.id })
        assertFalse("opening lyrics preserves pause", playback().isPlaying)

        clickTag("播放或暂停")
        await("fullscreen playback resumes") { playback().isPlaying }
        awaitCurrentLyric(2, "让心事慢慢落在云里")
        assertEquals("hidden record stops animating while lyrics continue", frozenAngle, ui { recordBeforeLyrics.recordAngle }, .02f)
        clickTag("播放或暂停")
        await("pause in fullscreen lyrics") { !playback().isPlaying }
        seekThroughAccessibility(28_000)
        awaitCurrentLyric(6, "晚风穿过安静的街道")
        swipeLyricsViewport()
        await("manual lyric browsing suspends automatic scrolling", 2_000) {
            read { activity ->
                val list = findTag(activity.window.decorView, "fullscreen_lyrics_list") as? ListView ?: return@read false
                val current = findTag(list, "lyric_line_6")
                current == null || abs((current.top + current.bottom) / 2f - list.height / 2f) > maxOf(current.height / 2f, 40f)
            }
        }
        val pausedBrowsePosition = playback().positionMs
        // Paused media has no advancing clock or new controller events to trigger a redraw.
        // Automatic follow must return on its own after the manual browsing interval expires.
        SystemClock.sleep(4_600)
        awaitCurrentLyric(6, "晚风穿过安静的街道", 1_500)
        assertFalse("automatic return from browsing keeps playback paused", playback().isPlaying)
        assertTrue("automatic return from browsing keeps playback position", abs(playback().positionMs - pausedBrowsePosition) < 100)
        clickLyricLine(7)
        await("lyric-row tap seeks to its timestamp") { !playback().isPlaying && abs(playback().positionMs - 32_200) < 500 }
        awaitCurrentLyric(7, "把今天轻轻唱给你听")

        scenario!!.recreate()
        await("recreated fullscreen reconnects controller") { playback().connected }
        awaitFullscreenLyrics()
        awaitCurrentLyric(7, "把今天轻轻唱给你听")
        assertFalse("recreation preserves pause", playback().isPlaying)
        assertEquals(queueBeforeLyrics, playback().queue.map { it.id })
        edit { it.onBackPressed() }
        await("back returns from fullscreen lyrics to the record") {
            read { it.displayedPage == 3 && findTag(it.window.decorView, "fullscreen_lyrics") == null && findTag(it.window.decorView, "vinyl_record") != null }
        }
        assertEquals(frozenAngle, read { (findTag(it.window.decorView, "vinyl_record") as RecordView).recordAngle }, .02f)
        clickTag("vinyl_record")
        awaitFullscreenLyrics()
        clickTag("返回唱片")
        await("close returns to paused record") {
            read { it.displayedPage == 3 && findTag(it.window.decorView, "fullscreen_lyrics") == null && findTag(it.window.decorView, "vinyl_record") != null }
        }
        assertEquals(frozenAngle, read { (findTag(it.window.decorView, "vinyl_record") as RecordView).recordAngle }, .02f)
        assertFalse(playback().isPlaying)
    }

    @Test fun fullscreenLyricsFiveThemesKeepPlaybackStateAndCaptureActualArtwork() {
        val output = captureDirectory("lyrics-update")
        if (captureScreenshots) output.listFiles()?.filter { it.extension == "png" || it.name == "screenshot-manifest.json" }?.forEach { it.delete() }
        val captured = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(2); selectTheme(MusicTheme.RETRO); nav(3)
        await("record rotates before theme capture") { read { (findTag(it.window.decorView, "vinyl_record") as? RecordView)?.recordAngle ?: 0f } > 1f }
        clickTag("播放或暂停")
        await("pause for theme comparison") { !playback().isPlaying }
        seekThroughAccessibility(24_000)
        val frozenAngle = read { (findTag(it.window.decorView, "vinyl_record") as RecordView).recordAngle }
        val savedQueue = playback().queue.map { it.id }
        clickTag("vinyl_record")
        awaitFullscreenLyrics()
        themeVariants.forEach { (theme, prefix) ->
            clickTag("全屏歌词主题")
            clickNodeDescription("主题：${theme.label}")
            await("fullscreen applies ${theme.name}") { read { it.selectedTheme == theme } }
            SystemClock.sleep(3_200)
            awaitFullscreenLyrics()
            awaitCurrentLyric(5, "把今天轻轻唱给你听")
            assertEquals(savedQueue, playback().queue.map { it.id })
            assertEquals(mp3, playback().track?.id)
            assertFalse("theme selection keeps music paused", playback().isPlaying)
            assertTrue(abs(playback().positionMs - 24_000) < 500)
            captured.put(capture(output, "$prefix-02-fullscreen-lyrics.png", theme.name, 3).put("mode", "fullscreen-lyrics"))
            clickTag("返回唱片")
            val artworkTag = artworkTag(theme)
            await("artwork restored for ${theme.name}") { read { findTag(it.window.decorView, artworkTag)?.isShown == true } }
            when (theme.playerArtwork) {
                PlayerArtworkStyle.APPLE -> assertSquareAlbumCover()
                PlayerArtworkStyle.VINYL -> assertEquals(
                    frozenAngle,
                    read { (findTag(it.window.decorView, "vinyl_record") as RecordView).recordAngle }, .02f)
                else -> assertFlatArtwork()
            }
            SystemClock.sleep(250)
            val artworkMode = when (theme.playerArtwork) {
                PlayerArtworkStyle.APPLE -> "album-cover"
                PlayerArtworkStyle.VINYL -> "artwork-record"
                else -> "flat-cover"
            }
            captured.put(capture(output, "$prefix-01-artwork-record.png", theme.name, 3).put("mode", artworkMode))
            clickTag(artworkTag)
            awaitFullscreenLyrics()
        }
        val manifest = JSONObject().put("source", "Android UiAutomation screenshots of production native views")
            .put("fixtures", "test APK only; SAF-indexed MP3 with cached album cover and timed LRC")
            .put("themes", themeVariants.size).put("pagesPerTheme", 2).put("screenshots", captured)
        if (captureScreenshots) File(output, "screenshot-manifest.json").writeText(manifest.toString(2))
        if (captureScreenshots) assertEquals(themeVariants.size * 2, output.listFiles()?.count { it.extension == "png" })
    }

    @Test fun flatThemesUseStaticSquareArtworkAndRetroKeepsVinyl() {
        launch()
        playMp3FromLibrary()
        listOf(MusicTheme.MINIMAL, MusicTheme.AURORA, MusicTheme.WARM).forEach { theme ->
            nav(2); selectTheme(theme); nav(3)
            assertFlatArtwork()
            clickTag("vinyl_record")
            awaitFullscreenLyrics()
            clickTag("返回唱片")
            await("flat artwork restored for ${theme.name}") {
                read { it.displayedPage == 3 && findTag(it.window.decorView, "flat_artwork")?.isShown == true }
            }
            assertFlatArtwork()
        }
        nav(2); selectTheme(MusicTheme.RETRO); nav(3)
        assertTrue("retro keeps the vinyl record", read { findTag(it.window.decorView, "vinyl_record") is RecordView })
        assertNull("retro has no flat artwork", read { findTag(it.window.decorView, "flat_artwork") })
    }

    @Test fun ledLyricsDefaultStageUsesRealSpectrumAcrossThemes() {
        val output = captureDirectory("led-lyrics")
        if (captureScreenshots) output.listFiles()?.filter { it.extension == "png" || it.name == "screenshot-manifest.json" }?.forEach { it.delete() }
        val captured = JSONArray()
        launch()
        val samplesBefore = read { it.ledSpectrumSampleCount }
        playMp3FromLibrary()
        nav(3)
        assertNull("normal player has no LED stage", read { findTag(it.window.decorView, "led_stage") })
        openFullscreenLyrics()
        assertNull("the switch button is hidden", read { findTag(it.window.decorView, "全屏歌词LED") })
        await("LED stage is shown by default") {
            read { it.ledStageVisible && findTag(it.window.decorView, "led_stage")?.isShown == true }
        }
        await("real PCM samples keep growing", 20_000) {
            read { it.ledSpectrumSampleCount } > samplesBefore + 2_048
        }
        await("spectrum responds to fresh audio") { read { it.ledSpectrumHasSignal && it.ledSpectrumLevel > .01f } }
        assertEquals(mp3, playback().track?.id)
        assertTrue("fullscreen lyrics keep playback", playback().isPlaying)
        captured.put(capture(output, "minimal-led.png", MusicTheme.MINIMAL.name, 3).put("mode", "led-lyrics"))

        listOf(MusicTheme.WARM, MusicTheme.APPLE_MUSIC).forEach { theme ->
            clickTag("全屏歌词主题")
            clickNodeDescription("主题：${theme.label}")
            await("LED applies ${theme.name}") { read { it.selectedTheme == theme } }
            SystemClock.sleep(3_200)
            awaitFullscreenLyrics()
            await("LED stage remains for ${theme.name}") {
                read { it.ledStageVisible && findTag(it.window.decorView, "led_stage")?.isShown == true }
            }
            if (theme == MusicTheme.APPLE_MUSIC) {
                await("active lyric keeps its independent default color", 10_000) {
                    read { activity ->
                        val list = findTag(activity.window.decorView, "fullscreen_lyrics_list") as? ListView
                            ?: return@read false
                        val active = (0 until list.childCount)
                            .mapNotNull { list.getChildAt(it) as? TextView }
                            .firstOrNull { it.isActivated }
                        active?.currentTextColor == LyricInk.ICE.active
                    }
                }
            }
            captured.put(capture(output, "${theme.name.lowercase()}-led.png", theme.name, 3).put("mode", "led-lyrics"))
        }
        if (captureScreenshots) {
            File(output, "screenshot-manifest.json").writeText(JSONObject().put("screenshots", captured).toString(2))
        }
    }

    @Test fun balancedRateFallsOnSteadyAudio() {
        context.getSharedPreferences("music_ui", 0).edit()
            .putString("lyric_mode", LyricMode.SPECTRUM_ONLY.name).commit()
        launch()
        playMp3FromLibrary() // the fixture is a continuous, low-level 392 Hz sine wave
        nav(3)
        openFullscreenLyrics()
        await("PCM arrived") { read { it.ledSpectrumHasSignal } }
        fun sample() = read { activity ->
            val stage = findTag(activity.window.decorView, "led_stage") as LedStageView
            SystemClock.uptimeMillis() to stage.renderedFrames
        }
        SystemClock.sleep(2_000)
        val (begin, first) = sample()
        SystemClock.sleep(2_000)
        val (end, last) = sample()
        val fps = (last - first) * 1000.0 / (end - begin)
        android.util.Log.i("CarMusicPerfTest", "steady tone fps=$fps")
        assertTrue("Steady tone rate was $fps fps", fps > 0 && fps < 32)
    }

    @Test fun performanceModePersistsWithoutChangingVisuals() {
        val prefs = context.getSharedPreferences("music_ui", 0)
        // Non-default choices expose accidental resets when the stage is recreated.
        prefs.edit().putString("spectrum_style", SpectrumStyle.LED_EQUALIZER.name)
            .putString("lyric_mode", LyricMode.SINGLE.name).commit()
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        clickTag("全屏歌词主题")
        for ((label, expected) in listOf(
            "极致省电" to PerformanceMode.EFFICIENT,
            "节能模式" to PerformanceMode.ECO,
            "极致流畅" to PerformanceMode.SMOOTH,
            "智能均衡" to PerformanceMode.AUTO,
            "节能模式" to PerformanceMode.ECO,
        )) {
            clickNodeDescription("性能档位：$label")
            assertEquals(label, expected.name, prefs.getString("performance_mode", null))
            assertEquals(label, expected, read { it.selectedPerformanceMode })
            assertEquals(label, SpectrumStyle.LED_EQUALIZER, read { it.selectedSpectrumStyle })
            assertEquals(label, LyricMode.SINGLE, read { it.selectedLyricMode })
        }
        clickNodeText("关闭")
        await("settings dismissed") { read { it.window.decorView.hasWindowFocus() } }
        scenario!!.recreate()
        awaitFullscreenLyrics()
        assertEquals(PerformanceMode.ECO, read { it.selectedPerformanceMode })
        assertEquals(SpectrumStyle.LED_EQUALIZER, read { it.selectedSpectrumStyle })
        assertEquals(SpectrumStyle.LED_EQUALIZER, read { it.ledStageStyle })
        assertEquals(LyricMode.SINGLE, read { it.selectedLyricMode })
        await("real playback drives the restored spectrum") {
            read { it.playbackState.isPlaying && it.ledSpectrumHasSignal && it.visibleLyricLines.size == 1 }
        }

        fun counters() = read {
            val stage = findTag(it.window.decorView, "led_stage") as LedStageView
            Triple(SystemClock.uptimeMillis(), stage.renderedFrames, stage.analysisRequests)
        }
        val start = counters()
        SystemClock.sleep(1_000)
        val end = counters()
        val elapsedMs = end.first - start.first
        // Allow a boundary tick and scheduling jitter, including on slow emulators.
        val frames = end.second - start.second
        val requests = end.third - start.third
        assertTrue("ECO drew $frames frames in $elapsedMs ms", frames in 1L..(elapsedMs * 30 / 1000 + 2))
        assertTrue("ECO requested $requests analyses in $elapsedMs ms", requests in 1L..(elapsedMs * 20 / 1000 + 2))

        clickTag("播放或暂停")
        await("playback paused") { !playback().isPlaying }
        SystemClock.sleep(1_100) // Allow the settling animation and any last lyric pulse to finish.
        val paused = counters()
        SystemClock.sleep(400)
        val settled = counters()
        assertEquals("No rendering after pause", paused.second, settled.second)
        assertEquals("No analysis after pause", paused.third, settled.third)
    }

    @Test fun spectrumStylesApplyFixedPalettesAndPersist() {
        val output = captureDirectory("spectrum-styles")
        if (captureScreenshots) output.listFiles()?.filter { it.extension == "png" || it.name == "screenshot-manifest.json" }?.forEach { it.delete() }
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        assertEquals(SpectrumStyle.SPRING, read { it.selectedSpectrumStyle })
        assertEquals(LyricMode.SCROLL, read { it.selectedLyricMode })
        assertEquals(SpectrumStyle.SPRING, read { it.ledStageStyle })
        assertTrue("theme spectrum stage is shown", read { it.ledStageVisible })

        clickTag("全屏频谱样式")
        capture(output, "style-picker.png", MusicTheme.MINIMAL.name, 3, requireMainFocus = false)
        clickNodeText("取消")

        SpectrumStyle.entries.forEach { style ->
            applySpectrumStyle(style)
            assertEquals(style, read { it.selectedSpectrumStyle })
            assertEquals(style, read { it.ledStageStyle })
            assertEquals("${style.name} accent", style.fixedPalette.accent, read { it.ledStageAccent })
            assertTrue("stage shown for ${style.name}", read { it.ledStageVisible })
            capture(output, "${style.name.lowercase()}.png", style.name, 3)
        }

        // A fixed style keeps its palette when the app theme changes.
        if (read { it.selectedSpectrumStyle } != SpectrumStyle.LYRA_CYBER) applySpectrumStyle(SpectrumStyle.LYRA_CYBER)
        clickTag("全屏歌词主题")
        clickNodeDescription("主题：${MusicTheme.APPLE_MUSIC.label}")
        await("theme switched to Apple") { read { it.selectedTheme == MusicTheme.APPLE_MUSIC } }
        awaitFullscreenLyrics()
        assertEquals(SpectrumStyle.LYRA_CYBER, read { it.selectedSpectrumStyle })
        assertEquals(
            SpectrumStyle.LYRA_CYBER.fixedPalette.accent,
            read { it.ledStageAccent },
        )

        scenario!!.recreate()
        await("spectrum style persisted") { read { it.selectedSpectrumStyle == SpectrumStyle.LYRA_CYBER } }
        if (captureScreenshots) {
            File(output, "screenshot-manifest.json").writeText(JSONObject().put("screenshots", SpectrumStyle.entries.size + 1).toString(2))
        }
    }

    @Test fun seasonsInSpectrumOnlyExpandAndPersist() {
        val output = captureDirectory("season-solo")
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        applyLyricMode(LyricMode.SPECTRUM_ONLY)
        for (style in listOf(SpectrumStyle.SPRING, SpectrumStyle.SUMMER, SpectrumStyle.AUTUMN, SpectrumStyle.WINTER)) {
            applySpectrumStyle(style)
            await("live spectrum without lyrics") {
                read { it.selectedLyricMode == LyricMode.SPECTRUM_ONLY && it.ledSpectrumHasSignal &&
                    it.ledStageStyle == style && findTag(it.window.decorView, "lyrics_hidden") != null }
            }
            capture(output, "${style.name.lowercase()}.png", style.name, 3)
        }
        scenario!!.recreate()
        awaitFullscreenLyrics()
        assertEquals(SpectrumStyle.WINTER, read { it.selectedSpectrumStyle })
        assertEquals(LyricMode.SPECTRUM_ONLY, read { it.selectedLyricMode })
    }

    @Test fun redesignedStylesPersistWithIndependentLyricMode() {
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        applyLyricMode(LyricMode.SINGLE)
        listOf(SpectrumStyle.SIDE_COLUMNS, SpectrumStyle.WINTER, SpectrumStyle.BEAT_GRID).forEach { style ->
            applySpectrumStyle(style)
            scenario!!.recreate()
            await("redesigned style and lyric mode persist: ${style.name}") {
                read { it.selectedSpectrumStyle == style && it.selectedLyricMode == LyricMode.SINGLE }
            }
            awaitFullscreenLyrics()
            assertEquals(style, read { it.ledStageStyle })
        }
    }

    @Test fun lyricInkAndModeSurviveSpectrumChangeAndRecreation() {
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        clickTag("播放或暂停")
        await("pause before changing appearance") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        assertEquals(LyricMode.SCROLL, read { it.selectedLyricMode })
        assertEquals(LyricInk.ICE, read { it.selectedLyricAppearance.ink })
        clickTag("全屏歌词样式")
        clickNodeText("外观")
        clickNodeDescription("歌词颜色：薄荷")
        clickNodeText("排版")
        clickNodeDescription("歌词模式：${LyricMode.LEFT.label}")
        clickNodeText("应用")

        fun verifyAppearance(style: SpectrumStyle) {
            awaitFullscreenLyrics()
            await("left-aligned mint lyrics with ${style.name}") {
                read { activity ->
                    val current = findTag(activity.window.decorView, "lyric_line_1") as? TextView
                    activity.window.decorView.hasWindowFocus() && activity.selectedLyricMode == LyricMode.LEFT &&
                        activity.selectedLyricAppearance.ink == LyricInk.MINT &&
                        activity.selectedSpectrumStyle == style && activity.ledStageStyle == style &&
                        current?.isActivated == true && current.currentTextColor == LyricInk.MINT.active &&
                        current.width - current.compoundPaddingLeft - current.compoundPaddingRight > current.width * .7f
                }
            }
        }
        verifyAppearance(SpectrumStyle.SPRING)
        applySpectrumStyle(SpectrumStyle.RADIAL_CORONA)
        verifyAppearance(SpectrumStyle.RADIAL_CORONA)
        scenario!!.recreate()
        verifyAppearance(SpectrumStyle.RADIAL_CORONA)
    }

    @Test fun lyricPresentationModesRenderAndPersist() {
        val output = captureDirectory("lyric-modes")
        if (captureScreenshots) output.listFiles()?.filter { it.extension == "png" || it.name == "screenshot-manifest.json" }?.forEach { it.delete() }
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        // A slow screenshot or dialog can outlast the 40 s fixture. Pause before opening
        // the first picker so seeking cannot restart an already ended player.
        clickTag("播放或暂停")
        await("pause before testing lyric modes") { !playback().isPlaying }
        seekThroughAccessibility(6_000)

        // Return to scrolling last, once all dedicated lyric views have been exercised.
        (LyricMode.entries - LyricMode.SCROLL + LyricMode.SCROLL).forEach { mode ->
            applyLyricMode(mode)
            assertEquals(mode, read { it.selectedLyricMode })
            assertEquals(SpectrumStyle.SPRING, read { it.selectedSpectrumStyle })
            awaitFullscreenLyrics()
            when (mode) {
                LyricMode.SCROLL, LyricMode.LEFT -> await("scrolling list restored") {
                    read { findTag(it.window.decorView, "fullscreen_lyrics_list") != null }
                }
                LyricMode.FOCUS -> {
                    await("focus view shown") { read { findTag(it.window.decorView, "lyric_focus") != null } }
                    assertTrue("focus shows neighbours", read { it.visibleLyricLines.size >= 1 })
                }
                LyricMode.SINGLE -> {
                    await("single view shown") { read { findTag(it.window.decorView, "lyric_single") != null } }
                    assertEquals(1, read { it.visibleLyricLines.size })
                }
                LyricMode.KARAOKE -> {
                    await("karaoke view shown") { read { findTag(it.window.decorView, "lyric_karaoke") != null } }
                    assertFalse("changing lyric mode keeps playback paused", playback().isPlaying)
                    await("karaoke fill progresses") {
                        read { it.karaokeProgress > .01f && it.karaokeProgress < .99f }
                    }
                }
                LyricMode.SPECTRUM_ONLY -> {
                    await("spectrum-only placeholder") {
                        read {
                            findTag(it.window.decorView, "lyrics_hidden") != null &&
                                findTag(it.window.decorView, "fullscreen_lyrics_list") == null
                        }
                    }
                    assertTrue("stage remains in spectrum-only", read { it.ledStageVisible })
                    assertTrue("transport controls remain", read {
                        findTag(it.window.decorView, "transport_controls") != null
                    })
                }
                else -> await("lyrics drawn for ${mode.name}") {
                    read {
                        findTag(it.window.decorView, "lyric_${mode.name.lowercase()}")?.isShown == true &&
                            it.visibleLyricLines.isNotEmpty()
                    }
                }
            }
            capture(output, "${mode.name.lowercase()}.png", mode.name, 3)
        }

        scenario!!.recreate()
        await("lyric mode persisted") { read { it.selectedLyricMode == LyricMode.SCROLL } }
        if (captureScreenshots) {
            File(output, "screenshot-manifest.json").writeText(JSONObject().put("screenshots", LyricMode.entries.size).toString(2))
        }
    }

    @Test fun removedSpectrumStylesFallBackWithoutChangingLyricMode() {
        listOf("THEME", "PHOSPHOR_SCOPE", "SPECTRUM_RIBBON", "MIRROR_WINGS", "LIQUID_AURORA", "WATERFALL", "VINYL_GROOVES").forEach { oldStyle ->
            context.getSharedPreferences("music_ui", 0).edit()
                .putString("spectrum_style", oldStyle)
                .putString("lyric_mode", LyricMode.SINGLE.name)
                .commit()
            launch()
            assertEquals("removed style $oldStyle", SpectrumStyle.SPRING, read { it.selectedSpectrumStyle })
            assertEquals(LyricMode.SINGLE, read { it.selectedLyricMode })
            assertEquals(oldStyle, context.getSharedPreferences("music_ui", 0).getString("spectrum_style", null))
            assertEquals(LyricMode.SINGLE.name, context.getSharedPreferences("music_ui", 0).getString("lyric_mode", null))
            scenario!!.close()
            scenario = null
            activity = null
        }
    }

    @Test fun spectrumStyleCancelLeavesSavedSelection() {
        launch()
        playMp3FromLibrary()
        nav(3)
        openFullscreenLyrics()
        applySpectrumStyle(SpectrumStyle.LED_EQUALIZER)
        applyLyricMode(LyricMode.SINGLE)
        assertEquals(SpectrumStyle.LED_EQUALIZER, read { it.selectedSpectrumStyle })

        clickTag("全屏频谱样式")
        clickNodeDescription("频谱样式：星尘爆裂")
        clickNodeText("取消")
        await("spectrum dialog closed") { read { it.window.decorView.hasWindowFocus() } }
        assertEquals(SpectrumStyle.LED_EQUALIZER, read { it.selectedSpectrumStyle })
        clickTag("全屏歌词样式")
        clickNodeDescription("歌词模式：三行聚焦")
        clickNodeText("取消")
        await("style dialog closed") { read { it.window.decorView.hasWindowFocus() } }
        assertEquals(SpectrumStyle.LED_EQUALIZER, read { it.selectedSpectrumStyle })
        assertEquals(LyricMode.SINGLE, read { it.selectedLyricMode })
        val prefs = context.getSharedPreferences("music_ui", 0)
        assertEquals(SpectrumStyle.LED_EQUALIZER.name, prefs.getString("spectrum_style", null))
        assertEquals(LyricMode.SINGLE.name, prefs.getString("lyric_mode", null))
        scenario!!.recreate()
        await("cancelled choices do not persist") {
            read { it.selectedSpectrumStyle == SpectrumStyle.LED_EQUALIZER && it.selectedLyricMode == LyricMode.SINGLE }
        }
        awaitFullscreenLyrics()
    }

    @Test fun fullscreenLyricsDisplayEmbeddedStaticLyricsAndExplicitEmptyState() {
        launch()
        playFixtureFromLibrary("沿途.m4a")
        nav(3)
        clickTag("播放或暂停")
        await("pause static-lyrics fixture") { !playback().isPlaying }
        clickTag("vinyl_record")
        await("embedded M4A static lyrics shown fullscreen") {
            read { activity ->
                val view = findTag(activity.window.decorView, "static_lyrics") as? TextView ?: return@read false
                findTag(activity.window.decorView, "fullscreen_lyrics") != null &&
                    view.text.contains("沿途的风轻轻吹过") &&
                    view.text.contains("把远方唱进心里")
            }
        }
        assertNull(read { findTag(it.window.decorView, "fullscreen_lyrics_list") })
        clickTag("返回唱片")
        playFixtureFromLibrary("夜航.aac")
        nav(3)
        clickTag("播放或暂停")
        await("pause fixture without lyrics") { !playback().isPlaying }
        clickTag("vinyl_record")
        await("clear empty lyrics state shown fullscreen") {
            read { findTag(it.window.decorView, "fullscreen_lyrics") != null && findTag(it.window.decorView, "empty_lyrics") != null && collectText(it.window.decorView).any { text -> text.contains("暂无歌词") } }
        }
        assertNull(read { findTag(it.window.decorView, "fullscreen_lyrics_list") })
        val track = playback().track?.id
        clickTag("播放或暂停")
        await("empty-lyrics playback control works") { playback().isPlaying && playback().track?.id == track }
        clickTag("返回唱片")
        assertTrue("leaving empty lyrics does not interrupt audio", playback().isPlaying)
    }

    @Test fun playerIconAndFullscreenLyricsSettingsRemainAvailableInAllFiveThemes() {
        val emptyPlaylist = repository.createPlaylist("空歌单")
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before checking player controls") { !playback().isPlaying }
        val queue = playback().queue.map { it.id }
        val expectedCover = repository.snapshot().playlists.single { it.id == nightPlaylist }.coverPath
        assertNotNull("populated fixture playlist has album art", expectedCover)

        themeVariants.forEach { (theme, _) ->
            nav(2)
            selectTheme(theme)
            clickTag("设置与主题")
            awaitNode { it.text?.toString() == "设置与主题" }
            val labels = ui { focusedWindowRoots().flatMap(::collectText) }
            for (label in listOf("性能档位", "播放器主题", "歌词设置", "歌词样式", "频谱样式",
                    "音乐来源管理", "扫描设置", "车机媒体诊断")) {
                assertTrue("${theme.name} settings include $label", label in labels)
            }
            clickNodeText("关闭")
            await("settings close before inspecting player") { read { it.window.decorView.hasWindowFocus() } }
            nav(3)
            read { activity ->
                val decor = activity.window.decorView
                val texts = collectText(decor)
                assertNull("${theme.name} normal player omits lyric settings", findTag(decor, "歌词设置"))
                assertFalse("${theme.name} normal player has no lyric settings label", texts.contains("歌词设置"))
                assertFalse("${theme.name} normal player omits the vinyl hint", texts.contains("点击唱片 · 全屏歌词"))
                assertFalse("${theme.name} normal player omits sequential mode text", texts.contains("顺序播放"))
                assertFalse("${theme.name} normal player omits shuffle mode text", texts.contains("随机播放"))
                assertFalse("${theme.name} normal player omits repeat-one mode text", texts.contains("单曲循环"))
                assertNull("${theme.name} normal player omits the fullscreen lyrics button", findTag(decor, "歌词"))
                assertNotNull("${theme.name} normal player keeps the mode icon", findTag(decor, "切换播放模式"))
                val control = findTag(decor, "加入歌单") as ViewGroup
                assertTrue("${theme.name} add-to-playlist button includes an icon",
                    (0 until control.childCount).any { control.getChildAt(it) is IconView })
                assertEquals("${theme.name} accessible playlist button", "加入歌单", control.contentDescription?.toString())
                assertTrue("${theme.name} visible playlist label", collectText(control).contains("加入歌单"))
                assertTrue("${theme.name} player queue", findTag(decor, queueTag(theme))?.isShown == true)
            }
            clickTag("加入歌单")
            awaitNode { it.text?.toString() == "加入歌单" }
            assertPlaylistChoiceCover(nightPlaylist, "夜间驾驶", expectedCover)
            assertPlaylistChoiceCover(emptyPlaylist, "空歌单", null)
            assertNotNull("${theme.name} selector retains the new-playlist row",
                ui { focusedWindowRoots().firstNotNullOfOrNull { findTag(it, "playlist_choice_new") } })
            clickNodeText("取消")
            await("playlist selector closes") { read { it.window.decorView.hasWindowFocus() } }

            val previewSize = read { currentPreviewLyric(it).textSize }
            openFullscreenLyrics()
            assertTrue("${theme.name} fullscreen queue", read { findTag(it.window.decorView, "播放队列")?.isShown == true })
            assertNotNull("${theme.name} fullscreen retains Aa settings", read { findTag(it.window.decorView, "全屏歌词设置") })
            clickTag("全屏歌词设置")
            clickNodeDescription("字号增大")
            assertEquals(110, savedLyricsFontPercent())
            closeLyricsSettings()
            clickTag("返回唱片")
            await("${theme.name} fullscreen adjustment reaches normal preview") {
                read { abs(currentPreviewLyric(it).textSize - previewSize * 1.1f) < .2f }
            }
            openFullscreenLyrics()
            clickTag("全屏歌词设置")
            clickNodeDescription("恢复默认")
            closeLyricsSettings()
            clickTag("返回唱片")
            assertEquals(queue, playback().queue.map { it.id })
            assertEquals(mp3, playback().track?.id)
            assertFalse("${theme.name} opening controls preserves paused playback", playback().isPlaying)
        }
    }

    @Test fun playerArtistAndAlbumLinksOpenMatchingLibraryGroups() {
        launch()
        playMp3FromLibrary()
        val track = repository.resolveTrack(mp3)!!
        val artistIds = repository.snapshot().tracks.filter { it.artist == track.artist }.map { it.id }.toSet()
        val albumIds = repository.snapshot().tracks.filter { it.album == track.album }.map { it.id }.toSet()
        listOf(MusicTheme.MINIMAL, MusicTheme.APPLE_MUSIC).forEach { theme ->
            nav(2)
            selectTheme(theme)
            nav(3)
            clickTag("player_artist")
            await("${theme.name} artist link opens the artist group") {
                read { activity ->
                    activity.displayedPage == 0 && activity.selectedCategory == 1 &&
                        activity.displayedTrackIds.toSet() == artistIds &&
                        findTag(activity.window.decorView, "返回分类") != null
                }
            }
            clickTag("返回分类")
            await("${theme.name} artist group back returns to the overview") {
                read { activity ->
                    activity.displayedPage == 0 && activity.selectedCategory == 1 &&
                        findTag(activity.window.decorView, "返回分类")?.isShown != true &&
                        activity.displayedTrackIds.toSet() == repository.snapshot().tracks.map { it.id }.toSet()
                }
            }
            nav(3)
            clickTag("player_album")
            await("${theme.name} album link opens the album group") {
                read { activity ->
                    activity.displayedPage == 0 && activity.selectedCategory == 2 &&
                        activity.displayedTrackIds.toSet() == albumIds &&
                        findTag(activity.window.decorView, "返回分类") != null
                }
            }
        }
    }

    @Test fun playlistPickerCoversStayBoundWhenRowsScrollAndNativeSelectionAddsSong() {
        val mp3Track = repository.snapshot().tracks.single { it.id == mp3 }
        assertNotNull("MP3 fixture provides real album art", mp3Track.coverPath)
        repeat(18) { index ->
            val id = repository.createPlaylist("滚动歌单 ${index.toString().padStart(2, '0')}")
            if (index % 2 == 0) repository.addToPlaylist(id, listOf(mp3))
        }
        val emptyPlaylist = repository.createPlaylist("新歌单目标")
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before scrolling playlist picker") { !playback().isPlaying }
        val queue = playback().queue.map { it.id }
        clickTag("加入歌单")
        awaitNode { it.text?.toString() == "加入歌单" }
        await("playlist selector lays out its list") {
            ui { focusedWindowRoots().any { findList(it) != null } }
        }
        val playlists = repository.snapshot().playlists.associateBy { it.id }
        val list = ui { focusedWindowRoots().firstNotNullOfOrNull(::findList) }
            ?: throw AssertionError("native playlist selector has no ListView")
        assertEquals(playlists.size + 1, ui { list.adapter.count })
        await("playlist selector initially lays out rows") { ui { list.childCount > 0 } }
        assertPlaylistPickerRebindsConvertedRows(list)

        repeat(2) {
            ui { list.setSelectionFromTop(list.adapter.count - 1, 0) }
            await("playlist selector scrolls to final new-playlist row") {
                ui { findTag(list, "playlist_choice_new")?.isShown == true }
            }
            assertVisiblePlaylistChoiceCovers(list, playlists)
            ui { list.setSelectionFromTop(0, 0) }
            await("playlist selector scrolls back to first playlist") { ui { list.firstVisiblePosition == 0 } }
            assertVisiblePlaylistChoiceCovers(list, playlists)
        }

        val targetIndex = ui { (0 until list.adapter.count).first { index -> (list.adapter.getItem(index) as? UserPlaylist)?.id == emptyPlaylist } }
        ui { list.setSelectionFromTop(targetIndex, 0) }
        assertPlaylistChoiceCover(emptyPlaylist, "新歌单目标", null)
        clickNodeText("新歌单目标")
        await("native playlist selector callback adds the current song") { repository.tracksForPlaylist(emptyPlaylist).map { it.id } == listOf(mp3) }
        await("selection closes native dialog") { read { it.window.decorView.hasWindowFocus() } }
        assertEquals(queue, playback().queue.map { it.id })
        assertFalse(playback().isPlaying)

        clickTag("加入歌单")
        awaitNode { it.text?.toString() == "加入歌单" }
        await("reopened playlist selector lays out its list") {
            ui { focusedWindowRoots().any { findList(it) != null } }
        }
        val currentList = ui { focusedWindowRoots().firstNotNullOfOrNull(::findList)!! }
        ui { currentList.setSelectionFromTop(currentList.adapter.count - 1, 0) }
        clickNodeText("＋ 新建歌单")
        setDialogInput("由选择器新建")
        clickNodeText("保存")
        await("new playlist callback creates and populates its playlist") {
            repository.snapshot().playlists.firstOrNull { it.name == "由选择器新建" }?.let {
                repository.tracksForPlaylist(it.id).map { track -> track.id } == listOf(mp3)
            } == true
        }
        assertEquals(queue, playback().queue.map { it.id })
        assertEquals(mp3, playback().track?.id)
        assertFalse("playlist selection and creation preserve paused playback", playback().isPlaying)
    }

    @Test fun lyricsAdjustmentsUpdatePreviewAndFullscreenImmediatelyInAllFiveThemes() {
        val output = captureDirectory("lyrics-settings")
        val captured = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before adjusting lyrics") { !playback().isPlaying }
        val savedQueue = playback().queue.map { it.id }

        themeVariants.forEach { (theme, prefix) ->
            nav(2); selectTheme(theme); nav(3)
            seekThroughAccessibility(8_400)
            awaitPreviewLyric("让心事慢慢落在云里")
            val previewSize = read { currentPreviewLyric(it).textSize }
            openFullscreenLyrics()
            awaitCurrentLyric(2, "让心事慢慢落在云里")
            val originalFullSize = read { (findTag(it.window.decorView, "lyric_line_2") as TextView).textSize }
            clickTag("全屏歌词设置")
            clickNodeDescription("字号增大")
            await("${theme.name} fullscreen font updates while dialog remains open") {
                read {
                    val row = findTag(it.window.decorView, "lyric_line_2") as? TextView
                    row != null && abs(row.textSize - originalFullSize * 1.1f) < .2f
                }
            }
            awaitNode { it.text?.toString() == "110%" }
            clickNodeDescription("延后 0.5 秒")
            awaitCurrentLyric(1, "把今天轻轻唱给你听")
            assertEquals(500, savedLyricsOffset(mp3))
            awaitNode { it.text?.toString() == "+0.5 秒" }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(100)
            captured.put(capture(output, "$prefix-01-fullscreen-settings.png", theme.name, 3, requireMainFocus = false)
                .put("mode", "lyrics-settings"))
            closeLyricsSettings()
            clickTag("返回唱片")
            awaitPreviewLyric("把今天轻轻唱给你听")
            assertEquals("${theme.name} normal preview uses fullscreen font adjustment", previewSize * 1.1f,
                read { currentPreviewLyric(it).textSize }, .2f)

            openFullscreenLyrics()
            awaitCurrentLyric(1, "把今天轻轻唱给你听")
            val fullSize = read { (findTag(it.window.decorView, "lyric_line_1") as TextView).textSize }
            clickTag("全屏歌词设置")
            clickNodeDescription("字号增大")
            await("${theme.name} fullscreen font updates while dialog remains open") {
                read { activity ->
                    val row = findTag(activity.window.decorView, "lyric_line_1") as? TextView
                    row != null && abs(row.textSize - fullSize * 120f / 110f) < .2f
                }
            }
            awaitNode { it.text?.toString() == "120%" }
            clickNodeDescription("提前 0.5 秒")
            awaitCurrentLyric(2, "让心事慢慢落在云里")
            clickNodeDescription("延后 0.5 秒")
            awaitCurrentLyric(1, "把今天轻轻唱给你听")
            closeLyricsSettings()

            // The fixture already has an LRC offset of +200 ms. A user delay is additive.
            clickLyricLine(2)
            await("${theme.name} lyric tap includes the saved +500 ms delay") {
                !playback().isPlaying && abs(playback().positionMs - 8_700) < 150
            }
            awaitCurrentLyric(2, "让心事慢慢落在云里")
            if (theme == MusicTheme.APPLE_MUSIC) assertVisibleLyricsHorizontallyCentered()
            assertEquals(savedQueue, playback().queue.map { it.id })
            assertEquals(mp3, playback().track?.id)
            captured.put(capture(output, "$prefix-02-adjusted-fullscreen.png", theme.name, 3)
                .put("mode", "fullscreen-lyrics").put("fontPercent", 120).put("offsetMs", 500))

            clickTag("全屏歌词设置")
            clickNodeDescription("恢复默认")
            awaitNode { it.text?.toString() == "100%" }
            assertEquals(100, savedLyricsFontPercent())
            assertEquals(0, savedLyricsOffset(mp3))
            closeLyricsSettings()
            clickTag("返回唱片")
        }
        if (captureScreenshots) File(output, "screenshot-manifest.json").writeText(JSONObject()
            .put("source", "Android UiAutomation screenshots of production native views")
            .put("themes", themeVariants.size).put("screenshots", captured).toString(2))
    }

    @Test fun lyricsFontIsGlobalAndSongOffsetsSurviveThemeChangesAndRecreation() {
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before saving lyric settings") { !playback().isPlaying }
        seekThroughAccessibility(6_000)
        openFullscreenLyrics()
        clickTag("全屏歌词设置")
        repeat(2) { clickNodeDescription("字号增大") }
        repeat(2) { clickNodeDescription("提前 0.5 秒") }
        assertEquals(120, savedLyricsFontPercent())
        assertEquals(-1_000, savedLyricsOffset(mp3))
        closeLyricsSettings()
        awaitCurrentLyric(1, "把今天轻轻唱给你听")
        val savedSize = read { (findTag(it.window.decorView, "lyric_line_1") as TextView).textSize }

        scenario!!.recreate()
        await("controller reconnects with saved lyric preferences") { playback().connected }
        awaitFullscreenLyrics()
        awaitCurrentLyric(1, "把今天轻轻唱给你听")
        assertEquals(savedSize, read { (findTag(it.window.decorView, "lyric_line_1") as TextView).textSize }, .2f)
        clickTag("全屏歌词主题")
        clickNodeDescription("主题：${MusicTheme.APPLE_MUSIC.label}")
        await("theme changes while preserving fullscreen lyrics") { read { it.selectedTheme == MusicTheme.APPLE_MUSIC } }
        awaitFullscreenLyrics()
        clickTag("全屏歌词设置")
        awaitNode { it.text?.toString() == "120%" }
        assertEquals(-1_000, savedLyricsOffset(mp3))
        closeLyricsSettings()
        clickLyricLine(2)
        await("negative song offset advances the lyric seek target") {
            !playback().isPlaying && abs(playback().positionMs - 7_200) < 150
        }
        awaitCurrentLyric(2, "让心事慢慢落在云里")
        clickTag("返回唱片")

        val wav = repository.snapshot().tracks.single { it.fileName == "慢慢.wav" }.id
        playFixtureFromLibrary("慢慢.wav")
        nav(3)
        clickTag("播放或暂停")
        await("pause second song before adjusting its lyrics") { !playback().isPlaying }
        seekThroughAccessibility(1_000)
        awaitPreviewLyric("慢慢穿过安静的街道")
        openFullscreenLyrics()
        clickTag("全屏歌词设置")
        awaitNode { it.text?.toString() == "120%" }
        assertEquals("another song starts with its own offset", 0, savedLyricsOffset(wav))
        clickNodeDescription("延后 0.5 秒")
        assertEquals(500, savedLyricsOffset(wav))
        closeLyricsSettings()
        clickTag("返回唱片")

        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause original song after returning") { !playback().isPlaying }
        openFullscreenLyrics()
        clickTag("全屏歌词设置")
        awaitNode { it.text?.toString() == "120%" }
        assertEquals("returning to a song restores its offset", -1_000, savedLyricsOffset(mp3))
        clickNodeDescription("恢复默认")
        awaitNode { it.text?.toString() == "100%" }
        assertEquals(0, savedLyricsOffset(mp3))
        assertEquals("reset only clears the current song offset", 500, savedLyricsOffset(wav))
        closeLyricsSettings()
        clickTag("返回唱片")
        assertFalse("adjustments preserve paused playback", playback().isPlaying)
    }

    @Test fun appleMusicCentersStaticLyricsAndResizesThemWithTimeControlsDisabled() {
        context.getSharedPreferences("music_ui", 0).edit().putString("theme", MusicTheme.APPLE_MUSIC.name).commit()
        launch()
        playFixtureFromLibrary("沿途.m4a")
        nav(3)
        clickTag("播放或暂停")
        await("pause Apple Music static lyrics") { !playback().isPlaying }
        clickTag("album_artwork")
        awaitFullscreenLyrics()
        await("Apple Music static lyrics are laid out") {
            read { (findTag(it.window.decorView, "static_lyrics") as? TextView)?.layout != null }
        }
        assertVisibleLyricsHorizontallyCentered()
        val originalSize = read { (findTag(it.window.decorView, "static_lyrics") as TextView).textSize }
        clickTag("全屏歌词设置")
        assertFalse("static lyrics cannot be advanced", awaitNode { it.contentDescription?.toString() == "提前 0.5 秒" }.isEnabled)
        assertFalse("static lyrics cannot be delayed", awaitNode { it.contentDescription?.toString() == "延后 0.5 秒" }.isEnabled)
        clickNodeDescription("字号增大")
        await("static lyric font changes immediately") {
            read { abs((findTag(it.window.decorView, "static_lyrics") as TextView).textSize - originalSize * 1.1f) < .2f }
        }
        closeLyricsSettings()
        assertVisibleLyricsHorizontallyCentered()
        val output = captureDirectory("lyrics-settings")
        capture(output, "06-apple-music-static-centered.png", MusicTheme.APPLE_MUSIC.name, 3)
        assertFalse(playback().isPlaying)
    }

    @Test fun lyricFontLimitsKeepPreviewUnclippedAndFullscreenCenteredInAllThemes() {
        context.getSharedPreferences("music_ui", 0).edit().putInt("lyrics_font_percent", 150).commit()
        val output = captureDirectory("lyrics-settings")
        val captured = JSONArray()
        launch()
        playMp3FromLibrary()
        nav(3)
        clickTag("播放或暂停")
        await("pause before checking maximum lyric size") { !playback().isPlaying }
        seekThroughAccessibility(19_000)
        awaitPreviewLyric("我们把一路的风景收进歌里")
        val previewAt150 = read { currentPreviewLyric(it).textSize }
        openFullscreenLyrics()
        clickTag("全屏歌词设置")
        clickNodeDescription("字号增大")
        awaitNode { it.text?.toString() == "160%" }
        assertFalse("maximum size disables further enlargement",
            awaitNode { it.contentDescription?.toString() == "字号增大" }.isEnabled)
        closeLyricsSettings()
        clickTag("返回唱片")

        themeVariants.forEach { (theme, _) ->
            if (read { it.selectedTheme } != theme) { nav(2); selectTheme(theme); nav(3) }
            awaitPreviewLyric("我们把一路的风景收进歌里")
            await("${theme.name} maximum preview size is measured") {
                read { currentPreviewLyric(it).layout != null && abs(currentPreviewLyric(it).textSize - previewAt150 * 160f / 150f) < .2f }
            }
            read { activity ->
                val row = currentPreviewLyric(activity)
                val layout = row.layout ?: throw AssertionError("preview has no measured layout")
                val available = row.height - row.compoundPaddingTop - row.compoundPaddingBottom
                assertTrue("${theme.name} 160% preview contains its full text height: text=${layout.height}, available=$available",
                    layout.height <= available)
                val visible = Rect()
                assertTrue("${theme.name} 160% preview remains visible", row.getGlobalVisibleRect(visible))
                assertTrue("${theme.name} 160% preview is not vertically clipped: visible=$visible, height=${row.height}",
                    visible.height() >= row.height)
            }
            if (theme == MusicTheme.MINIMAL) captured.put(capture(output, "07-max-font-normal-preview.png", theme.name, 3)
                .put("mode", "player").put("fontPercent", 160))

            clickTag(artworkTag(theme))
            awaitFullscreenLyrics()
            awaitCurrentLyric(4, "我们把一路的风景收进歌里")
            read { activity ->
                val row = findTag(activity.window.decorView, "lyric_line_4") as TextView
                val layout = row.layout ?: throw AssertionError("fullscreen lyric has no measured layout")
                val available = row.height - row.compoundPaddingTop - row.compoundPaddingBottom
                assertTrue("${theme.name} 160% fullscreen row contains every text line", layout.height <= available)
                if (theme == MusicTheme.APPLE_MUSIC) assertTrue("large Apple Music lyrics wrap into multiple centered lines", layout.lineCount >= 2)
            }
            assertVisibleLyricsHorizontallyCentered()
            if (theme == MusicTheme.APPLE_MUSIC) captured.put(capture(output, "08-max-font-apple-fullscreen.png", theme.name, 3)
                .put("mode", "fullscreen-lyrics").put("fontPercent", 160))
            assertFalse("${theme.name} font inspection preserves paused music", playback().isPlaying)
            assertEquals(mp3, playback().track?.id)
            clickTag("返回唱片")
        }

        openFullscreenLyrics()
        clickTag("全屏歌词设置")
        repeat(9) { clickNodeDescription("字号减小") }
        awaitNode { it.text?.toString() == "70%" }
        assertFalse("minimum size disables further reduction",
            awaitNode { it.contentDescription?.toString() == "字号减小" }.isEnabled)
        assertEquals(70, savedLyricsFontPercent())
        closeLyricsSettings()
        clickTag("返回唱片")
        assertEquals(previewAt150 * 70f / 150f, read { currentPreviewLyric(it).textSize }, .2f)
        openFullscreenLyrics()
        clickTag("全屏歌词设置")
        clickNodeDescription("恢复默认")
        awaitNode { it.text?.toString() == "100%" }
        closeLyricsSettings()
        clickTag("返回唱片")
        if (captureScreenshots) File(output, "font-limits-screenshot-manifest.json").writeText(JSONObject()
            .put("source", "Android UiAutomation screenshots of production native views")
            .put("screenshots", captured).toString(2))
    }

    private fun seedSongSortStatistics() {
        val statistics = mapOf(
            "夜航.aac" to (1_000L to 3L), "微光.flac" to (6_000L to 1L),
            "慢慢.wav" to (2_000L to 6L), "晚风.mp3" to (5_000L to 2L),
            "沿途.m4a" to (3_000L to 5L), "雨后.ogg" to (4_000L to 4L),
        )
        MusicDatabase(context).use { helper ->
            val database = helper.writableDatabase
            database.beginTransaction()
            try {
                repository.snapshot().tracks.forEach { track ->
                    val (addedAt, playCount) = statistics.getValue(track.fileName)
                    database.execSQL("UPDATE tracks SET added_at = ?, play_count = ? WHERE id = ?",
                        arrayOf(addedAt, playCount - if (track.id == mp3) 1L else 0L, track.id))
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
        // Publish SQL fixture values through the production repository's asynchronous writer.
        repository.recordPlay(mp3)
        await("deterministic sort statistics published") {
            repository.snapshot().tracks.all { track ->
                val (addedAt, playCount) = statistics.getValue(track.fileName)
                track.addedAtMs == addedAt && track.playCount == playCount
            }
        }
    }
    private fun openLibrarySortDialog(): SongSortSettings {
        val selected = read { it.selectedSongSort }
        clickTag("歌曲排序")
        awaitNode { it.text?.toString() == "歌曲排序" }
        SongSort.entries.forEach { sort ->
            val node = awaitNode { it.text?.toString() == sort.label }
            assertTrue("sort criterion is a native single-choice row", node.isCheckable)
            assertEquals("sort dialog checks its saved criterion: ${sort.name}", sort == selected.sort, node.isChecked)
        }
        awaitNode { it.text?.toString() == if (selected.ascending) "改为降序" else "改为升序" }
        return selected
    }
    private fun selectLibrarySort(sort: SongSort) {
        val before = openLibrarySortDialog()
        clickNodeText(sort.label)
        val expected = if (before.sort == sort) before else SongSortSettings(sort, sort == SongSort.NAME)
        await("select sort ${sort.name} through its real dialog row") {
            read { it.window.decorView.hasWindowFocus() && it.selectedSongSort == expected }
        }
    }
    private fun reverseLibrarySort() {
        val before = openLibrarySortDialog()
        clickNodeText(if (before.ascending) "改为降序" else "改为升序")
        await("reverse song sort through its real dialog button") {
            read { it.window.decorView.hasWindowFocus() && it.selectedSongSort == before.copy(ascending = !before.ascending) }
        }
    }
    private fun assertLibrarySongOrder(fileNames: List<String>) {
        val tracks = repository.snapshot().tracks.associateBy { it.fileName }
        val expected = fileNames.map { tracks.getValue(it).id }
        await("displayed library order matches ${fileNames.joinToString()}") { read { it.displayedTrackIds == expected } }
        read { activity ->
            assertEquals("actual song adapter has the sorted result count", expected.size, findList(activity.window.decorView)!!.adapter.count)
            val settings = activity.selectedSongSort
            assertEquals("sort icon announces criterion and direction",
                "歌曲排序：${settings.sort.label}，${if (settings.ascending) "升序" else "降序"}",
                findTag(activity.window.decorView, "歌曲排序")?.contentDescription?.toString())
        }
    }

    private fun launch() {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario!!.onActivity { activity = it }
        await("Activity connected to service") { playback().connected }
        dismissFullscreenOnboarding()
    }
    private fun call(method: String, arg: String? = null) = TestFixtures.call(context, method, arg)
    private fun tree(id: String) = Uri.parse(call("grant", id)!!.getString("treeUri")!!)
    private fun nav(page: Int) { clickTag("nav_$page"); await("page $page") { read { it.displayedPage == page } } }
    private fun setQuery(query: String) {
        edit { activity -> (findTag(activity.window.decorView, "music_search") as EditText).setText(query) }
        instrumentation.waitForIdleSync()
        assertEquals(query, read { it.searchQuery })
    }
    private fun playMp3FromLibrary() {
        nav(0); setQuery("晚风"); clickTag("歌曲")
        await("MP3 row available") { read { findTag(it.window.decorView, "track_$mp3") != null } }
        clickTag("track_$mp3")
        await("MP3 playback through song row") { playback().track?.id == mp3 && playback().isPlaying }
    }
    private fun playFixtureFromLibrary(fileName: String) {
        val track = repository.snapshot().tracks.single { it.fileName == fileName }
        nav(0); setQuery(fileName); clickTag("歌曲")
        await("$fileName row available") { read { findTag(it.window.decorView, "track_${track.id}") != null } }
        clickTag("track_${track.id}")
        await("$fileName playback through song row") { playback().track?.id == track.id && playback().isPlaying }
    }
    private fun awaitFullscreenLyrics() {
        await("fullscreen lyrics fill playback page") {
            read { activity ->
                val decor = activity.window.decorView
                val overlay = findTag(decor, "fullscreen_lyrics")
                activity.displayedPage == 3 && overlay?.isShown == true &&
                    findTag(decor, "nav_0")?.isShown != true && findTag(decor, "vinyl_record")?.isShown != true &&
                    findTag(decor, "album_artwork")?.isShown != true
            }
        }
    }
    private fun queueTag(theme: MusicTheme, fullscreen: Boolean = false) =
        if (fullscreen || theme == MusicTheme.APPLE_MUSIC || theme == MusicTheme.TREASURY) "播放队列" else "队列"

    private fun artworkTag(theme: MusicTheme) = when (theme.playerArtwork) {
        PlayerArtworkStyle.APPLE -> "album_artwork"
        PlayerArtworkStyle.CASSETTE -> "cassette_artwork"
        PlayerArtworkStyle.FUTURE -> "future_artwork"
        else -> "vinyl_record"
    }
    private fun assertFlatArtwork() {
        await("flat square artwork laid out") {
            read { activity ->
                val cover = findTag(activity.window.decorView, "flat_artwork") as? CoverView
                val container = findTag(activity.window.decorView, "vinyl_record")
                cover?.isShown == true && cover.width > 0 && cover.width == cover.height &&
                    container?.isShown == true && container !is RecordView &&
                    findTag(activity.window.decorView, "album_artwork") == null
            }
        }
        assertEquals(0f, read { findTag(it.window.decorView, "flat_artwork")!!.rotation }, .001f)
    }
    private fun openFullscreenLyrics() {
        clickTag(artworkTag(read { it.selectedTheme }))
        awaitFullscreenLyrics()
    }

    private fun openSongForScene(fileName: String) {
        playFixtureFromLibrary(fileName)
        nav(3)
        clickTag("播放或暂停")
        await("pause $fileName for scene selection") { !playback().isPlaying }
        openFullscreenLyrics()
    }
    private fun expectThemeScene(theme: MusicTheme, expected: SpectrumStyle) {
        await("restore ${expected.name} on ${theme.name}") {
            read { it.selectedTheme == theme && it.selectedSpectrumStyle == expected &&
                it.ledStageStyle == expected && it.ledStageAccent == expected.fixedPalette.accent }
        }
    }
    private fun switchSceneTheme(next: MusicTheme, expected: SpectrumStyle) {
        clickTag("全屏歌词主题")
        clickNodeDescription("前往播放器主题")
        clickNodeDescription("主题：${next.label}")
        expectThemeScene(next, expected)
    }
    private fun applySpectrumStyle(style: SpectrumStyle, asDefault: Boolean = false) {
        clickTag("全屏频谱样式")
        clickNodeDescription("频谱样式：${style.label}")
        clickNodeText(if (asDefault) "设为默认" else "应用")
        await("style applied ${style.name}") {
            read { it.selectedSpectrumStyle == style && it.window.decorView.hasWindowFocus() }
        }
        awaitFullscreenLyrics()
    }
    private fun applyLyricMode(mode: LyricMode) {
        clickTag("全屏歌词样式")
        clickNodeDescription("歌词模式：${mode.label}")
        clickNodeText("应用")
        await("lyric mode applied ${mode.name}") {
            read { it.selectedLyricMode == mode && it.window.decorView.hasWindowFocus() }
        }
        awaitFullscreenLyrics()
    }
    private fun assertSquareAlbumCover() {
        await("static square album cover laid out") {
            read { activity ->
                val cover = findTag(activity.window.decorView, "album_cover") as? CoverView
                findTag(activity.window.decorView, "album_artwork")?.isShown == true &&
                    cover?.isShown == true && cover.width > 0 && cover.width == cover.height
            }
        }
        assertNull("Apple Music uses a square cover", read { findTag(it.window.decorView, "vinyl_record") })
        assertEquals(0f, read { findTag(it.window.decorView, "album_cover")!!.rotation }, .001f)
    }
    private fun clickLyricLine(index: Int) {
        // Use the native ListView item callback, just as an actual lyric-row tap does.
        edit { activity ->
            val list = findTag(activity.window.decorView, "fullscreen_lyrics_list") as ListView
            list.setSelection(index + list.headerViewsCount)
        }
        await("seekable lyric row $index laid out") { read { findTag(it.window.decorView, "lyric_line_$index") != null } }
        edit { activity ->
            val list = findTag(activity.window.decorView, "fullscreen_lyrics_list") as ListView
            val row = findTag(list, "lyric_line_$index")!!
            val adapterPosition = list.getPositionForView(row)
            assertTrue("lyric row has an adapter position", adapterPosition >= 0)
            assertTrue("native lyric row tap", list.performItemClick(row, adapterPosition, list.adapter.getItemId(adapterPosition)))
        }
    }
    private fun dragPlaybackProgress(position: Long) {
        val before = playback()
        assertFalse("touch seek starts paused", before.isPlaying)
        assertTrue(before.durationMs > position)
        val bounds = read { activity ->
            val bar = findTag(activity.window.decorView, "playback_seek") as SeekBar
            val origin = IntArray(2).also { bar.getLocationOnScreen(it) }
            val start = origin[0] + bar.paddingLeft.toFloat()
            val span = bar.width - bar.paddingLeft - bar.paddingRight
            floatArrayOf(start + span * before.positionMs / before.durationMs,
                start + span * position / before.durationMs, origin[1] + bar.height / 2f)
        }
        val downAt = SystemClock.uptimeMillis()
        for (step in 0..8) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 8 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action,
                bounds[0] + (bounds[1] - bounds[0]) * step / 8f, bounds[2], 0)
            try { assertTrue("real touch drag on playback progress", instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            if (step < 8) SystemClock.sleep(20)
        }
        await("touch progress drag seeks to $position") { !playback().isPlaying && abs(playback().positionMs - position) < 750 }
    }
    private fun awaitCurrentLyric(index: Int, expectedText: String, timeout: Long = 10_000) {
        await("timed lyric $index highlighted and centered: $expectedText", timeout) {
            read { activity ->
                val list = findTag(activity.window.decorView, "fullscreen_lyrics_list") as? ListView ?: return@read false
                val row = findTag(list, "lyric_line_$index") as? TextView ?: return@read false
                row.isActivated && row.text.toString() == expectedText &&
                    abs((row.top + row.bottom) / 2f - list.height / 2f) <= maxOf(row.height.toFloat(), 80f) &&
                    (0 until list.childCount).map { list.getChildAt(it) }.count { it.isActivated } == 1
            }
        }
    }
    private fun currentPreviewLyric(activity: MainActivity): TextView =
        (findTag(activity.window.decorView, "lyrics_preview") as ViewGroup).getChildAt(1) as TextView
    private fun awaitPreviewLyric(expectedText: String) {
        await("preview lyric: $expectedText") { read { currentPreviewLyric(it).text.toString() == expectedText } }
    }
    private fun savedLyricsFontPercent() = context.getSharedPreferences("music_ui", 0).getInt("lyrics_font_percent", 100)
    private fun savedLyricsOffset(trackId: Long) =
        (context.getSharedPreferences("music_ui", 0).all["lyrics_offset_$trackId"] as? Number)?.toInt() ?: 0
    private fun closeLyricsSettings() {
        clickNodeText("完成")
        await("lyrics settings close") { read { it.window.decorView.hasWindowFocus() } }
    }
    private fun assertVisibleLyricsHorizontallyCentered() {
        read { activity ->
            val decor = activity.window.decorView
            val list = findTag(decor, "fullscreen_lyrics_list") as? ListView
            val rows = if (list != null) (0 until list.childCount).mapNotNull { list.getChildAt(it) as? TextView }
                else listOfNotNull(findTag(decor, "static_lyrics") as? TextView)
            assertTrue("lyrics are visible for alignment checks", rows.isNotEmpty())
            rows.forEach { row ->
                assertEquals("lyric gravity centers text horizontally", Gravity.CENTER_HORIZONTAL,
                    row.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
                val layout = row.layout ?: throw AssertionError("lyric text has no measured layout")
                for (line in 0 until layout.lineCount) {
                    val center = (layout.getLineLeft(line) + layout.getLineRight(line)) / 2f
                    assertEquals("lyric glyphs on line $line are centered", layout.width / 2f, center, 2f)
                }
            }
        }
    }
    private fun swipeLyricsViewport() {
        val bounds = read { activity ->
            val list = findTag(activity.window.decorView, "fullscreen_lyrics_list") as ListView
            val origin = IntArray(2).also { list.getLocationOnScreen(it) }
            floatArrayOf(origin[0] + list.width / 2f, origin[1] + list.height * .72f, origin[1] + list.height * .27f)
        }
        val downAt = SystemClock.uptimeMillis()
        for (step in 0..10) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, bounds[0], bounds[1] + (bounds[2] - bounds[1]) * step / 10f, 0)
            try { assertTrue("real touch scroll in lyric viewport", instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            if (step < 10) SystemClock.sleep(20)
        }
    }
    private fun clickPlaylist(id: Long) {
        // The playlist cards use a horizontal scroller, but their real click listeners remain callable.
        clickTag("playlist_$id")
        await("playlist $id selected") { read { it.selectedPlaylistId == id } }
    }
    private fun verifyPlaylistPreview() {
        val expectedIds = repository.tracksForPlaylist(nightPlaylist).map { it.id }.toSet()
        assertEquals(2, expectedIds.size)
        await("two indexed songs in selected playlist adapter") {
            read { activity ->
                val list = findTag(activity.window.decorView, "playlist_tracks") as? ListView
                val adapter = list?.adapter
                activity.selectedPlaylistId == nightPlaylist && adapter?.count == 2 &&
                    (0 until adapter.count).mapNotNull { (adapter.getItem(it) as? Track)?.id }.toSet() == expectedIds
            }
        }
        edit { activity -> (findTag(activity.window.decorView, "playlist_tracks") as ListView).setSelectionFromTop(0, 0) }
        await("two full playlist rows visible on car display") {
            read { activity ->
                val list = findTag(activity.window.decorView, "playlist_tracks") as ListView
                list.childCount >= 2 && list.getChildAt(0).top >= 0 && list.getChildAt(1).bottom <= list.height
            }
        }
        assertTrue(read { collectText(it.window.decorView).contains("沿途") })
    }
    private fun selectTheme(theme: MusicTheme) {
        clickTag("设置与主题")
        clickNodeDescription("主题：${theme.label}")
        await("theme ${theme.name}") { read { it.selectedTheme == theme } }
        instrumentation.waitForIdleSync()
        // Allow the user-visible theme confirmation toast to disappear before a screenshot.
        SystemClock.sleep(2_300)
    }
    private fun seekThroughAccessibility(position: Long) {
        val initial = playback()
        val duration = initial.durationMs
        assertTrue(duration > position)
        val progress = (position * 1000f / duration).coerceIn(0f, 1000f)
        val seekObserved = AtomicReference<Pair<Long, Long>>()
        val seekLatch = CountDownLatch(1)
        val listener = object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    seekObserved.set(newPosition.positionMs to SystemClock.uptimeMillis())
                    seekLatch.countDown()
                }
            }
        }
        var controller: MediaController? = null
        if (initial.isPlaying) {
            val future = ui { MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
            val active = try { future.get(10, TimeUnit.SECONDS) } catch (failure: Exception) {
                ui { MediaController.releaseFuture(future) }; throw failure
            }
            controller = active
            ui { active.addListener(listener) }
        }
        try {
            val node = awaitNode { it.className?.toString() == "android.widget.SeekBar" }
            val sentAt = SystemClock.uptimeMillis()
            assertTrue(node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress) }))
            val roundTrip = SystemClock.uptimeMillis() - sentAt
            lastSeekDiagnostic = "requested=$position, playing=${initial.isPlaying}, actionRoundTripMs=$roundTrip"
            if (initial.isPlaying) {
                assertTrue("Real MediaController SEEK event; $lastSeekDiagnostic", seekLatch.await(10, TimeUnit.SECONDS))
                val (eventPosition, eventAt) = seekObserved.get()
                assertTrue("SEEK event position=$eventPosition; $lastSeekDiagnostic", abs(eventPosition - position) < 500)
                // A real audio seek can briefly buffer before output resumes.
                await("playback resumes after accessible seek", 10_000) { ui { controller!!.isPlaying } }
                // Position continues advancing during the accessibility IPC; observe the real player,
                // rather than requiring a transient 1.5-second UI snapshot window to remain open.
                val sample = ui { controller!!.currentPosition to SystemClock.uptimeMillis() }
                val expected = eventPosition + (sample.second - eventAt)
                val drift = abs(sample.first - expected)
                lastSeekDiagnostic += ", seekEventPosition=$eventPosition, eventAfterSendMs=${eventAt - sentAt}, sampledPosition=${sample.first}, elapsedAfterEventMs=${sample.second - eventAt}, driftMs=$drift"
                assertTrue("Playback remains active after accessible seek; $lastSeekDiagnostic", ui { controller!!.isPlaying })
                assertEquals(initial.track?.id.toString(), ui { controller!!.currentMediaItem?.mediaId })
                assertTrue("Advancing playback follows actual seek event; $lastSeekDiagnostic", drift < 1_200)
            } else {
                await("paused accessible seek to $position") { val sample = playback(); !sample.isPlaying && abs(sample.positionMs - position) < 500 }
            }
        } finally {
            controller?.let { active -> ui { active.removeListener(listener); active.release() } }
        }
    }
    private fun setDialogInput(value: String) {
        val node = awaitNode { it.className?.toString() == "android.widget.EditText" }
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }))
    }
    private fun assertScaledDialogText(theme: MusicTheme, kind: String, label: String,
        minimumHeight: Int, minimumWidth: Int = 0, startsWith: Boolean = false, touchTargetTag: String? = null): JSONObject {
        fun matches(node: AccessibilityNodeInfo): Boolean {
            val value = node.text?.toString().orEmpty()
            return if (startsWith) value.startsWith(label) else value == label
        }
        var node = awaitNode(::matches)
        if (!node.isVisibleToUser) {
            assertTrue("$kind scrolls into view: $label",
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id))
            node = awaitNode { matches(it) && it.isVisibleToUser }
        }
        // CheckedTextView does not consistently expose accessibility extra rendering information.
        // Public WindowInspector roots allow direct inspection of the same production views.
        val targetClass = node.className?.toString()
        fun findText(view: View): TextView? {
            if (view is TextView && view.isShown && view.accessibilityClassName?.toString() == targetClass) {
                val value = view.text.toString()
                if (if (startsWith) value.startsWith(label) else value == label) return view
            }
            if (view is ViewGroup) for (index in 0 until view.childCount)
                findText(view.getChildAt(index))?.let { return it }
            return null
        }
        var actual: Pair<Float, Rect>? = null
        await("$kind actual TextView in focused dialog: $label") {
            actual = ui {
                WindowInspector.getGlobalWindowViews().asReversed()
                    .filter { it.isShown && it.hasWindowFocus() }
                    .firstNotNullOfOrNull(::findText)?.let { text ->
                        var target: View = text
                        if (touchTargetTag != null) {
                            while (target.tag != touchTargetTag && target.parent is View) target = target.parent as View
                            assertEquals("$kind has expected touch target", touchTargetTag, target.tag)
                        }
                        val bounds = Rect()
                        if (target.getGlobalVisibleRect(bounds) && !bounds.isEmpty) text.textSize to bounds else null
                    }
            }
            actual != null
        }
        val (textSizePixels, bounds) = actual!!
        val metrics = context.resources.displayMetrics
        val scale = (metrics.widthPixels / metrics.density / 600f).coerceIn(.82f, 2.4f)
        val expectedTextPixels = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f * scale, metrics)
        assertEquals("${theme.name} $kind uses app-scaled text at ${metrics.densityDpi} DPI: $label",
            expectedTextPixels, textSizePixels, .5f)
        assertTrue("${theme.name} $kind meets scaled touch height: $label; $bounds",
            bounds.height() >= (minimumHeight * scale * metrics.density).toInt())
        if (minimumWidth > 0) assertTrue("${theme.name} $kind meets scaled touch width: $label; $bounds",
            bounds.width() >= (minimumWidth * scale * metrics.density).toInt())
        return JSONObject().put("theme", theme.name).put("kind", kind).put("text", node.text)
            .put("textSizePixels", textSizePixels).put("expectedTextSizePixels", expectedTextPixels)
            .put("widthPixels", bounds.width()).put("heightPixels", bounds.height())
    }
    private fun clickNodeText(value: String, startsWith: Boolean = false) {
        val node = awaitNode { val text = it.text?.toString().orEmpty(); if (startsWith) text.startsWith(value) else text == value }
        clickAccessible(node, value)
        instrumentation.waitForIdleSync()
    }
    private fun clickNodeDescription(value: String) {
        clickAccessible(visibleDescription(value), value)
        instrumentation.waitForIdleSync()
    }
    private fun visibleDescription(value: String): AccessibilityNodeInfo {
        var node = awaitNode { it.contentDescription?.toString() == value }
        if (!node.isVisibleToUser) {
            assertTrue("Scroll accessibility node into view: $value", node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id))
            node = awaitNode { it.contentDescription?.toString() == value && it.isVisibleToUser }
        }
        return node
    }
    private fun clickAccessible(node: AccessibilityNodeInfo, description: String) {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        assertNotNull("Clickable accessibility node: $description", target)
        assertTrue("Click accessibility node: $description", target!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        await("accessibility node", 10_000) {
            // A fresh Android emulator opens a SystemUI immersive-mode tutorial above the app.
            // Confirm that real system button rather than altering the shipped app or shell settings.
            if (dismissFullscreenOnboarding()) return@await false
            instrumentation.uiAutomation.rootInActiveWindow?.let { found = findNode(it, predicate) }
            found != null
        }
        return found!!
    }
    private fun dismissFullscreenOnboarding(): Boolean {
        val automation = instrumentation.uiAutomation
        val roots = buildList {
            automation.rootInActiveWindow?.let { add(it) }
            automation.windows.forEach { window -> window.root?.let { add(it) } }
        }
        roots.forEach { root ->
            val tutorial = findNode(root) { node ->
                node.packageName?.toString() == "com.android.systemui" &&
                    (node.viewIdResourceName == "com.android.systemui:id/immersive_cling" ||
                        node.text?.toString() == "Viewing full screen")
            }
            if (tutorial == null) return@forEach
            val confirmation = findNode(root) { node ->
                node.packageName?.toString() == "com.android.systemui" &&
                    (node.viewIdResourceName == "com.android.systemui:id/ok" ||
                        node.text?.toString() in setOf("Got it", "GOT IT", "知道了", "我知道了"))
            }
            if (confirmation != null) {
                var clickable: AccessibilityNodeInfo? = confirmation
                while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(200)
                    return true
                }
            }
        }
        return false
    }
    private fun findNode(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (index in 0 until node.childCount) node.getChild(index)?.let { child -> findNode(child, predicate)?.let { return it } }
        return null
    }
    private fun clickTag(tag: String) {
        await("real view tagged $tag", 10_000) { read { findTag(it.window.decorView, tag) != null } }
        edit { activity -> assertTrue("Perform click on $tag", findTag(activity.window.decorView, tag)!!.performClick()) }
    }
    private fun findTag(view: View, tag: String): View? {
        if (view.tag == tag) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findTag(view.getChildAt(index), tag)?.let { return it }
        return null
    }
    private fun findList(view: View): ListView? {
        if (view is ListView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findList(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun collectText(view: View): List<String> = buildList {
        if (view is TextView) add(view.text.toString())
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(collectText(view.getChildAt(index)))
    }
    private fun focusedWindowRoots(): List<View> = WindowInspector.getGlobalWindowViews().asReversed()
        .filter { it.isShown && it.hasWindowFocus() }
    private fun assertPlaylistChoiceCover(id: Long, expectedName: String, expectedPath: String?) {
        val requestedField = CoverView::class.java.getDeclaredField("requested").apply { isAccessible = true }
        val bitmapField = CoverView::class.java.getDeclaredField("cover").apply { isAccessible = true }
        await("playlist $id binds its cover or empty placeholder") {
            ui {
                val row = focusedWindowRoots().firstNotNullOfOrNull { findTag(it, "playlist_choice_$id") }
                    ?: return@ui false
                val cover = findTag(row, "playlist_choice_cover_$id") as? CoverView ?: return@ui false
                val bitmap = bitmapField.get(cover) as? Bitmap
                val bitmapReady = if (expectedPath == null) bitmap == null else bitmap?.isRecycled == false
                cover.isShown && cover.width > 0 && requestedField.get(cover) == expectedPath &&
                    bitmapReady
            }
        }
        ui {
            val row = focusedWindowRoots().firstNotNullOfOrNull { findTag(it, "playlist_choice_$id") }!!
            val name = findTag(row, "playlist_choice_name_$id") as TextView
            val cover = findTag(row, "playlist_choice_cover_$id") as CoverView
            assertEquals("playlist name matches its cover row", expectedName, name.text.toString())
            assertEquals("playlist artwork remains square", cover.width, cover.height)
            assertTrue("playlist artwork is visible", cover.isShown && cover.width > 0)
            val metrics = context.resources.displayMetrics
            val scale = (metrics.widthPixels / metrics.density / 600f).coerceIn(.82f, 2.4f)
            assertTrue("playlist cover row keeps its scaled touch height", row.height >= (80f * scale * metrics.density).toInt())
            assertEquals("playlist name follows app text scaling", TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f * scale, metrics), name.textSize, .5f)
        }
    }
    private fun assertVisiblePlaylistChoiceCovers(list: ListView, playlists: Map<Long, UserPlaylist>) {
        val ids = ui {
            (0 until list.childCount).mapNotNull { index ->
                list.getChildAt(index).tag?.toString()?.removePrefix("playlist_choice_")?.toLongOrNull()
            }
        }
        assertTrue("scroll leaves actual playlist cover rows visible", ids.isNotEmpty())
        ids.forEach { id ->
            val playlist = playlists.getValue(id)
            assertPlaylistChoiceCover(id, playlist.name, playlist.coverPath)
        }
    }
    private fun assertPlaylistPickerRebindsConvertedRows(list: ListView) {
        val adapter = ui { list.adapter }
        val populatedIndex = ui { (0 until adapter.count).first { (adapter.getItem(it) as? UserPlaylist)?.coverPath != null } }
        val emptyIndex = ui { (0 until adapter.count).first { index ->
            val playlist = adapter.getItem(index) as? UserPlaylist
            playlist != null && playlist.coverPath == null
        } }
        val populated = ui { adapter.getItem(populatedIndex) as UserPlaylist }
        val empty = ui { adapter.getItem(emptyIndex) as UserPlaylist }
        val row = ui { adapter.getView(populatedIndex, null, list) }
        val cover = ui { findTag(row, "playlist_choice_cover_${populated.id}") as CoverView }
        val requestedField = CoverView::class.java.getDeclaredField("requested").apply { isAccessible = true }
        val bitmapField = CoverView::class.java.getDeclaredField("cover").apply { isAccessible = true }
        await("converted production row initially loads real artwork") {
            ui { requestedField.get(cover) == populated.coverPath && (bitmapField.get(cover) as? Bitmap)?.isRecycled == false }
        }

        ui {
            assertSame("adapter reuses the supplied production row", row, adapter.getView(emptyIndex, row, list))
            assertEquals("empty playlist updates the recycled name", empty.name,
                (findTag(row, "playlist_choice_name_${empty.id}") as TextView).text.toString())
            assertNull("empty playlist clears the previous cover request", requestedField.get(cover))
            assertNull("empty playlist clears the previous bitmap", bitmapField.get(cover))
            assertEquals("empty playlist keeps its placeholder visible", View.VISIBLE, cover.visibility)

            assertSame("new action reuses the supplied production row", row, adapter.getView(adapter.count - 1, row, list))
            assertEquals("new action replaces the playlist row tag", "playlist_choice_new", row.tag)
            assertEquals("new action replaces the recycled name", "＋ 新建歌单",
                (findTag(row, "playlist_choice_name_new") as TextView).text.toString())
            assertNull("new action clears old cover tags", cover.tag)
            assertNull("new action preserves no old bitmap", bitmapField.get(cover))
            assertEquals("new action hides album artwork", View.GONE, cover.visibility)

            assertSame("populated playlist can reuse the new-action row", row, adapter.getView(populatedIndex, row, list))
            assertEquals("returning to playlist restores cover visibility", View.VISIBLE, cover.visibility)
            assertEquals("returning to playlist restores cover tag", "playlist_choice_cover_${populated.id}", cover.tag)
            assertEquals("returning to playlist restores cover request", populated.coverPath, requestedField.get(cover))
        }
        await("rebound production row reloads its correct artwork") {
            ui { (bitmapField.get(cover) as? Bitmap)?.isRecycled == false }
        }
    }
    private fun edit(action: (MainActivity) -> Unit) { read(action) }
    private fun <T> read(action: (MainActivity) -> T): T {
        // ActivityScenario.onActivity waits for global UI idleness; a continuously rotating record
        // can delay that wait until the sampled playback window has already passed. Read on the
        // main thread directly, using ActivityScenario only to reacquire a recreated Activity.
        if (ui { activity == null || activity!!.isDestroyed }) scenario!!.onActivity { activity = it }
        return ui { action(activity!!) }
    }
    private fun <T> ui(action: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(action()) }
        return result.get()
    }
    private fun playback() = read { it.playbackState }
    private fun await(description: String, timeout: Long = 30_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        val snapshot = repository.snapshot()
        val uiStatus = if (scenario == null) "Activity not launched" else runCatching {
            read {
                val list = findList(it.window.decorView)
                val content = it.window.decorView.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
                val lyricsList = findTag(it.window.decorView, "fullscreen_lyrics_list") as? ListView
                val lyricsDiagnostic = lyricsList?.let { lyrics ->
                    val rows = (0 until lyrics.childCount).joinToString { index ->
                        lyrics.getChildAt(index).let { row -> "${row.tag}:top=${row.top},bottom=${row.bottom},selected=${row.isSelected},activated=${row.isActivated}" }
                    }
                    "lyricsHeight=${lyrics.height}, lyricsPaddingTop=${lyrics.paddingTop}, lyricsPaddingBottom=${lyrics.paddingBottom}, lyricsFirstVisiblePosition=${lyrics.firstVisiblePosition}, lyricsRows=[$rows]"
                } ?: "fullscreen lyric list absent"
                "page=${it.displayedPage}, theme=${it.selectedTheme}, playlist=${it.selectedPlaylistId}, adapterCount=${list?.adapter?.count}, listHeight=${list?.height}, visibleRows=${list?.childCount}, firstRowHeight=${list?.getChildAt(0)?.height}, contentHeight=${content?.height}, safeTop=${content?.paddingTop}, track=${it.playbackState.track?.id}, playing=${it.playbackState.isPlaying}, position=${it.playbackState.positionMs}; $lyricsDiagnostic"
            }
        }.getOrDefault("Activity unavailable")
        if (captureScreenshots) runCatching {
            val directory = captureDirectory("screenshots")
            val image = instrumentation.uiAutomation.takeScreenshot()
            image?.let { bitmap ->
                File(directory, "failure-ui-state.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        throw AssertionError("Timed out waiting for $description; sources=${snapshot.sources.joinToString { "${it.id}:${it.status}:${it.songCount}" }}, tracks=${snapshot.tracks.size}; $uiStatus; seek={$lastSeekDiagnostic}; activeWindow=${instrumentation.uiAutomation.rootInActiveWindow?.packageName}")
    }
    private fun capture(directory: File, fileName: String, theme: String, page: Int, requireMainFocus: Boolean = true): JSONObject {
        if (!captureScreenshots) return JSONObject().put("file", fileName).put("captureSkipped", true)
            .put("theme", theme).put("page", page)
        await("fullscreen tutorial dismissed", 5_000) { !dismissFullscreenOnboarding() }
        instrumentation.waitForIdleSync()
        if (requireMainFocus) await("main Activity owns screenshot focus: $fileName", 5_000) { read { it.window.decorView.hasWindowFocus() } }
        // View callbacks finish before RenderThread presents the new player/lyric frame.
        SystemClock.sleep(250)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        assertNotNull("Actual UI screenshot: $fileName", bitmap)
        val screenshot = bitmap!!
        File(directory, fileName).outputStream().use { assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val metadata = JSONObject().put("file", fileName).put("width", screenshot.width).put("height", screenshot.height)
            .put("theme", theme).put("page", page).put("track", playback().track?.title).put("positionMs", playback().positionMs)
        screenshot.recycle()
        return metadata
    }
    private fun captureDirectory(name: String) = File(context.getExternalFilesDir(null), name).apply {
        if (captureScreenshots) mkdirs()
    }
}
