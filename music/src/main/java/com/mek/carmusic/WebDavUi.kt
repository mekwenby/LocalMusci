package com.mek.carmusic

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Programmatic WebDAV management UI hosted by the single MainActivity. */
class WebDavUi(
    private val activity: Activity,
    private val theme: MusicTheme,
    private val scale: Float,
    private val manager: WebDavManager,
    private val pickFolder: (onPicked: (WebDavDestination?) -> Unit) -> Unit,
    private val ensureNotifications: (onReady: () -> Unit) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker: java.util.concurrent.Executor get() = uiWorker

    private fun dp(value: Int) = (value * scale * activity.resources.displayMetrics.density).toInt()

    private fun vertical() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun horizontal() = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    private fun text(value: String, size: Float, color: Int = theme.text, bold: Boolean = false) = TextView(activity).apply {
        this.text = value
        textSize = size * scale
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun space(height: Int) = View(activity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }

    private fun button(label: String, primary: Boolean = false, onClick: () -> Unit): TextView = text(label, 15f, if (primary) theme.accentText else theme.text, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(10), dp(7), dp(10), dp(7))
        background = if (primary) GradientDrawable().apply { setColor(theme.accent); cornerRadius = dp(10).toFloat() } else theme.control(dp(10).toFloat())
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun field(hint: String, value: String = "", password: Boolean = false) = EditText(activity).apply {
        this.hint = hint
        setText(value)
        textSize = 17f * scale
        setTextColor(theme.text)
        setHintTextColor(theme.muted)
        setSingleLine(true)
        setPadding(dp(13), dp(11), dp(13), dp(11))
        backgroundTintList = ColorStateList.valueOf(theme.accent)
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    }

    private fun baseBuilder(title: String): AlertDialog.Builder = AlertDialog.Builder(
        activity,
        if (theme.light) android.R.style.Theme_Material_Light_Dialog_Alert else android.R.style.Theme_Material_Dialog_Alert,
    ).setCustomTitle(text(title, 23f, theme.text, true).apply { setPadding(dp(20), dp(18), dp(20), dp(10)) })

    private fun showDialog(builder: AlertDialog.Builder, widthFraction: Float = .92f, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): AlertDialog {
        val dialog = builder.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(theme.card(dp(theme.dialogRadiusDp).toFloat()))
        for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.apply {
                setTextColor(theme.accent)
                textSize = 17f * scale
                typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(50)
            }
        }
        dialog.findViewById<TextView>(android.R.id.message)?.apply { setTextColor(theme.text); textSize = 16f * scale }
        dialog.window?.setLayout((activity.resources.displayMetrics.widthPixels * widthFraction).toInt(), height)
        return dialog
    }

    private fun toast(message: String) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() }

    private fun background(block: () -> Unit) {
        worker.execute {
            runCatching(block).onFailure { error -> main.post { if (!activity.isDestroyed) toast(error.message ?: "操作失败") } }
        }
    }

    private fun mountStatus(mount: WebDavMount): String = when (mount.status) {
        WebDavMountStatus.READY -> "已连接"
        WebDavMountStatus.AUTH_REQUIRED -> "认证失败"
        WebDavMountStatus.CERTIFICATE_REQUIRED -> "证书待确认"
        WebDavMountStatus.ERROR -> "连接失败"
        WebDavMountStatus.UNCHECKED -> "尚未连接"
    }

    private fun taskState(state: WebDavTaskState): String = when (state) {
        WebDavTaskState.QUEUED -> "等待中"
        WebDavTaskState.RUNNING -> "下载中"
        WebDavTaskState.PAUSED -> "已暂停"
        WebDavTaskState.NEEDS_ACTION -> "需要处理"
        WebDavTaskState.DONE -> "已完成"
        WebDavTaskState.FAILED -> "失败"
    }

    // ---------------------------------------------------------------- mounts

    fun showMounts() {
        val body = vertical().apply { setPadding(dp(16), 0, dp(16), dp(8)) }
        val summary = text("", 14f, theme.muted)
        val actions = horizontal()
        actions.addView(button("添加挂载", true) { showAddEdit(null) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        actions.addView(button("下载中心") { showDownloads() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(8) })
        body.addView(summary)
        body.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        body.addView(space(12))
        val list = vertical()
        val scroll = ScrollView(activity).apply { addView(list) }
        body.addView(scroll, LinearLayout.LayoutParams(-1, (activity.resources.displayMetrics.heightPixels * .52f).toInt()))
        val dialog = showDialog(
            baseBuilder("WebDAV 下载").setView(body).setNegativeButton("关闭", null),
            .94f,
        )
        fun render() {
            if (!dialog.isShowing) return
            val mounts = manager.mounts()
            val tasks = manager.tasks()
            summary.text = "${mounts.size} 个挂载 · ${mounts.count { it.status == WebDavMountStatus.READY }} 个已连接"
            list.removeAllViews()
            if (mounts.isEmpty()) {
                list.addView(text("挂载 WebDAV 后，可以浏览服务器上的文件并下载到本地音乐文件夹。\nWebDAV 不会作为播放源，下载完成的音频才会由本地扫描加入曲库。", 15f, theme.muted).apply {
                    setPadding(dp(8), dp(20), dp(8), dp(20)); setLineSpacing(dp(5).toFloat(), 1f)
                })
                return
            }
            mounts.forEach { mount ->
                val active = tasks.count { it.mountId == mount.id && it.state != WebDavTaskState.DONE }
                val card = vertical().apply {
                    background = theme.card(dp(14).toFloat())
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                card.addView(text(mount.name, 19f, theme.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                card.addView(text(mount.baseUrl, 13f, theme.muted).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(0, dp(5), 0, 0)
                })
                card.addView(text("下载到：${mount.destinationLabel}", 13f, theme.muted).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(0, dp(4), 0, 0)
                })
                val detail = buildString {
                    append(mountStatus(mount))
                    if (active > 0) append(" · $active 个任务")
                    if (mount.allowCleartext) append(" · 已允许明文 HTTP")
                }
                card.addView(text(detail, 13f, if (mount.status == WebDavMountStatus.READY) theme.accent else theme.muted).apply {
                    setPadding(0, dp(6), 0, 0)
                })
                if (mount.detail.isNotBlank()) {
                    card.addView(text(mount.detail, 12f, theme.muted).apply {
                        maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(5), 0, 0)
                    })
                }
                val row = horizontal().apply { setPadding(0, dp(10), 0, 0) }
                row.addView(button("浏览") { showBrowser(mount.id) }, LinearLayout.LayoutParams(0, dp(42), 1f))
                row.addView(button("编辑") { showAddEdit(mount) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(7) })
                row.addView(button("移除") { confirmRemove(mount) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(7) })
                card.addView(row)
                list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            }
        }
        val listener: () -> Unit = { render() }
        manager.addListener(listener)
        dialog.setOnDismissListener { manager.removeListener(listener) }
        render()
    }

    private fun confirmRemove(mount: WebDavMount) {
        val dialog = showDialog(
            baseBuilder("移除 WebDAV 挂载").setMessage("${mount.name}\n${mount.baseUrl}\n\n将移除账号密码、未完成的下载任务和挂载配置。已下载到本地文件夹的文件不会被删除，本地音乐来源也保持不变。")
                .setNegativeButton("取消", null).setPositiveButton("移除", null)
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            background { manager.removeMount(mount.id) }
        }
    }

    // ---------------------------------------------------------- add/edit mount

    private fun showAddEdit(existing: WebDavMount?) {
        val stored = existing?.let { manager.credentials(it.id) } ?: WebDavCredentials()
        var destination = existing?.let { WebDavDestination(it.destinationUri, it.destinationLabel) }
        var pin = existing?.certSha256
        var pinUrl = if (pin != null) existing?.baseUrl else null
        var testing = false
        var dialogRef: AlertDialog? = null

        val nameInput = field("例如：家里的音乐服务器", existing?.name.orEmpty())
        val urlInput = field("https://nas.example.com/dav/", existing?.baseUrl.orEmpty())
        val userInput = field("用户名（可留空）", stored.username)
        val passInput = field("密码（可留空）", stored.password, password = true)
        val cleartext = CheckBox(activity).apply {
            text = "允许明文 HTTP（任意 IP，账号和密码不会加密传输）"
            textSize = 14f * scale
            setTextColor(theme.muted)
            buttonTintList = ColorStateList.valueOf(theme.accent)
            isChecked = existing?.allowCleartext == true
            setPadding(0, dp(4), 0, 0)
        }
        val destinationLabel = text(destination?.label ?: "尚未选择", 15f, if (destination == null) theme.muted else theme.text)
        val chooseDestination = button("选择") {
            pickFolder { picked ->
                main.post {
                    if (picked != null && dialogRef?.isShowing == true) {
                        destination = picked
                        destinationLabel.text = picked.label
                        destinationLabel.setTextColor(theme.text)
                    }
                }
            }
        }
        val status = text("", 14f, theme.muted).apply { setLineSpacing(dp(4).toFloat(), 1f) }

        fun labeled(label: String, view: View): LinearLayout = vertical().apply {
            addView(text(label, 13f, theme.muted).apply { setPadding(dp(2), dp(9), 0, dp(5)) })
            addView(view, LinearLayout.LayoutParams(-1, -2))
        }

        val destRow = horizontal().apply {
            addView(destinationLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chooseDestination, LinearLayout.LayoutParams(dp(96), dp(42)).apply { leftMargin = dp(8) })
        }
        val body = vertical().apply {
            setPadding(dp(18), 0, dp(18), dp(8))
            addView(labeled("名称", nameInput))
            addView(labeled("WebDAV 地址", urlInput))
            addView(labeled("账号", userInput))
            addView(labeled("密码", passInput))
            addView(cleartext, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(labeled("下载到的本地音乐文件夹", destRow))
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        val dialog = showDialog(
            baseBuilder(if (existing == null) "添加 WebDAV 挂载" else "编辑 WebDAV 挂载")
                .setView(body).setNegativeButton("取消", null).setNeutralButton("测试连接", null).setPositiveButton("保存", null)
        )
        dialogRef = dialog
        val neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)

        fun setBusy(busy: Boolean) {
            testing = busy
            neutral.isEnabled = !busy
            positive.isEnabled = !busy
            neutral.alpha = if (busy) .45f else 1f
            positive.alpha = if (busy) .45f else 1f
        }

        fun showStatus(message: String, accent: Boolean = false) {
            if (!dialog.isShowing) return
            status.text = message
            status.setTextColor(if (accent) theme.accent else theme.muted)
        }

        lateinit var runTest: (Boolean) -> Unit
        runTest = runTestLabel@ { save ->
            if (testing) return@runTestLabel
            val name = nameInput.text.toString().trim()
            if (name.isEmpty()) { showStatus("请输入挂载名称"); return@runTestLabel }
            val normalized = try { WebDavUrl.normalizeBaseUrl(urlInput.text.toString()) } catch (e: Exception) {
                showStatus(e.message ?: "WebDAV 地址格式不正确"); return@runTestLabel
            }
            val scheme = WebDavUrl.origin(normalized)?.scheme
            val allowHttp = cleartext.isChecked
            if (scheme == "http" && !allowHttp) { showStatus("http:// 地址需要勾选“允许明文 HTTP”"); return@runTestLabel }
            val creds = WebDavCredentials(userInput.text.toString(), passInput.text.toString())
            val target = destination
            if (target == null) { showStatus("请先选择下载到的本地音乐文件夹"); return@runTestLabel }
            if (pinUrl != normalized) { pin = null; pinUrl = null }
            val activePin = pin
            setBusy(true)
            showStatus("正在测试连接和目录写入权限…")
            background {
                val result = manager.testConnection(normalized, creds, allowHttp, activePin)
                when (result) {
                    is WebDavResult.Success -> {
                        val writable = LocalFolderAccess.probeWritable(activity, target.descriptor)
                        if (writable.isFailure) {
                            main.post {
                                setBusy(false)
                                showStatus("目录不可写：${writable.exceptionOrNull()?.message ?: "请检查存储权限或 U 盘连接"}")
                            }
                            return@background
                        }
                        if (!dialog.isShowing) return@background
                        if (!save) {
                            main.post {
                                setBusy(false)
                                showStatus("连接成功 · 根目录 ${result.value.entries.size} 项，下载目录可写", accent = true)
                            }
                            return@background
                        }
                        val savedId = try {
                            manager.saveMount(existing?.id, name, normalized, creds, target, allowHttp, activePin)
                        } catch (e: Exception) {
                            main.post { setBusy(false); showStatus(e.message ?: "保存失败") }
                            return@background
                        }
                        main.post {
                            dialog.dismiss()
                            toast("已保存 WebDAV 挂载")
                        }
                        runCatching { manager.listDirectory(savedId) }
                    }
                    is WebDavResult.CertificateRequired -> main.post {
                        setBusy(false)
                        val info = result.info
                        if (info == null) {
                            showStatus("服务器证书不受信任，且无法读取证书信息")
                        } else {
                            showStatus("需要确认服务器证书")
                            confirmCertificate(info) {
                                pin = info.sha256
                                pinUrl = normalized
                                runTest(save)
                            }
                        }
                    }
                    is WebDavResult.AuthRequired -> main.post {
                        setBusy(false)
                        showStatus("认证失败，请检查用户名和密码")
                    }
                    is WebDavResult.Failure -> main.post {
                        setBusy(false)
                        showStatus(result.message)
                    }
                }
            }
        }

        neutral.setOnClickListener { runTest(false) }
        positive.setOnClickListener { runTest(true) }
        dialog.setOnDismissListener { dialogRef = null }
    }

    private fun confirmCertificate(info: WebDavCertInfo, onConfirmed: () -> Unit) {
        val body = vertical().apply {
            setPadding(dp(20), 0, dp(20), dp(10))
            addView(text("这个 WebDAV 服务器使用了应用尚未信任的证书。请先向服务器管理员核对下面的 SHA-256 指纹；只有完全一致时再信任。\n", 14f, theme.muted).apply {
                setLineSpacing(dp(4).toFloat(), 1f)
            })
            addView(text("颁发给：${info.subject}", 13f, theme.text).apply { setPadding(0, dp(8), 0, 0) })
            addView(text("颁发者：${info.issuer}", 13f, theme.text).apply { setPadding(0, dp(5), 0, 0) })
            addView(text("有效期：${formatDate(info.validFromMs)} 至 ${formatDate(info.validToMs)}", 13f, theme.text).apply { setPadding(0, dp(5), 0, 0) })
            addView(text("SHA-256 指纹：\n${info.fingerprintText()}", 13f, theme.accent, true).apply {
                setPadding(0, dp(8), 0, 0); setLineSpacing(dp(3).toFloat(), 1f)
            })
            addView(text("确认后只信任这一张证书；证书更换或过期时必须重新确认。", 12f, theme.muted).apply { setPadding(0, dp(8), 0, 0) })
        }
        val dialog = showDialog(
            baseBuilder("确认服务器证书").setView(body).setNegativeButton("取消", null).setPositiveButton("信任此证书", null)
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            onConfirmed()
        }
    }

    private fun formatDate(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

    // ------------------------------------------------------------- browser

    private fun showBrowser(mountId: Long) {
        val mount = manager.mount(mountId) ?: return
        val body = vertical().apply { setPadding(dp(16), 0, dp(16), dp(8)) }
        val pathView = text("/", 14f, theme.accent, true).apply { setPadding(dp(2), 0, dp(2), dp(6)) }
        val toolbar = horizontal()
        val upButton = button("上一级") { }
        toolbar.addView(upButton, LinearLayout.LayoutParams(0, dp(42), 1f))
        toolbar.addView(button("刷新") { }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(7) })
        toolbar.addView(button("全选") { }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(7) })
        val status = text("", 13f, theme.muted).apply { setPadding(dp(2), dp(8), dp(2), dp(4)) }
        val list = vertical()
        val scroll = ScrollView(activity).apply { addView(list) }
        val downloadButton = button("下载所选", true) { }
        body.addView(pathView)
        body.addView(toolbar)
        body.addView(status)
        body.addView(scroll, LinearLayout.LayoutParams(-1, (activity.resources.displayMetrics.heightPixels * .42f).toInt()))
        body.addView(downloadButton, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })

        var dialog: AlertDialog? = null
        var currentUrl = mount.baseUrl
        var entries: List<WebDavEntry> = emptyList()
        val selected = LinkedHashSet<String>()
        var generation = 0

        fun updateDownloadButton() {
            downloadButton.text = if (selected.isEmpty()) "下载所选" else "下载所选 (${selected.size})"
            downloadButton.isEnabled = selected.isNotEmpty()
            downloadButton.alpha = if (selected.isEmpty()) .5f else 1f
        }

        lateinit var load: (String) -> Unit
        lateinit var render: () -> Unit
        render = {
            val current = dialog
            if (current != null && current.isShowing) {
                list.removeAllViews()
                if (entries.isEmpty()) {
                    list.addView(text("这个文件夹是空的", 15f, theme.muted).apply { setPadding(dp(8), dp(24), dp(8), dp(24)) })
                }
                entries.forEach { entry ->
                    val row = horizontal().apply {
                        background = theme.control(dp(11).toFloat())
                        setPadding(dp(8), dp(7), dp(12), dp(7))
                        minimumHeight = dp(60)
                    }
                    val check = CheckBox(activity).apply {
                        isChecked = entry.url in selected
                        buttonTintList = ColorStateList.valueOf(theme.accent)
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selected += entry.url else selected -= entry.url
                            updateDownloadButton()
                        }
                    }
                    row.addView(check, LinearLayout.LayoutParams(dp(42), dp(42)))
                    val labels = vertical().apply { setPadding(dp(3), 0, dp(6), 0) }
                    labels.addView(text(entry.name, 16f, theme.text, true).apply {
                        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                    })
                    val detail = if (entry.isDirectory) "文件夹 · 勾选后下载全部内容"
                    else buildString {
                        append(formatSize(entry.size))
                        if (entry.lastModifiedMs > 0L) append(" · ${formatDate(entry.lastModifiedMs)}")
                    }
                    labels.addView(text(detail, 12f, theme.muted).apply { setPadding(0, dp(4), 0, 0) })
                    row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                    if (entry.isDirectory) row.addView(text("›", 24f, theme.muted))
                    row.setOnClickListener {
                        if (entry.isDirectory) load(directoryUrl(entry.url)) else check.toggle()
                    }
                    list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
                }
            }
        }

        fun handleCert(result: WebDavResult.CertificateRequired, retry: () -> Unit) {
            if (result.info != null) {
                confirmCertificate(result.info) {
                    manager.updateCertificate(mountId, result.info.sha256)
                    retry()
                }
                return
            }
            background {
                val info = manager.probeCertificate(currentUrl)
                main.post {
                    if (info == null) status.text = "无法读取服务器证书信息"
                    else confirmCertificate(info) {
                        manager.updateCertificate(mountId, info.sha256)
                        retry()
                    }
                }
            }
        }

        load = { url ->
            val request = ++generation
            status.text = "正在读取 WebDAV 目录…"
            entries = emptyList()
            selected.clear()
            updateDownloadButton()
            render()
            background {
                val result = manager.listDirectory(mountId, url)
                main.post {
                    val d = dialog
                    if (d == null || !d.isShowing || request != generation) return@post
                    when (result) {
                        is WebDavResult.Success -> {
                            currentUrl = url
                            entries = result.value.entries
                            selected.clear()
                            pathView.text = if (result.value.directoryPath.isEmpty()) "/" else "/${result.value.directoryPath}"
                            val relative = WebDavUrl.relativePath(mount.baseUrl, currentUrl)
                            upButton.isEnabled = !relative.isNullOrEmpty()
                            upButton.alpha = if (upButton.isEnabled) 1f else .4f
                            status.text = "${entries.size} 项 · 勾选文件或整个文件夹后下载"
                            updateDownloadButton()
                            render()
                        }
                        is WebDavResult.CertificateRequired -> {
                            status.text = "需要确认服务器证书"
                            handleCert(result) { load(url) }
                        }
                        is WebDavResult.AuthRequired -> {
                            status.text = "认证失败，请编辑挂载的账号和密码"
                            showAuthError(mountId)
                        }
                        is WebDavResult.Failure -> {
                            status.text = result.message
                            render()
                        }
                    }
                }
            }
        }

        upButton.setOnClickListener {
            val parent = WebDavUrl.parentDirectoryUrl(mount.baseUrl, currentUrl)
            if (parent != null) load(parent)
        }
        toolbar.getChildAt(1).setOnClickListener { load(currentUrl) }
        toolbar.getChildAt(2).setOnClickListener {
            if (selected.size == entries.size) selected.clear() else entries.forEach { selected += it.url }
            updateDownloadButton()
            render()
        }
        downloadButton.setOnClickListener {
            val selections = entries.filter { it.url in selected }.map { WebDavSelection(it.url, it.path, it.isDirectory, it.size) }
            if (selections.isEmpty()) return@setOnClickListener
            chooseConflictPolicy { policy -> preflight(mountId, selections, policy) }
        }

        dialog = showDialog(
            baseBuilder(mount.name).setView(body).setNegativeButton("关闭", null),
            .95f,
        )
        val activeDialog = dialog!!
        activeDialog.setOnDismissListener { generation++ }
        load(mount.baseUrl)
    }

    private fun directoryUrl(url: String): String {
        val queryAt = url.indexOf('?')
        return if (queryAt < 0) { if (url.endsWith('/')) url else "$url/" }
        else url.substring(0, queryAt).trimEnd('/') + "/" + url.substring(queryAt)
    }

    private fun showAuthError(mountId: Long) {
        val dialog = showDialog(
            baseBuilder("WebDAV 认证失败").setMessage("服务器拒绝了用户名或密码。请更新挂载后重试。")
                .setNegativeButton("关闭", null).setPositiveButton("编辑挂载", null)
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            manager.mount(mountId)?.let { showAddEdit(it) }
        }
    }

    private fun chooseConflictPolicy(onChosen: (WebDavConflictPolicy) -> Unit) {
        val labels = arrayOf("跳过已有同名文件", "同名文件自动重命名", "覆盖已有同名文件")
        val policies = arrayOf(WebDavConflictPolicy.SKIP, WebDavConflictPolicy.RENAME, WebDavConflictPolicy.OVERWRITE)
        val dialog = baseBuilder("遇到同名文件时").setItems(labels) { _, which -> onChosen(policies[which]) }.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(theme.card(dp(theme.dialogRadiusDp).toFloat()))
        dialog.window?.setLayout((activity.resources.displayMetrics.widthPixels * .9f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.listView?.divider = null
    }

    private fun preflight(mountId: Long, selections: List<WebDavSelection>, policy: WebDavConflictPolicy) {
        val body = vertical().apply {
            setPadding(dp(24), dp(8), dp(24), dp(16))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        body.addView(ProgressBar(activity).apply { isIndeterminate = true; indeterminateTintList = ColorStateList.valueOf(theme.accent) })
        val status = text("正在统计待下载文件…", 15f, theme.muted).apply { setPadding(0, dp(14), 0, 0); gravity = Gravity.CENTER }
        body.addView(status)
        var completed = false
        var progressText = "正在统计待下载文件…"
        val dialog = showDialog(baseBuilder("准备下载").setView(body).setNegativeButton("取消", null), .82f)
        dialog.setOnDismissListener { if (!completed) { /* Preflight results are ignored when the dialog closes. */ } }
        background {
            val result = manager.planBatch(mountId, selections, policy) { found ->
                progressText = "已发现 $found 个文件…"
                main.post { if (dialog.isShowing) status.text = progressText }
            }
            main.post {
                if (!dialog.isShowing) return@post
                completed = true
                dialog.dismiss()
                when (result) {
                    is WebDavResult.Success -> showPlanConfirmation(mountId, result.value)
                    is WebDavResult.CertificateRequired -> handleCertificateResult(mountId, result) {
                        preflight(mountId, selections, policy)
                    }
                    is WebDavResult.AuthRequired -> showAuthError(mountId)
                    is WebDavResult.Failure -> showSimpleMessage("无法开始下载", result.message)
                }
            }
        }
    }

    private fun showPlanConfirmation(mountId: Long, plan: WebDavBatchPlan) {
        if (plan.files.isEmpty()) {
            showSimpleMessage("没有需要下载的文件", if (plan.skippedConflicts > 0) "所有文件都已存在，已跳过 ${plan.skippedConflicts} 个。" else plan.errors.firstOrNull() ?: "所选位置没有可下载的文件。")
            return
        }
        val mount = manager.mount(mountId) ?: return
        val message = buildString {
            append("将下载 ${plan.files.size} 个文件")
            if (plan.totalBytes > 0L) append("，约 ${formatSize(plan.totalBytes)}")
            append("。\n下载到：${mount.destinationLabel}")
            if (plan.skippedConflicts > 0) append("\n已跳过 ${plan.skippedConflicts} 个同名文件。")
            if (plan.errors.isNotEmpty()) {
                append("\n\n以下项目未能读取：")
                plan.errors.take(3).forEach { append("\n· $it") }
                if (plan.errors.size > 3) append("\n· 另有 ${plan.errors.size - 3} 项")
            }
            append("\n\n音频下载完成后会由本地扫描加入曲库；其他文件只保存在该文件夹。")
        }
        val dialog = showDialog(baseBuilder("开始下载").setMessage(message).setNegativeButton("取消", null).setPositiveButton("开始下载", null))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            ensureNotifications {
                manager.enqueuePlan(mountId, plan)
                manager.startDownloads()
                showDownloads()
            }
        }
    }

    private fun showSimpleMessage(title: String, message: String) {
        showDialog(baseBuilder(title).setMessage(message).setNegativeButton("关闭", null))
    }

    private fun handleCertificateResult(mountId: Long, result: WebDavResult.CertificateRequired, retry: () -> Unit) {
        fun confirm(info: WebDavCertInfo) {
            confirmCertificate(info) {
                manager.updateCertificate(mountId, info.sha256)
                retry()
            }
        }
        val info = result.info
        if (info != null) { confirm(info); return }
        val url = manager.mount(mountId)?.baseUrl ?: return
        background {
            val probed = manager.probeCertificate(url)
            main.post {
                if (probed == null) showSimpleMessage("无法确认证书", "无法读取 WebDAV 服务器的证书信息，请检查地址和网络。")
                else confirm(probed)
            }
        }
    }

    // ----------------------------------------------------------- downloads

    fun showDownloads() {
        val body = vertical().apply { setPadding(dp(16), 0, dp(16), dp(8)) }
        val summary = text("", 14f, theme.muted)
        val global = horizontal()
        val pauseAll = button("全部暂停") { manager.pauseAll() }
        val clearDone = button("清除已完成") { manager.clearFinished() }
        global.addView(pauseAll, LinearLayout.LayoutParams(0, dp(44), 1f))
        global.addView(clearDone, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(8) })
        val list = vertical()
        val scroll = ScrollView(activity).apply { addView(list) }
        body.addView(summary)
        body.addView(global, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })
        body.addView(space(10))
        body.addView(scroll, LinearLayout.LayoutParams(-1, (activity.resources.displayMetrics.heightPixels * .5f).toInt()))
        val dialog = showDialog(
            baseBuilder("WebDAV 下载中心").setView(body).setNegativeButton("关闭", null),
            .94f,
        )
        fun render() {
            if (!dialog.isShowing) return
            val scrollY = scroll.scrollY
            val tasks = manager.tasks()
            val mountNames = manager.mounts().associate { it.id to it.name }
            val active = tasks.count { it.state == WebDavTaskState.RUNNING || it.state == WebDavTaskState.QUEUED }
            val unfinished = tasks.count { it.state !in setOf(WebDavTaskState.DONE) }
            summary.text = "$active 个进行中 · $unfinished 个未完成 · ${tasks.size} 条记录"
            pauseAll.isEnabled = tasks.any { it.state == WebDavTaskState.RUNNING || it.state == WebDavTaskState.QUEUED }
            pauseAll.alpha = if (pauseAll.isEnabled) 1f else .45f
            clearDone.isEnabled = tasks.any { it.state == WebDavTaskState.DONE }
            clearDone.alpha = if (clearDone.isEnabled) 1f else .45f
            list.removeAllViews()
            if (tasks.isEmpty()) {
                list.addView(text("还没有下载任务。先在 WebDAV 挂载中浏览并选择文件。", 15f, theme.muted).apply {
                    setPadding(dp(8), dp(20), dp(8), dp(20)); setLineSpacing(dp(4).toFloat(), 1f)
                })
                return
            }
            tasks.forEach { task ->
                val card = vertical().apply {
                    background = theme.card(dp(14).toFloat())
                    setPadding(dp(13), dp(11), dp(13), dp(11))
                }
                val heading = horizontal()
                heading.addView(text(task.fileName, 16f, theme.text, true).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
                }, LinearLayout.LayoutParams(0, -2, 1f))
                heading.addView(text(taskState(task.state), 13f, if (task.state == WebDavTaskState.DONE) theme.accent else theme.muted, true))
                card.addView(heading)
                val location = (mountNames[task.mountId] ?: "已移除的挂载") + " · " + task.remotePath
                card.addView(text(location, 12f, theme.muted).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(0, dp(4), 0, 0)
                })
                if (task.state != WebDavTaskState.DONE) {
                    val progressText = when {
                        task.bytesTotal > 0L -> "${formatSize(task.bytesDone)} / ${formatSize(task.bytesTotal)} · ${task.progressPercent}%"
                        task.bytesDone > 0L -> "已下载 ${formatSize(task.bytesDone)}"
                        else -> "等待传输"
                    }
                    card.addView(text(progressText, 12f, theme.muted).apply { setPadding(0, dp(5), 0, 0) })
                    val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        if (task.bytesTotal > 0L) { progress = task.progressPercent; isIndeterminate = false }
                        else { isIndeterminate = task.state == WebDavTaskState.RUNNING }
                        progressTintList = ColorStateList.valueOf(theme.accent)
                        indeterminateTintList = ColorStateList.valueOf(theme.accent)
                        progressBackgroundTintList = ColorStateList.valueOf(theme.outline)
                    }
                    card.addView(bar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) })
                }
                if (task.error.isNotBlank() && task.state != WebDavTaskState.DONE) {
                    card.addView(text(task.error, 12f, theme.muted).apply {
                        maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(5), 0, 0)
                    })
                }
                val actions = horizontal().apply { setPadding(0, dp(8), 0, 0) }
                fun addAction(label: String, action: () -> Unit) {
                    actions.addView(button(label, false, action), LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                        if (actions.childCount > 0) leftMargin = dp(6)
                    })
                }
                when (task.state) {
                    WebDavTaskState.RUNNING, WebDavTaskState.QUEUED -> {
                        addAction("暂停") { manager.requestPause(task.id) }
                        addAction("取消") { confirmCancelTask(task) }
                    }
                    WebDavTaskState.PAUSED -> {
                        addAction("继续") {
                            ensureNotifications { manager.resumeTask(task.id); manager.startDownloads() }
                        }
                        addAction("取消") { confirmCancelTask(task) }
                    }
                    WebDavTaskState.NEEDS_ACTION, WebDavTaskState.FAILED -> {
                        addAction("重试") {
                            ensureNotifications { manager.resumeTask(task.id); manager.startDownloads() }
                        }
                        if (task.state == WebDavTaskState.NEEDS_ACTION) {
                            addAction("编辑挂载") { manager.mount(task.mountId)?.let { showAddEdit(it) } }
                        }
                        addAction("取消") { confirmCancelTask(task) }
                    }
                    WebDavTaskState.DONE -> Unit
                }
                if (actions.childCount > 0) card.addView(actions)
                list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
            }
            scroll.post { scroll.scrollTo(0, scrollY) }
        }
        val listener: () -> Unit = { render() }
        manager.addListener(listener)
        dialog.setOnDismissListener { manager.removeListener(listener) }
        render()
    }

    private fun confirmCancelTask(task: WebDavDownload) {
        val dialog = showDialog(
            baseBuilder("取消下载").setMessage("取消下载“${task.fileName}”？未完成的临时文件会被删除，已下载完成的文件不受影响。")
                .setNegativeButton("保留") { _, _ -> }.setPositiveButton("取消下载", null)
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            manager.requestCancel(task.id)
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 0L -> "大小未知"
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private companion object {
        val uiWorker: java.util.concurrent.Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "localmusic-webdav-ui").apply { isDaemon = true }
        }
    }
}