package com.mek.carmusic

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.io.File
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

/** A read-only folder chooser that does not require an installed system file manager. */
class LocalDirectoryPicker(
    private val activity: Activity,
    private val theme: MusicTheme,
    private val scale: Float,
    private val requestAccess: () -> Unit,
    private val chosen: (File) -> Unit,
) {
    private data class Entry(val directory: File, val label: String, val detail: String)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var closed = false
    private var current: File? = null
    private var selectable = false
    private var entries = emptyList<Entry>()
    private lateinit var dialog: AlertDialog
    private lateinit var path: EditText
    private lateinit var status: TextView
    private lateinit var up: TextView
    private lateinit var list: ListView
    private val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val entry = entries[position]
            return LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(10), dp(12)); minimumHeight = dp(74)
                contentDescription = "文件夹：${entry.label}"; tag = "local_folder_${entry.directory.absolutePath}"
                addView(IconView(activity, "folder", theme.accent), LinearLayout.LayoutParams(dp(42), dp(42)))
                val labels = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0)
                    addView(label(entry.label, 19f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                    addView(label(entry.detail, 12f, theme.muted).apply { setPadding(0, dp(5), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE })
                }
                addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                addView(IconView(activity, "next", theme.muted), LinearLayout.LayoutParams(dp(25), dp(25)))
            }
        }
    }
    private fun dp(value: Int) = (value * scale * activity.resources.displayMetrics.density).toInt()
    private fun label(value: String, size: Float, color: Int = theme.text) = TextView(activity).apply {
        text = value; textSize = size * scale; setTextColor(color); includeFontPadding = false
    }
    private fun action(value: String, onClick: () -> Unit) = label(value, 14f, theme.accent).apply {
        gravity = Gravity.CENTER; minimumHeight = dp(46); setPadding(dp(10), dp(7), dp(10), dp(7))
        background = theme.control(dp(10).toFloat()); isClickable = true; isFocusable = true
        contentDescription = value; tag = value; setOnClickListener { onClick() }
    }

    fun dismiss() { if (::dialog.isInitialized) dialog.dismiss() }

    fun show(initial: File? = null) {
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)); tag = "local_directory_picker"
        }
        val tools = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        tools.addView(action("存储位置") { load(null) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        up = action("上一级") { load(current?.parentFile) }
        tools.addView(up, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(7) })
        tools.addView(action("刷新") { load(current) }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(7) })
        body.addView(tools)
        val pathRow = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
        path = EditText(activity).apply {
            hint = "可输入完整路径，例如 /storage/emulated/0/Music"; textSize = 14f * scale
            setTextColor(theme.text); setHintTextColor(theme.muted); setSingleLine(true)
            backgroundTintList = ColorStateList.valueOf(theme.accent); tag = "local_directory_path"
            contentDescription = "文件夹完整路径"; imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_GO) { navigateToInputPath(); true } else false
            }
        }
        pathRow.addView(path, LinearLayout.LayoutParams(0, dp(50), 1f))
        pathRow.addView(action("前往") { navigateToInputPath() }, LinearLayout.LayoutParams(dp(66), dp(46)))
        body.addView(pathRow)
        status = label("", 13f, theme.muted).apply { setPadding(dp(3), dp(10), dp(3), dp(10)); setLineSpacing(dp(4).toFloat(), 1f); tag = "local_directory_status" }
        body.addView(status)
        list = ListView(activity).apply {
            divider = null; setSelector(android.R.color.transparent); cacheColorHint = theme.panel
            tag = "local_directory_list"; adapter = this@LocalDirectoryPicker.adapter
            setOnItemClickListener { _, _, position, _ -> entries.getOrNull(position)?.let { load(it.directory) } }
        }
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(action("存储访问权限") { dialog.dismiss(); requestAccess() }, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(7) })
        dialog = AlertDialog.Builder(activity, if (theme.light) android.R.style.Theme_Material_Light_Dialog_Alert else android.R.style.Theme_Material_Dialog_Alert)
            .setCustomTitle(label("选择音乐文件夹", 23f).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(dp(20), dp(18), dp(20), dp(10)) })
            .setView(body).setNegativeButton("取消", null).setPositiveButton("选择此文件夹", null).create()
        dialog.setOnDismissListener { closed = true; generation++; worker.shutdownNow(); main.removeCallbacksAndMessages(null) }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(theme.card(dp(theme.dialogRadiusDp).toFloat()))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            setLayout((activity.resources.displayMetrics.widthPixels * .94f).toInt(), (activity.resources.displayMetrics.heightPixels * .85f).toInt())
        }
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE).forEach { which ->
            dialog.getButton(which).apply { setTextColor(theme.accent); textSize = 16f * scale; minHeight = dp(48) }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            tag = "选择此文件夹"
            setOnClickListener { current?.takeIf { selectable }?.let { directory -> dialog.dismiss(); chosen(directory) } }
        }
        load(initial)
    }

    private fun navigateToInputPath() {
        val value = path.text.toString().trim()
        if (!value.startsWith('/')) { path.error = "请输入以 / 开头的完整文件夹路径"; return }
        (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(path.windowToken, 0)
        load(File(value))
    }

    private fun load(directory: File?) {
        if (closed || activity.isDestroyed) return
        val request = ++generation
        selectable = false; dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        status.text = "正在读取文件夹…"
        worker.execute {
            var resolved: File? = null
            var canChoose = false
            val result = runCatching {
                val volumes = LocalStorageAccess.roots(activity)
                resolved = directory?.canonicalFile
                val folder = resolved
                if (folder == null) return@runCatching volumes.map { Entry(it.directory, it.label, it.directory.absolutePath) } to
                    if (volumes.isEmpty()) "未发现可访问的存储位置。请连接U盘、检查存储权限，或输入音乐文件夹完整路径。" else "选择内置存储或U盘，然后进入音乐文件夹"
                require(folder.path !in setOf("/", "/storage", "/mnt", "/proc", "/sys", "/dev", "/data", "/system", "/vendor")) { "请选择存储设备中的具体音乐文件夹" }
                when (LocalStorageAccess.statusForDirectory(activity, folder)) {
                    SourceStatus.PERMISSION_REQUIRED -> throw SecurityException("无法读取此文件夹，请检查存储访问权限")
                    SourceStatus.OFFLINE -> throw IllegalArgumentException("文件夹不存在或存储设备未连接")
                    else -> Unit
                }
                val children = folder.listFiles() ?: throw SecurityException("无法列出此文件夹，请检查存储权限和U盘连接")
                val collator = Collator.getInstance(Locale.CHINA)
                val folders = children.filter { it.isDirectory && it.name !in setOf(".thumbnails") }
                    .filterNot { it.path.endsWith("/Android/data") || it.path.endsWith("/Android/obb") }
                    .sortedWith { a, b -> collator.compare(a.name, b.name) }
                canChoose = true
                folders.map { Entry(it, it.name, it.absolutePath) } to
                    if (LocalStorageAccess.hasFullAccess(activity)) "${folders.size} 个子文件夹 · 选择后会扫描其中的音乐及子文件夹"
                    else "仅音频访问 · 部分目录和外置 LRC 需要完整存储访问权限"
            }
            main.post {
                if (closed || request != generation || activity.isDestroyed) return@post
                current = resolved
                path.setText(resolved?.absolutePath.orEmpty()); up.isEnabled = resolved != null
                selectable = canChoose && result.isSuccess
                entries = result.getOrNull()?.first.orEmpty(); adapter.notifyDataSetChanged(); list.setSelection(0)
                status.text = result.getOrNull()?.second ?: result.exceptionOrNull()?.message ?: "读取失败，请检查连接与存储权限"
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = selectable
            }
        }
    }
}
