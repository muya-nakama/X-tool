package jp.muya.xsaver

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var preview: Button
    private lateinit var picker: Button
    private var listState: DownloadState? = null
    private var listDialog: AlertDialog? = null
    private var autoPlayChoice = false
    private lateinit var read: Button
    private lateinit var save: Button
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var progress: ProgressBar
    private var thumbnailJob: Thread? = null
    private lateinit var thumbnailStatus: TextView
    private lateinit var thumbnail: ImageView
    private lateinit var formats: Spinner
    private lateinit var modes: RadioGroup
    private lateinit var videoMode: RadioButton
    private lateinit var audioMode: RadioButton
    private lateinit var cancel: Button
    private lateinit var open: Button
    private var shareFlow = SharePreviewFlow()
    private var resumed = false
    private var media: MediaInfo? = null
    private var visibleChoices = emptyList<MediaChoice>()
    private var appRemote: AppVersions? = null
    private var engineRemote: String? = null
    private var engineLocal: String? = null
    private var appStatus = "確認中…"
    private var engineStatus = "確認中…"
    private var checking = false
    private var settingsBody: LinearLayout? = null
    private var settingsDialog: AlertDialog? = null
    private val listener: (DownloadState) -> Unit = { render(it) }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(label: String, size: Float = 15f) = TextView(this).apply {
        text = label; textSize = size; setTextColor(Color.rgb(231, 239, 249)); setPadding(0, dp(9), 0, dp(9))
    }
    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; minHeight = dp(56); setOnClickListener { action() }
    }
    private fun root() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(24)); setBackgroundColor(Color.rgb(16, 24, 39))
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val body = root()
        body.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
                v.setPadding(dp(20) + bars.left, dp(16) + bars.top, dp(20) + bars.right, dp(24) + bars.bottom)
            }
            insets
        }
        body.addView(text("MOVIE&AUDIO-TOOL", 25f))
        body.addView(text("リンクから動画・音声を保存", 16f))
        body.addView(button("設定", ::showSettings))
        input = EditText(this).apply {
            hint = "動画・音声のURL"; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 3; isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (MediaLink.parse(s.toString()) != media?.url) clearPreview()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        body.addView(input)
        body.addView(button("リンクを貼り付け") {
            val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            if (clip != null && clip.itemCount > 0) input.setText(clip.getItemAt(0).coerceToText(this))
        })
        read = button("動画・音声を読み込む", ::analyze); body.addView(read)
        picker = button("動画を選ぶ", ::showItems).apply { visibility = View.GONE }
        body.addView(picker)
        thumbnail = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        body.addView(thumbnail, LinearLayout.LayoutParams(-1, dp(180)))
        thumbnailStatus = text("", 13f).apply { visibility = View.GONE }; body.addView(thumbnailStatus)
        details = text(""); body.addView(details)
        preview = button("プレビューを再生") {
            val info = media ?: return@button
            val plan = (if (modes.checkedRadioButtonId == audioMode.id) info.audioPreview else info.preview) ?: return@button
            jp.muya.xsaver.PreviewActivity.open(this, info.title, plan.video?.url, plan.audio?.url,
                plan.video?.mime, plan.audio?.mime, plan.video?.headers.orEmpty(), plan.audio?.headers.orEmpty())
        }; body.addView(preview)
        modes = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        videoMode = RadioButton(this).apply { id = View.generateViewId(); text = "動画"; setTextColor(Color.WHITE) }
        audioMode = RadioButton(this).apply { id = View.generateViewId(); text = "音声のみ"; setTextColor(Color.WHITE) }
        modes.addView(videoMode); modes.addView(audioMode); body.addView(modes)
        modes.setOnCheckedChangeListener { _, _ -> populateFormats() }
        formats = Spinner(this); body.addView(formats)
        save = button("ダウンロード", ::confirmDownload); body.addView(save)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }; body.addView(progress)
        status = text(""); body.addView(status)
        cancel = button("キャンセル") { shareFlow.cancel(); startService(Intent(this, DownloadService::class.java).setAction(DownloadService.CANCEL)) }; body.addView(cancel)
        open = button("保存したファイルを開く") {
            StateHub.state.file?.let { uri -> runCatching {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, StateHub.state.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { toast("対応する再生アプリがありません。マイファイルから開いてください。") } }
        }; body.addView(open)
        body.addView(text("保存先：Download / MOVIE&AUDIO-TOOL / サービス / 動画・音声 / 投稿者\n音声は配信元の品質を保って保存します。", 13f))
        body.addView(text("v${BuildConfig.VERSION_NAME}", 12f))
        populateFormats()
        setContentView(ScrollView(this).apply { addView(body) })
        (StateHub.state.preview?.url ?: StateHub.state.source)?.let { input.setText(it) }
        (lastNonConfigurationInstance as? SharePreviewFlow)?.let { retained ->
            retained.pendingUrl?.let { input.setText(it) }
            shareFlow = retained
        }
        receiveShare(intent)
        checkUpdates()
    }
    override fun onStart() { super.onStart(); StateHub.listen(listener) }
    override fun onStop() { StateHub.remove(listener); super.onStop() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receiveShare(intent) }
    override fun onRetainNonConfigurationInstance(): Any? = shareFlow.takeIf { it.pendingUrl != null }
    override fun onResume() {
        super.onResume(); resumed = true
        render(StateHub.state)
    }
    override fun onPause() { resumed = false; super.onPause() }
    private fun receiveShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val url = MediaLink.parse(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
        intent.removeExtra(Intent.EXTRA_TEXT); intent.action = null
        clearPreview()
        input.setText(url.orEmpty())
        if (url == null) { input.error = "共有された内容に動画・音声のURLが見つかりません。"; return }
        shareFlow.accept(url)
        if (StateHub.state.busy || jp.muya.xsaver.legacy.StateHub.state.busy || jp.muya.xsaver.UpdateActivity.running)
            toast("今の処理が終わったら、共有されたリンクを読み込みます。")
        advanceSharedPreview()
    }
    private fun advanceSharedPreview() {
        if (!resumed || StateHub.state.busy || jp.muya.xsaver.legacy.StateHub.state.busy || jp.muya.xsaver.UpdateActivity.running) return
        val next = shareFlow.nextLoad()
        if (next != null) {
            clearPreview(cancelShared = false)
            val job = Intent(this, DownloadService::class.java).setAction(DownloadService.ANALYZE)
                .putExtra("url", next.url).putExtra("accountId", selectedAccount(next.url)).putExtra("requestId", next.id)
            if (!launch(job)) shareFlow.cancel()
            return
        }
        val info = media ?: return
        if (shareFlow.takePreview(info.url)) preview.performClick()
    }
    private fun clearPreview(cancelShared: Boolean = true) {
        listDialog?.dismiss()
        listState = null
        if (::picker.isInitialized) picker.visibility = View.GONE
        if (cancelShared) shareFlow.cancel()
        thumbnailJob?.interrupt(); thumbnailJob = null
        if (::thumbnailStatus.isInitialized) thumbnailStatus.visibility = View.GONE
        media = null
        if (::details.isInitialized) { details.text = ""; thumbnail.setImageDrawable(null); thumbnail.visibility = View.GONE; populateFormats() }
    }
    private fun selectedAccount(url: String): String? {
        val service = MediaLink.detect(url)?.id ?: return null
        return (getSharedPreferences("service-accounts", MODE_PRIVATE).getString(service, null)
            ?: if (service == "x") getPreferences(MODE_PRIVATE).getString("accountId", null) else null)?.takeIf { it.isNotBlank() }
    }
    private fun analyze() {
        val url = MediaLink.parse(input.text.toString()) ?: run { input.error = "動画・音声のURLを入力してください。"; return }
        clearPreview()
        launch(Intent(this, DownloadService::class.java).setAction(DownloadService.ANALYZE).putExtra("url", url).putExtra("accountId", selectedAccount(url)))
    }
    private fun populateFormats() {
        if (!::formats.isInitialized) return
        visibleChoices = media?.choices?.filter { it.audio == (modes.checkedRadioButtonId == audioMode.id) }.orEmpty()
        formats.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, visibleChoices.map { it.label })
        save.isEnabled = visibleChoices.isNotEmpty() && !StateHub.state.busy
        val plan = if (modes.checkedRadioButtonId == audioMode.id) media?.audioPreview else media?.preview
        preview.visibility = if (media == null) View.GONE else View.VISIBLE
        preview.isEnabled = plan != null && !StateHub.state.busy
        preview.text = if (plan == null) "この形式はプレビューできません" else "プレビューを再生"
        modes.visibility = if (media == null) View.GONE else View.VISIBLE
        formats.visibility = modes.visibility
    }
    private var checkingSavedFile = false
    private fun confirmDownload() {
        if (checkingSavedFile || StateHub.state.busy) return
        val info = media ?: return
        val choice = visibleChoices.getOrNull(formats.selectedItemPosition) ?: return
        val key = DownloadIdentity.selection(info.identity, choice.selector + if (Pikapika.supports(info.url) && !choice.audio) ":comments-background-v1" else "", choice.audio, choice.extension)
        checkingSavedFile = true
        save.isEnabled = false
        Thread {
            val lookup = runCatching { DownloadHistoryStore(this).inspect(key) }
            runOnUiThread {
                checkingSavedFile = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                save.isEnabled = !StateHub.state.busy && visibleChoices.isNotEmpty()
                // Do not confirm a selection which the user changed while storage was being checked.
                if (media !== info || visibleChoices.getOrNull(formats.selectedItemPosition) != choice || StateHub.state.busy) return@runOnUiThread
                lookup.onSuccess { found ->
                    when (found.presence) {
                        DownloadPresence.EXISTS -> {
                            val saved = found.file
                            StateHub.publish(DownloadState(message = DownloadHistory.EXISTS_MESSAGE,
                                file = saved?.let { Uri.parse(it.uri) }, mime = saved?.mime))
                            AlertDialog.Builder(this).setTitle(DownloadHistory.EXISTS_MESSAGE)
                                .setMessage(saved?.let { "${it.folder}${it.name}" }.orEmpty()).setPositiveButton("閉じる", null).show()
                        }
                        DownloadPresence.UNAVAILABLE -> toast(DownloadHistory.UNAVAILABLE_MESSAGE)
                        else -> showDownloadConfirmation(info, choice, key, found.presence == DownloadPresence.REMOVED)
                    }
                }.onFailure { toast("ダウンロード記録を確認できませんでした。") }
            }
        }.start()
    }
    private fun showDownloadConfirmation(info: MediaInfo, choice: MediaChoice, key: String, removed: Boolean) {
        val warning = NetworkPolicy.needsWarning(this, choice.bytes)
        AlertDialog.Builder(this).setTitle(if (removed) "再ダウンロードしますか？" else if (warning) "通信量にご注意ください" else "ダウンロードしますか？")
            .setMessage((if (removed) DownloadHistory.REMOVED_MESSAGE + "。\n\n" else "") + "${info.title}\n${choice.label}" +
                if (warning) "\n\nWi-Fi・有線接続ではありません。大きな通信量になる可能性があります。続けますか？" else "")
            .setPositiveButton("はい") { _, _ ->
                launch(Intent(this, DownloadService::class.java).setAction(DownloadService.DOWNLOAD).putExtra("url", info.url)
                    .putExtra("accountId", selectedAccount(info.url)).putExtra("itemKey", info.identity).putExtra("format", choice.selector).putExtra("audio", choice.audio)
                    .putExtra("mobileApproved", warning).putExtra("removedApprovedKey", if (removed) key else null))
            }.setNegativeButton("戻る", null).show()
    }
    private fun launch(job: Intent): Boolean {
        if (StateHub.state.busy || jp.muya.xsaver.legacy.StateHub.state.busy || jp.muya.xsaver.UpdateActivity.running) return false
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 20)
        return runCatching { startForegroundService(job) }.onFailure { toast("開始できませんでした。画面を開いたまま再度お試しください。") }.isSuccess
    }
    private fun choose(m: MediaInfo) {
            media = m
            details.text = "${m.title}\n${MediaLink.detect(m.url)?.name ?: MediaLink.folder(m.url)} · ${m.duration.toInt() / 60}分${m.duration.toInt() % 60}秒"
            videoMode.isEnabled = m.choices.any { !it.audio }; audioMode.isEnabled = m.choices.any { it.audio }
            modes.check(if (videoMode.isEnabled) videoMode.id else audioMode.id)
            populateFormats(); loadThumbnail(m)
        }

    private fun showItems() {
        val state = listState ?: return
        if (StateHub.state.busy || listDialog?.isShowing == true) return
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        val dialog = AlertDialog.Builder(this).setTitle("動画を選ぶ（" + state.items.size + "件）")
            .setView(ScrollView(this).apply { addView(rows) }).setNegativeButton("閉じる", null).create()
        listDialog = dialog
        dialog.setOnDismissListener { pool.shutdownNow(); if (listDialog === dialog) listDialog = null }
        state.items.forEachIndexed { i, item ->
            val row = LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            row.addView(image, LinearLayout.LayoutParams(dp(94), dp(60)))
            val seconds = item.duration.toInt()
            val time = if (seconds > 0) "\n${seconds / 60}分${seconds % 60}秒" else ""
            row.addView(TextView(this).apply {
                text = "${i+1}. ${item.title}$time"; textSize = 15f
                setPadding(dp(10), 0, 0, 0); maxLines = 4
            }, LinearLayout.LayoutParams(0, -2, 1f))
            rows.addView(row)
            row.setOnClickListener {
                if (state !== listState || StateHub.state.busy) return@setOnClickListener
                dialog.dismiss()
                if (item.choices.isEmpty()) {
                    val shared = autoPlayChoice
                    input.setText(item.url)
                    if (shared) { shareFlow.accept(item.url); advanceSharedPreview() } else analyze()
                    listState = state
                    autoPlayChoice = shared
                    picker.visibility = View.VISIBLE
                } else {
                    choose(item)
                    val selected = state.copy(preview = item, message = "選択中：${i+1} / ${state.items.size}")
                    listState = selected
                    StateHub.publish(selected)
                    if (autoPlayChoice && preview.isEnabled) preview.performClick()
                }
            }
            if (item.thumbnail != null) pool.execute {
                val bitmap = ThumbnailLoader.load(item) ?: return@execute
                val small = android.graphics.Bitmap.createScaledBitmap(bitmap, dp(94), dp(60), true)
                runOnUiThread { if (listDialog === dialog && !isDestroyed) image.setImageBitmap(small) }
            }
        }
        dialog.show()
    }

    private fun render(s: DownloadState) {
        val currentUrl = MediaLink.parse(input.text.toString())
        if (shareFlow.acceptsResult(s.requestId) && s.items.isNotEmpty() && currentUrl == s.source && s !== listState) {
            autoPlayChoice = s.requestId != null
            listState = s
            picker.text = "動画を選ぶ（${s.items.size}件）"
            picker.visibility = View.VISIBLE
            if (s.preview == null) {
                picker.post {
                    if (resumed && listState === s) {
                        if (s.items.size == 1 && s.items.first().choices.isEmpty()) {
                            val shared = autoPlayChoice
                            val child = s.items.first().url
                            input.setText(child)
                            if (shared) { shareFlow.accept(child); advanceSharedPreview() } else analyze()
                        } else showItems()
                    }
                }
            }
        }
        picker.isEnabled = !s.busy
        if (shareFlow.acceptsResult(s.requestId) && s.preview != null && s.preview !== media && currentUrl == s.preview.url) {
            choose(s.preview)
        }
        preview.isEnabled = !s.busy && (if (modes.checkedRadioButtonId == audioMode.id) media?.audioPreview else media?.preview) != null
        read.isEnabled = !s.busy; input.isEnabled = !s.busy
        save.isEnabled = !s.busy && !checkingSavedFile && visibleChoices.isNotEmpty(); formats.isEnabled = !s.busy
        videoMode.isEnabled = !s.busy && media?.choices?.any { !it.audio } == true
        audioMode.isEnabled = !s.busy && media?.choices?.any { it.audio } == true
        cancel.visibility = if (s.busy && engineStatus != "更新中…") View.VISIBLE else View.GONE
        open.visibility = if (!s.busy && s.file != null) View.VISIBLE else View.GONE
        status.text = s.message
        progress.visibility = if (s.busy) View.VISIBLE else View.GONE
        progress.isIndeterminate = s.progress < 0; if (s.progress >= 0) progress.progress = s.progress
        refreshSettings()
        if (!s.busy) {
            shareFlow.complete(s.requestId, s.preview?.url, s.preview?.let { it.preview != null || it.audioPreview != null } == true)
            advanceSharedPreview()
        }
    }
    override fun onDestroy() {
        listDialog?.dismiss()
        thumbnailJob?.interrupt(); thumbnailJob = null
        super.onDestroy()
    }
    private fun loadThumbnail(info: MediaInfo) {
        thumbnailJob?.interrupt()
        thumbnail.setImageDrawable(null); thumbnail.visibility = View.GONE
        thumbnail.isClickable = false
        thumbnailStatus.visibility = View.VISIBLE
        thumbnailStatus.text = if (info.thumbnails.isEmpty()) "サムネイルは配信元から提供されていません。" else "サムネイルを読み込んでいます…"
        if (info.thumbnails.isEmpty()) return
        thumbnailJob = Thread {
            val bitmap = ThumbnailLoader.load(info)
            if (Thread.currentThread().isInterrupted) return@Thread
            runOnUiThread {
                if (isDestroyed || media !== info) return@runOnUiThread
                if (bitmap == null) {
                    thumbnailStatus.text = "サムネイルを表示できませんでした。動画の保存は続けられます。"
                } else {
                    thumbnail.setImageBitmap(bitmap); thumbnail.visibility = View.VISIBLE
                    thumbnail.contentDescription = "${info.title}のサムネイル。タップで拡大"
                    thumbnailStatus.text = "タップすると画像を大きく表示します。"
                    thumbnail.setOnClickListener {
                        val image = ImageView(this).apply {
                            setImageBitmap(bitmap); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = "${info.title}のサムネイル"
                        }
                        AlertDialog.Builder(this).setTitle("サムネイル").setView(image).setPositiveButton("閉じる", null).show()
                    }
                }
            }
        }.apply { start() }
    }
    private fun showSettings() {
        val body = root(); settingsBody = body
        settingsDialog = AlertDialog.Builder(this).setTitle("設定").setView(ScrollView(this).apply { addView(body) }).setNegativeButton("閉じる", null).create()
        settingsDialog?.setOnDismissListener { settingsBody = null; settingsDialog = null }
        refreshSettings(); settingsDialog?.show(); checkUpdates()
    }
    private fun refreshSettings() {
        val body = settingsBody ?: return
        body.removeAllViews()
        body.addView(text("ログイン・アカウント切替", 19f))
        val accounts = runCatching { AccountStore(this).list() }.getOrDefault(emptyList())
        MediaLink.sites.filterNot { it.id == "pornhub" }.forEach { site ->
            val active = getSharedPreferences("service-accounts", MODE_PRIVATE).getString(site.id, null)
                ?: if (site.id == "x") getPreferences(MODE_PRIVATE).getString("accountId", null) else null
            val label = accounts.find { it.id == active && it.service == site.id }?.label ?: "ログインせず使う"
            body.addView(button("${site.name}：$label") { chooseAccount(site) })
        }
        AdvancedSettingsActivity.addEntry(body, this)
        body.addView(text("アプリ本体：$appStatus"))
        body.addView(button("アプリを更新") {
            val remote = appRemote
            if (remote != null && AppUpdates.newer(remote.version, BuildConfig.VERSION_NAME)) {
                AlertDialog.Builder(this).setTitle("v${remote.version}の更新内容").setMessage(remote.notes.ifBlank { "配布ページで更新内容を確認できます。" })
                    .setPositiveButton("更新する") { _, _ -> jp.muya.xsaver.UpdateActivity.open(this) }.setNegativeButton("戻る", null).show()
            } else jp.muya.xsaver.UpdateActivity.open(this)
        })
        body.addView(text("共通エンジン：$engineStatus"))
        if (engineRemote != null && engineLocal != null && engineRemote!! > engineLocal!!) {
            body.addView(button("エンジンを更新") {
                if (StateHub.state.busy) { toast("保存が終わってから更新してください。"); return@button }
                engineStatus = "更新中…"; StateHub.publish(DownloadState(true, "取得エンジンを更新しています…")); refreshSettings()
                Thread {
                    val result = runCatching { synchronized(EngineGate.lock) {
                        YoutubeDL.init(applicationContext)
                        YoutubeDL.updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    } }
                    StateHub.publish(DownloadState(message = if (result.isSuccess) "取得エンジンを更新しました。" else "更新できませんでした。今のエンジンで保存できます。"))
                    runOnUiThread { if (!isDestroyed) { checkUpdates() } }
                }.start()
            }.apply { isEnabled = !StateHub.state.busy && engineStatus != "更新中…" })
        }
        body.addView(text("特殊処理：アプリ本体と一緒に更新（X Space・GoFile Center・TwFiles・TwimgFile・ピカピカなど）"))
        body.addView(button(if (checking) "更新を確認中…" else "更新を再確認") { checkUpdates() }.apply { isEnabled = !checking })
        body.addView(button("更新履歴") { AlertDialog.Builder(this).setTitle("更新履歴").setMessage(CHANGELOG).setPositiveButton("閉じる", null).show() })
        body.addView(text("使用する版")); VersionSwitcher.addTo(body, this, VersionSwitcher.CURRENT)
        body.addView(button("大容量警告：${NetworkPolicy.limit(this) / (1024 * 1024)} MB以上") {
            val field = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText((NetworkPolicy.limit(this@MainActivity) / (1024 * 1024)).toString()) }
            AlertDialog.Builder(this).setTitle("警告する容量（MB）").setView(field).setPositiveButton("保存") { _, _ ->
                val n = field.text.toString().toLongOrNull()
                if (n != null && n in 1..100000) { getSharedPreferences("settings", MODE_PRIVATE).edit().putLong("warningMB", n).apply(); refreshSettings() }
                else toast("1〜100000の数値を入力してください。")
            }.setNegativeButton("戻る", null).show()
        })
    }
    private fun chooseAccount(site: MediaSite) {
        if (StateHub.state.busy) { toast("保存が終わってから変更してください。"); return }
        val accounts = runCatching { AccountStore(this).list().filter { it.service == site.id } }.getOrElse { toast("アカウントを読み込めませんでした。"); return }
        val prefs = getSharedPreferences("service-accounts", MODE_PRIVATE)
        val choices = listOf("ログインせず使う") + accounts.map { it.label } + listOf("＋ ログイン", "保存したアカウントを管理")
        AlertDialog.Builder(this).setTitle(site.name).setItems(choices.toTypedArray()) { _, i ->
            when {
                i == 0 -> { prefs.edit().putString(site.id, "").apply(); clearPreview(); refreshSettings() }
                i <= accounts.size -> { prefs.edit().putString(site.id, accounts[i-1].id).apply(); clearPreview(); refreshSettings(); toast("${accounts[i-1].label}に切り替えました。") }
                i == accounts.size + 1 -> login(site, null)
                else -> AlertDialog.Builder(this).setTitle("管理するアカウント").setItems(accounts.map { it.label }.toTypedArray()) { _, index ->
                    val a = accounts[index]
                    AlertDialog.Builder(this).setTitle(a.label).setItems(arrayOf("名前変更", "ログインし直す", "端末から削除")) { _, action ->
                        when (action) {
                            0 -> {
                                val field = EditText(this).apply { setText(a.label); isSaveEnabled = false }
                                AlertDialog.Builder(this).setTitle("表示名").setView(field).setPositiveButton("保存") { _, _ ->
                                    runCatching { AccountStore(this).save(field.text.toString().ifBlank { a.label }, a.cookies, a.id, a.service) }.onSuccess { refreshSettings() }.onFailure { toast("変更できませんでした。") }
                                }.setNegativeButton("戻る", null).show()
                            }
                            1 -> login(site, a)
                            else -> AlertDialog.Builder(this).setTitle("端末からログイン状態を削除しますか？").setPositiveButton("削除") { _, _ ->
                                runCatching { AccountStore(this).remove(a.id) }.onSuccess {
                                    if (prefs.getString(site.id, null) == a.id) prefs.edit().putString(site.id, "").apply()
                                    if (site.id == "x") getPreferences(MODE_PRIVATE).edit().remove("accountId").apply()
                                    clearPreview(); refreshSettings()
                                }.onFailure { toast("削除できませんでした。") }
                            }.setNegativeButton("戻る", null).show()
                        }
                    }.show()
                }.setNegativeButton("戻る", null).show()
            }
        }.setNegativeButton("戻る", null).show()
    }
    private fun login(site: MediaSite, account: SavedAccount?) {
        startActivityForResult(Intent(this, LoginActivity::class.java).putExtra("service", site.id).putExtra("accountId", account?.id).putExtra("label", account?.label), 31)
    }
    @Deprecated("Platform activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 31 && resultCode == RESULT_OK && data != null) {
            val service = data.getStringExtra("service") ?: return
            getSharedPreferences("service-accounts", MODE_PRIVATE).edit().putString(service, data.getStringExtra("accountId")).apply()
            clearPreview(); refreshSettings(); toast("アカウントを保存しました。")
        }
    }
    private fun checkUpdates() {
        if (checking) return
        checking = true; appStatus = "確認中…"; engineStatus = "確認中…"; refreshSettings()
        Thread {
            val app = runCatching { AppUpdates.check() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                app.onSuccess { appRemote = it; appStatus = AppUpdates.status(it.version, BuildConfig.VERSION_NAME) }
                    .onFailure { appRemote = null; appStatus = "確認できませんでした。「アプリを更新」から再確認できます。" }
                refreshSettings()
            }
            val engine = runCatching {
                val remote = UpdateHttp.get("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest").let { JSONObject(it).getString("tag_name") }
                val local = synchronized(EngineGate.lock) {
                    YoutubeDL.init(applicationContext)
                    YoutubeDL.execute(YoutubeDLRequest(emptyList()).addOption("--version")).out.trim()
                }
                remote to local
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                checking = false
                engine.onSuccess { (remote, local) -> engineRemote = remote; engineLocal = local; engineStatus = if (remote <= local) "最新版（$local）" else "$local → $remote 更新あり" }
                    .onFailure { engineRemote = null; engineStatus = "確認できませんでした（保存は利用できます）" }
                refreshSettings()
            }
        }.start()
    }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    companion object {
        const val CHANGELOG = "v1.25 · 2026/12/21\n・複数動画の一覧から選んで再生・保存（最大100件）\n・前の版はv1.24へ切替可能\n\nv1.24 · 2026/12/13\n・TwimgFileで「ページ構成が変わった」と表示される問題を修正\n・前の版はv1.23へ切替可能\n\nv1.23 · 2026/12/07\n・Twitterfile.com の動画リンクに対応\n・前の版はv1.22へ切替可能\n\nv1.22 · 2026/12/04\n・ピカピカ動画へ配信背景と過去コメントを合成\n・コメントを取得できない場合は動画内と完了画面で案内\n・前の版はv1.21へ切替可能\n\nv1.21 · 2026/12/03\n・ピカピカの公開アーカイブに対応\n・音声のみ／映像付きの保存を選択\n・配信者ID別に保存\n・前の版はv1.20へ切替可能\n\nv1.20 · 2026/11/14\n・tweetjp.comの動画リンクに対応\n・保存先をtweetjp.comに分けて表示\n・分:秒形式の動画時間を読み取り\n・前の版はv1.19へ切替可能\n\nv1.19 · 2026/11/08\n・gofile.guru／gofile.bid／gofile.memeに対応\n・サイト別の取得先と保存先を追加\n・twfiles.comの取得方式を再確認\n・前の版はv1.18へ切替可能\n\nv1.18 · 2026/11/05\n・分割配信が取れないとき、別の保存エンジンで自動再試行\n・再試行で取得したファイルの長さを確認\n・前の版はv1.17へ切替可能\n\nv1.17 · 2026/11/05\n・分割配信を保存できない場合、順番に取り直す\n・配信データの取得失敗をわかりやすく表示\n・前の版はv1.16へ切替可能\n\nv1.16 · 2026/11/04\n・共有から開くと動画情報を自動取得\n・読み込み後にプレビューを自動表示\n・戻っただけでは自動再生を繰り返さない\n・前の版はv1.15へ切替可能\n\nv1.15 · 2026/11/01\n・設定を開くと更新情報を取り直すよう修正\n・配布元の古いキャッシュを使わないよう改善\n・アプリの更新ボタンを常に表示\n・前の版はv1.14へ切替可能\n\nv1.14 · 2026/11/01\n・保存前の動画・音声プレビューに対応\n・再生／一時停止／シーク操作\n・画面を離れると再生を停止\n・前の版はv1.13へ切替可能\n\nv1.13 · 2026/11/01\n・動画のサムネイル表示を改善\n・GoFile・TwFiles系の表紙画像に対応\n・サムネイルをタップすると拡大表示\n・前の版はv1.12へ切替可能\n\nv1.12 · 2026/10/26\n・TwimgFile（twimgfile.com）の動画リンクに対応\n・同じ仕組みのサイトを自動で追加確認\n・保存先をTwimgFileに分けて表示\n・前の版はv1.11へ切替可能\n\nv1.11 · 2026/10/25\n・TwFiles（twfiles.com）の個別動画リンクに対応\n・保存アプリの案内を経由せず動画情報を取得\n・保存先にTwFilesを表示\n・前の版はv1.10へ切替可能\n\nv1.10 · 2026/10/23\n・gofile.diyの動画リンクに対応\n・リンク元に合わせた通信処理へ変更\n・前の版はv1.09へ切替可能\n\nv1.09 · 2026/10/22\n・SpankBang専用の通信処理を追加（試験対応）\n・既存サイトの取得処理とログイン情報を維持\n・前の版はv1.08へ切替可能\n\nv1.08 · 2026/10/22\n・GoFile Centerの個別動画リンクに対応\n・リンクから動画と音声の形式を自動取得\n・パスワード付き・期限切れ・フォルダーは理由を表示\n・ログイン情報と詳細設定、保存記録を保持\n\nv1.07 · 2026/10/19\n・詳細設定を追加し、初回にパスワードを設定\n・次回からはパスワードで開き、画面を離れると再ロック\n・通常画面のログイン一覧を整理\n・ログイン情報・設定・保存記録を維持\n\nv1.06 · 2026/10/19\n・保存成功時に重複確認用の記録を端末内へ保持\n・同じ動画・音声・形式の保存先にファイルがあれば重複を通知\n・削除または移動済みなら案内して再ダウンロード\n・記録はこの版で保存したファイルから対象\n\nv1.05 · 2026/10/12\n・更新用の署名を固定する仕組み\n・アプリ内でAPKを取得して上書き更新\n・更新前に同じアプリ・署名か確認\n・v1.04以前は署名が異なるため、そのまま上書き不可\n\nv1.04 · 2026/10/12\n・通信の応答待ちを20秒から60秒へ\n・一時的な通信エラーの再試行を改善\n・取得に失敗した理由をわかりやすく表示\n\nv1.03 · 2026/10/11\n・MOVIE&AUDIO-TOOLへ名称変更\n・URLでサービスを自動判別\n・サムネイル、タイトル、長さ、画質と推定容量\n・動画／音声の形式選択、音声品質を保って保存\n・サービス別ログインとアカウント管理\n・起動時に本体・エンジンの更新を確認\n・最新版の項目は更新ボタン非表示\n・大容量保存時の通信警告\n・設定から旧版へ切替\n\nv1.02\n・Xの画面入力ログイン、複数アカウント管理\n・新旧版切替とアプリ更新確認\n\nv1.00\n・X動画、録音済みSpaceの保存"
    }
}
