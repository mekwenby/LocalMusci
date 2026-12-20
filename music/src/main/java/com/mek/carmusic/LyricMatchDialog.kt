package com.mek.carmusic

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

/** User-triggered online lyric search, preview and apply dialog. Network requests only run here. */
internal class LyricMatchDialog(
    private val activity: Activity,
    private val theme: MusicTheme,
    private val scale: Float,
    private val track: Track,
    private val repository: MusicRepository,
    private var matched: MatchedLyrics?,
    private val canEmbedMp3: Boolean,
    private val settings: LyricMatchSettings,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "localmusic-lyric-dialog").apply { isDaemon = true }
    }
    private var generation = 0
    private var closed = false
    private var busy = false
    private var applying = false
    private lateinit var dialog: AlertDialog
    private lateinit var query: EditText
    private lateinit var status: TextView
    private lateinit var matchedStatus: TextView
    private lateinit var removeButton: View
    private lateinit var results: ListView
    private var candidates: List<LyricCandidate> = emptyList()
    private var confirmDialog: AlertDialog? = null

    private val dialogTheme: Int
        get() = if (theme.light) android.R.style.Theme_Material_Light_Dialog_Alert
        else android.R.style.Theme_Material_Dialog_Alert

    private fun dp(value: Int) = (value * scale * activity.resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float, color: Int = theme.text, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size * scale
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            includeFontPadding = false
        }

    private fun actionButton(value: String, tag: String, primary: Boolean = false, action: () -> Unit) =
        label(value, 15f, if (primary) theme.accentText else theme.accent, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = if (primary) GradientDrawable().apply {
                cornerRadius = dp(13).toFloat()
                setColor(theme.accent)
            } else theme.control(dp(13).toFloat())
            isClickable = true
            isFocusable = true
            contentDescription = value
            this.tag = tag
            setOnClickListener { action() }
        }

    private fun badge(value: String): TextView = label(value, 11f, theme.accent, true).apply {
        background = theme.control(dp(8).toFloat())
        setPadding(dp(6), dp(2), dp(6), dp(3))
        gravity = Gravity.CENTER
    }

    private fun addBadge(row: LinearLayout, value: String) {
        row.addView(badge(value), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(5) })
    }

    private fun formatTime(ms: Long): String {
        val seconds = ms.coerceAtLeast(0L) / 1000L
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60L, seconds % 60L)
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = candidates.size
        override fun getItem(position: Int): Any = candidates[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val candidate = candidates[position]
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(11))
                minimumHeight = dp(76)
                background = theme.card(dp(12).toFloat(), false)
                tag = "lyric_candidate_${candidate.provider.name}_${candidate.remoteId}"
            }
            val top = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(badge(candidate.provider.label))
            if (candidate.hasWordTiming == true) addBadge(top, "逐字")
            if (candidate.hasSynced == true) addBadge(top, "同步")
            if (candidate.hasTranslation == true) addBadge(top, "翻译")
            if (candidate.score >= 75) addBadge(top, "匹配 ${candidate.score.coerceIn(0, 100)}%")
            else addBadge(top, "${candidate.score.coerceIn(0, 100)}%")
            row.addView(top)
            row.addView(label(candidate.title, 17f, theme.text, true).apply {
                setPadding(0, dp(6), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val detail = listOfNotNull(
                candidate.artist.takeIf { it.isNotBlank() },
                candidate.album.takeIf { it.isNotBlank() },
                candidate.durationMs.takeIf { it > 0L }?.let(::formatTime),
            ).joinToString(" · ").ifBlank { "未知歌手" }
            row.addView(label(detail, 13f, theme.muted).apply {
                setPadding(0, dp(4), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            return row
        }
    }

    fun show() {
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(8))
            tag = "lyric_match_dialog"
        }
        body.addView(label("${track.title} · ${track.artist}", 15f, theme.muted).apply {
            setPadding(dp(2), 0, dp(2), dp(8))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })

        val matchedRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        matchedStatus = label("", 13f, theme.accent).apply {
            tag = "lyric_match_current"
            setPadding(dp(2), 0, dp(6), 0)
            maxLines = 2
        }
        removeButton = actionButton("移除匹配歌词", "lyric_match_remove") { removeMatched() }
        matchedRow.addView(matchedStatus, LinearLayout.LayoutParams(0, -2, 1f))
        matchedRow.addView(removeButton, LinearLayout.LayoutParams(-2, -2))
        body.addView(matchedRow)

        val queryRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        query = EditText(activity).apply {
            setText(LyricSearchQuery.from(track).keyword)
            setSelection(text.length)
            hint = "歌名 歌手"
            textSize = 16f * scale
            setTextColor(theme.text)
            setHintTextColor(theme.muted)
            setSingleLine(true)
            backgroundTintList = ColorStateList.valueOf(theme.accent)
            tag = "lyric_match_query"
            contentDescription = "歌词搜索关键词"
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    startSearch()
                    true
                } else false
            }
        }
        queryRow.addView(query, LinearLayout.LayoutParams(0, dp(48), 1f))
        queryRow.addView(actionButton("搜索", "lyric_match_search", primary = true) { startSearch() },
            LinearLayout.LayoutParams(-2, dp(46)).apply { leftMargin = dp(8) })
        body.addView(queryRow)

        val providerNote = if (settings.enabledProviders.isEmpty()) "未启用歌词源" else settings.summary
        body.addView(label("歌词源：$providerNote · 翻译：${if (settings.includeTranslation) "开" else "关"}", 12f, theme.muted).apply {
            setPadding(dp(2), dp(5), dp(2), dp(3))
        })
        status = label("点击“搜索”联网查找歌词。", 13f, theme.muted).apply {
            tag = "lyric_match_status"
            setPadding(dp(2), dp(2), dp(2), dp(8))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        body.addView(status)

        candidates = emptyList()
        results = ListView(activity).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(6)
            setSelector(android.R.color.transparent)
            cacheColorHint = theme.panel
            tag = "lyric_match_results"
            adapter = this@LyricMatchDialog.adapter
            setOnItemClickListener { _, _, position, _ ->
                candidates.getOrNull(position)?.let(::previewCandidate)
            }
        }
        body.addView(results, LinearLayout.LayoutParams(-1, 0, 1f))

        dialog = AlertDialog.Builder(activity, dialogTheme)
            .setCustomTitle(label("搜索歌词", 22f, theme.text, true).apply {
                setPadding(dp(20), dp(16), dp(20), dp(8))
            })
            .setView(body)
            .setNegativeButton("关闭", null)
            .create()
        dialog.setOnDismissListener {
            if (!closed) {
                closed = true
                generation++
            }
            confirmDialog?.dismiss()
            confirmDialog = null
            worker.shutdownNow()
        }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(theme.card(dp(theme.dialogRadiusDp).toFloat(), false))
            setLayout(
                (activity.resources.displayMetrics.widthPixels * .94f).toInt(),
                (activity.resources.displayMetrics.heightPixels * .86f).toInt(),
            )
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
            setTextColor(theme.accent)
            textSize = 16f * scale
            minHeight = dp(48)
        }
        updateMatchedStatus()
        startSearch()
    }

    fun dismiss() {
        if (closed) return
        closed = true
        generation++
        confirmDialog?.dismiss()
        confirmDialog = null
        worker.shutdownNow()
        if (::dialog.isInitialized) dialog.dismiss()
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    private fun updateMatchedStatus() {
        val current = matched
        if (current == null) {
            matchedStatus.text = "尚未匹配在线歌词"
            matchedStatus.setTextColor(theme.muted)
            removeButton.visibility = View.GONE
        } else {
            val where = if (current.embeddedAt > 0L) "已嵌入 MP3" else "仅保存在应用内"
            val embeddedText = if (current.hasWordTiming) " · 逐字" else ""
            matchedStatus.text = "当前匹配：${current.providerLabel} · ${current.title} - ${current.artist} · $where$embeddedText"
            matchedStatus.setTextColor(theme.accent)
            removeButton.visibility = View.VISIBLE
        }
    }

    private fun startSearch() {
        if (closed || busy) return
        val keyword = query.text.toString().trim()
        if (keyword.isBlank()) {
            status.text = "请输入歌名或歌手"
            return
        }
        val enabled = settings.enabledProviders
        if (enabled.isEmpty()) {
            status.text = "请先在 设置与主题 → 歌词源与匹配 中启用至少一个歌词源"
            return
        }
        busy = true
        candidates = emptyList()
        adapter.notifyDataSetChanged()
        status.text = "正在搜索 ${enabled.joinToString("、") { it.label }}…"
        val requestGeneration = generation
        val searchQuery = LyricSearchQuery.from(track, keyword)
        repository.searchLyrics(searchQuery, enabled).whenComplete { outcome, error ->
            main.post {
                if (closed || requestGeneration != generation) return@post
                busy = false
                if (error != null || outcome == null) {
                    status.text = error?.message?.takeIf { it.isNotBlank() } ?: "搜索失败，请稍后重试"
                    return@post
                }
                candidates = outcome.candidates
                adapter.notifyDataSetChanged()
                val lines = ArrayList<String>()
                lines.add(if (candidates.isEmpty()) "没有找到匹配歌词" else "找到 ${candidates.size} 条结果，点击选择")
                outcome.failures.forEach { (provider, message) -> lines.add("${provider.label}：$message") }
                status.text = lines.joinToString("\n")
            }
        }
    }

    private fun previewCandidate(candidate: LyricCandidate) {
        if (closed || busy) return
        busy = true
        status.text = "正在获取歌词预览（${candidate.provider.label}）…"
        val requestGeneration = generation
        repository.previewLyrics(candidate, settings.includeTranslation).whenComplete { fetched, error ->
            main.post {
                if (closed || requestGeneration != generation) return@post
                busy = false
                if (error != null || fetched == null) {
                    status.text = error?.message?.takeIf { it.isNotBlank() } ?: "获取歌词失败"
                    return@post
                }
                status.text = "点击结果选择歌词。"
                showConfirm(candidate, fetched)
            }
        }
    }

    private fun showConfirm(candidate: LyricCandidate, fetched: LyricFetchResult) {
        val parsed = runCatching { LyricsReader.parse(fetched.lrc) }.getOrNull()
        val previewText = when {
            parsed == null -> ""
            parsed.synced -> parsed.lines.take(12).joinToString("\n") { it.text }
            else -> parsed.plainText.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.take(12).joinToString("\n")
        }.ifBlank { LyricMatchLogic.plainPreview(fetched.lrc) }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(8))
        }
        val meta = buildString {
            append("来源：${candidate.provider.label}")
            append(" · 匹配度 ${candidate.score.coerceIn(0, 100)}%")
            if (fetched.hasWordTiming) append(" · 逐字")
            if (fetched.hasTranslation) append(" · 含翻译")
        }
        body.addView(label(meta, 14f, theme.accent, true))
        body.addView(label(
            listOf(candidate.title, candidate.artist, candidate.album).filter { it.isNotBlank() }.joinToString(" · "),
            15f, theme.text, true,
        ).apply { setPadding(0, dp(6), 0, 0) })
        if (candidate.durationMs > 0L) {
            body.addView(label("时长 ${formatTime(candidate.durationMs)}", 12f, theme.muted).apply {
                setPadding(0, dp(4), 0, dp(6))
            })
        }
        val previewBox = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            background = theme.control(dp(11).toFloat())
            setPadding(dp(11), dp(9), dp(11), dp(9))
            addView(label(previewText.ifBlank { "（无预览）" }, 14f, theme.text).apply {
                setLineSpacing(dp(4).toFloat(), 1f)
                tag = "lyric_preview"
            }, LinearLayout.LayoutParams(-1, -2))
        }
        body.addView(previewBox, LinearLayout.LayoutParams(-1, dp(190)).apply {
            topMargin = dp(4)
            bottomMargin = dp(8)
        })
        val embedCheck: CheckBox?
        if (canEmbedMp3) {
            embedCheck = CheckBox(activity).apply {
                text = "同时写入 MP3 标签（保留封面等原有标签，不改动音频）"
                textSize = 14f * scale
                setTextColor(theme.text)
                buttonTintList = ColorStateList.valueOf(theme.accent)
                isChecked = true
                tag = "lyric_embed_checkbox"
            }
            body.addView(embedCheck)
            body.addView(label("取消勾选则只保存到应用内；写入会替换旧的歌词帧。", 12f, theme.muted).apply {
                setPadding(dp(2), dp(2), dp(2), 0)
                setLineSpacing(dp(3).toFloat(), 1f)
            })
        } else {
            embedCheck = null
            body.addView(label("当前歌曲不是内置文件夹中的 MP3，或来源只读，歌词仅保存到应用内。", 12f, theme.muted).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
            })
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        }
        val confirm = AlertDialog.Builder(activity, dialogTheme)
            .setCustomTitle(label("应用歌词", 21f, theme.text, true).apply {
                setPadding(dp(20), dp(16), dp(20), dp(8))
            })
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("应用", null)
            .create()
        confirm.setOnDismissListener {
            if (confirmDialog === confirm) confirmDialog = null
            applying = false
        }
        confirm.show()
        confirmDialog = confirm
        confirm.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * .9f).toInt(),
            (activity.resources.displayMetrics.heightPixels * .78f).toInt(),
        )
        listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE).forEach { which ->
            confirm.getButton(which).apply {
                setTextColor(theme.accent)
                textSize = 16f * scale
                minHeight = dp(48)
            }
        }
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (applying || closed) return@setOnClickListener
            applying = true
            confirm.setCancelable(false)
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            confirm.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).text = "正在应用…"
            val embedRequested = embedCheck?.isChecked == true
            val requestGeneration = generation
            repository.applyMatchedLyrics(
                track = track,
                candidate = candidate,
                embedToMp3 = embedRequested,
                includeTranslation = settings.includeTranslation,
                prefetched = fetched,
            ).whenComplete { result, error ->
                main.post {
                    applying = false
                    if (closed || requestGeneration != generation) return@post
                    if (error != null || result == null) {
                        confirm.setCancelable(true)
                        confirm.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                        confirm.getButton(AlertDialog.BUTTON_POSITIVE).text = "应用"
                        val message = error?.message?.takeIf { it.isNotBlank() } ?: "应用歌词失败"
                        status.text = message
                        toast(message)
                        return@post
                    }
                    matched = result.record
                    updateMatchedStatus()
                    confirm.dismiss()
                    val message = when {
                        result.embedded -> "歌词已保存，并已写入 MP3 标签"
                        embedRequested && result.embedMessage != null -> "歌词已保存到应用内；写入 MP3 未完成：${result.embedMessage}"
                        else -> "歌词已保存到应用内"
                    }
                    status.text = message
                    toast(message)
                }
            }
        }
    }

    private fun removeMatched() {
        if (closed) return
        val current = matched ?: return
        val dialog = AlertDialog.Builder(activity, dialogTheme)
            .setTitle("移除匹配歌词？")
            .setMessage("仅移除应用内为这首歌保存的歌词（${current.providerLabel}）；MP3 内已嵌入的歌词不会删除。")
            .setNegativeButton("取消", null)
            .setPositiveButton("移除") { _, _ ->
                worker.execute {
                    val result = runCatching { repository.removeMatchedLyrics(track) }
                    main.post {
                        if (closed) return@post
                        result.onSuccess {
                            matched = null
                            updateMatchedStatus()
                            status.text = "已移除匹配歌词；已写入 MP3 的歌词不会被删除。"
                        }.onFailure { error ->
                            val message = error.message?.takeIf { it.isNotBlank() } ?: "移除匹配歌词失败"
                            status.text = message
                            toast(message)
                        }
                    }
                }
            }
            .create()
        dialog.show()
        listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE).forEach { which ->
            dialog.getButton(which).apply {
                setTextColor(theme.accent)
                textSize = 16f * scale
                minHeight = dp(48)
            }
        }
    }
}
