package jp.muya.xsaver

import android.app.*
import android.content.ContentValues
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@androidx.media3.common.util.UnstableApi
class DownloadService : Service() {
    companion object {
        const val ANALYZE = "jp.muya.xsaver.ANALYZE"
        const val DOWNLOAD = "jp.muya.xsaver.DOWNLOAD"
        const val UPDATE = "jp.muya.xsaver.UPDATE"
        const val CANCEL = "jp.muya.xsaver.CANCEL"
        private const val CHANNEL = "download"
        private const val NOTICE = 1
    }
    @Volatile private var working = false
    @Volatile private var cancelled = false
    @Volatile private var networkInterrupted = false
    private var requestId: String? = null
    private val processId = UUID.randomUUID().toString()
    private var wake: PowerManager.WakeLock? = null
    private var cookieFile: File? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "保存中の進捗", NotificationManager.IMPORTANCE_LOW)
        )
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            if (working) {
                cancelled = true
                StateHub.publish(DownloadState(true, "キャンセルしています…"))
                cancelProcesses()
            } else stopSelf()
            return START_NOT_STICKY
        }
        if (working) return START_NOT_STICKY
        val updating = intent?.action == UPDATE
        val analyzing = intent?.action == ANALYZE
        val itemKey = intent?.getStringExtra("itemKey")
        val selection = intent?.getStringExtra("format")
        val audioOnly = intent?.getBooleanExtra("audio", false) == true
        val mobileApproved = intent?.getBooleanExtra("mobileApproved", false) == true
        val removedApprovedKey = intent?.getStringExtra("removedApprovedKey")
        val url = MediaLink.parse(intent?.getStringExtra("url").orEmpty())
        val accountId = intent?.getStringExtra("accountId")
        intent?.removeExtra("url")
        intent?.removeExtra("accountId")
        if (!updating && url == null) { stopSelf(); return START_NOT_STICKY }
        requestId = intent?.getStringExtra("requestId")
        intent?.removeExtra("requestId")
        working = true
        cancelled = false
        networkInterrupted = false
        val first = if (updating) "取得エンジンを更新しています…" else "内容を確認しています…"
        startForeground(NOTICE, notification(first))
        StateHub.publish(DownloadState(true, first))
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xsaver:download").apply { acquire(6 * 60 * 60 * 1000L) }
        Thread({ synchronized(EngineGate.lock) { runJob(itemKey, url, updating, accountId, analyzing, selection, audioOnly, mobileApproved, removedApprovedKey) } }, "x-saver-job").start()
        return START_NOT_STICKY
    }
    private fun cancelProcesses() {
        YoutubeDL.destroyProcessById(processId)
        SpankBangEngine.cancel(processId)
    }
    private fun checkCancel() { if (cancelled) throw CancellationException() }
    private fun runJob(itemKey: String?, url: String?, updating: Boolean, accountId: String?, analyzing: Boolean, selection: String?, audioOnly: Boolean, mobileApproved: Boolean, removedApprovedKey: String?) {
        val tasks = File(cacheDir, "downloads")
        val published = mutableListOf<Uri>()
        var finished = false
        var result = DownloadState(message = "処理を終了しました。")
        try {
            tasks.deleteRecursively() // Also removes leftovers after force-stop/process death.
            cleanPendingRows()
            checkCancel()
            YoutubeDL.init(applicationContext)
            FFmpeg.init(applicationContext)
            checkCancel()
            if (updating) {
                YoutubeDL.updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                checkCancel()
                result = DownloadState(message = "取得エンジンを更新しました。")
                finished = true
                return
            }
            val task = File(tasks, UUID.randomUUID().toString()).apply { check(mkdirs()) }
            val output = File(task, "media").apply { check(mkdirs()) }
            val session = if (accountId == null) null else {
                AccountStore(this).list().find { it.id == accountId && it.service == MediaLink.detect(url!!)?.id }?.cookies
                    ?: throw IllegalStateException("選択したアカウントが見つかりません。アカウントを選び直してください。")
            }
            if (session != null) cookieFile = File(task, "session.txt").apply { writeText(SessionCookies.filter(session, MediaLink.detect(url!!)?.id ?: "x")) }
            val pikapika = if (Pikapika.supports(url!!)) {
                val page = Pikapika.REFERER + "room/" + Pikapika.roomId(url)
                Pikapika.parse(url, Pikapika.read(page, ::checkCancel).toString(Charsets.UTF_8))
            } else null
            var archiveDuration = 0.0
            val archiveTracks = pikapika?.let {
                val (duration, firstSegment) = Pikapika.archiveManifest(it.url, Pikapika.read(it.url, ::checkCancel).toString(Charsets.UTF_8))
                archiveDuration = duration
                show("ピカピカの音声・映像の形式を確認しています…")
                val sample = File(task, "track-probe.ts")
                try {
                    sample.writeBytes(Pikapika.read(firstSegment, ::checkCancel, prefix = true))
                    checkCancel()
                    PikapikaProbe.tracks(sample)
                } finally { sample.delete() }
            }
            var gofile = if (GofileCenter.supports(url)) try {
                GofileCenter.resolve(url, ::checkCancel)
            } catch (folder: GofileCenter.Folder) {
                check(analyzing) { "リンクを読み込み直してください。" }
                result = DownloadState(message = "フォルダーから動画を選んでください。", source = url, items = folder.items)
                finished = true
                return
            } else null
            checkCancel()
            val infoRequest = baseRequest(pikapika?.url ?: gofile?.url ?: url).addOption("--dump-single-json").addOption("--skip-download")
            if (pikapika != null) infoRequest.addOption("--referer", Pikapika.REFERER)
            if (gofile != null) infoRequest.addOption("--referer", gofile.referer)
            val spankbang = SpankBangPolicy.supports(url)
            val extracted = try {
                if (spankbang) SpankBangEngine.execute(this, infoRequest, processId, ::checkCancel)
                else YoutubeDL.execute(infoRequest, processId, null).out
            } catch (error: Exception) {
                checkCancel()
                if (pikapika != null || gofile != null || spankbang || !DownloadFailure.unsupported(error) || !GofileCenter.compatibleCandidate(url)) throw error
                show("このサイトの動画情報を確認しています…")
                val compatible = try { GofileCenter.resolveCompatible(url, ::checkCancel) }
                    catch (probeError: Exception) { checkCancel(); throw error }
                gofile = compatible
                val fallback = baseRequest(compatible.url).addOption("--dump-single-json").addOption("--skip-download")
                    .addOption("--referer", compatible.referer)
                YoutubeDL.execute(fallback, processId, null).out
            }
            val responseJson = when {
                pikapika != null -> pikapika.annotate(JSONObject(extracted), archiveDuration, archiveTracks!!).put("webpage_url", url).toString()
                gofile != null -> gofile.annotate(JSONObject(extracted)).put("webpage_url", url).toString()
                else -> extracted
            }
            checkCancel()
            val candidates = MediaFormats.candidates(url, JSONObject(responseJson))
            if (analyzing && candidates.size > 1) {
                result = DownloadState(message = "動画を選んでください。", source = url, items = candidates.map { it.first })
                finished = true
                return
            }
            val (media, leaf) = if (analyzing) candidates.single() else MediaFormats.selected(candidates, itemKey)
            val info = leaf.toString()
            if (analyzing) {
                result = DownloadState(message = if (pikapika != null) "動画保存では背景と取得できた過去コメントを付けます。プレビューは元の音声・映像です。" else "形式を選んで保存できます。", preview = media)
                finished = true
                return
            }
            val choice = media.choices.find { it.selector == selection && it.audio == audioOnly }
                ?: throw IllegalStateException("選択した形式が変わりました。動画を読み込み直してください。")
            val history = DownloadHistoryStore(this)
            val historyKey = DownloadIdentity.selection(media.identity, choice.selector + if (pikapika != null && !audioOnly) ":comments-background-v1" else "", choice.audio, choice.extension)
            val lookup = history.inspect(historyKey)
            when (lookup.presence) {
                DownloadPresence.EXISTS -> {
                    result = DownloadState(message = DownloadHistory.EXISTS_MESSAGE,
                        file = lookup.file?.let { Uri.parse(it.uri) }, mime = lookup.file?.mime)
                    finished = true
                    return
                }
                DownloadPresence.REMOVED -> if (removedApprovedKey != historyKey) {
                    result = DownloadState(message = DownloadHistory.REMOVED_MESSAGE + "。もう一度ダウンロードを押すと再取得できます。", preview = media)
                    finished = true
                    return
                }
                DownloadPresence.UNAVAILABLE -> throw IllegalStateException(DownloadHistory.UNAVAILABLE_MESSAGE)
                DownloadPresence.NEW -> Unit
            }
            if (NetworkPolicy.needsWarning(this, choice.bytes) && !mobileApproved)
                throw IllegalStateException("Wi-Fi・有線接続ではありません。もう一度読み込み、通信量の確認後に保存してください。")
            val metadata = File(task, "info.json").apply { writeText(info) }
            fun saveRequest(concurrency: Int, alternate: Boolean = false) = baseRequest(null)
                .addOption("--load-info-json", metadata.absolutePath)
                .addOption("-o", File(output, "%(title).100B [%(id)s].%(ext)s").absolutePath)
                .addOption("--windows-filenames")
                .addOption("--concurrent-fragments", concurrency)
                .addOption("--no-mtime")
                .apply {
                    gofile?.let { addOption("--referer", it.referer) }
                    if (pikapika != null) addOption("--referer", Pikapika.REFERER)
                    if (alternate) {
                        addOption("--downloader", "ffmpeg")
                        addOption("--downloader-args", "ffmpeg_i:-xerror -rw_timeout 60000000")
                    }
                    addOption("-f", choice.selector)
                    if (audioOnly) addOption("-x").addOption("--audio-format", "best")
                    else if (choice.selector.contains('+')) addOption("--merge-output-format", "mkv")
                }
            show(if (audioOnly) "音声をダウンロードしています…" else "動画をダウンロードしています…")
            checkCancel()
            var lastNotice = 0L
            val progress: (Float, Long, String) -> Unit = { percent, _, _ ->
                // Raw downloader output may contain URLs: do not display or log it.
                if (!mobileApproved && !NetworkPolicy.trusted(this) && (choice.bytes == null || choice.bytes >= NetworkPolicy.limit(this))) {
                    networkInterrupted = true
                    cancelled = true
                    cancelProcesses()
                } else if (cancelled) cancelProcesses()
                else {
                    val p = percent.toInt().coerceIn(0, 100)
                    val message = if (p == 100) "取得データを仕上げています…" else "ダウンロードしています… $p%"
                    StateHub.publish(DownloadState(true, message, p))
                    if (System.currentTimeMillis() - lastNotice > 1000) {
                        getSystemService(NotificationManager::class.java).notify(NOTICE, notification(message))
                        lastNotice = System.currentTimeMillis()
                    }
                }
            }
            fun clearAttempt() {
                checkCancel()
                check(output.deleteRecursively() && output.mkdirs()) { "一時ファイルを作り直せませんでした。" }
            }
            val parsedInfo = JSONObject(info)
            var usedAlternate = false
            if (spankbang) SpankBangEngine.execute(this, saveRequest(4), processId, ::checkCancel, progress)
            else try {
                YoutubeDL.execute(saveRequest(4), processId, progress)
            } catch (error: Exception) {
                checkCancel()
                if (!DownloadFailure.retrySerialHls(parsedInfo, choice.selector, error)) throw error
                show("動画の一部を取得できなかったため、順番に取り直しています…")
                clearAttempt()
                try {
                    YoutubeDL.execute(saveRequest(1), processId, progress)
                } catch (serialError: Exception) {
                    checkCancel()
                    if (!DownloadFailure.retryAlternateHls(parsedInfo, choice.selector, media.duration, serialError)) throw serialError
                    clearAttempt()
                    show("別の保存エンジンで取り直しています…")
                    // FFmpeg may emit no progress callback until it exits.
                    val guard = if (!mobileApproved && (choice.bytes == null || choice.bytes >= NetworkPolicy.limit(this))) {
                        Executors.newSingleThreadScheduledExecutor().apply {
                            scheduleWithFixedDelay({
                                if (networkInterrupted || (!cancelled && !NetworkPolicy.trusted(this@DownloadService))) {
                                    networkInterrupted = true
                                    cancelled = true
                                    cancelProcesses()
                                }
                            }, 0, 1, TimeUnit.SECONDS)
                        }
                    } else null
                    try {
                        checkCancel()
                        YoutubeDL.execute(saveRequest(1, alternate = true), processId, null)
                        checkCancel()
                        usedAlternate = true
                    } catch (alternateError: Exception) {
                        checkCancel()
                        throw IllegalStateException("別の保存エンジンでも失敗しました。\n" + DownloadFailure.message(alternateError))
                    } finally {
                        guard?.shutdownNow()
                    }
                }
            }
            checkCancel()
            var files = output.listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("mp4", "mkv", "webm", "m4a", "mp3", "opus", "ogg", "flac", "wav", "aac", "mov", "mka") && it.length() > 0 }.orEmpty()
            if (files.isEmpty()) throw IllegalStateException("保存できるファイルが生成されませんでした。")
            if (usedAlternate) {
                show("動画・音声が最後まで取得できたか確認しています…")
                val file = files.singleOrNull()
                val actualMs = file?.let { saved ->
                    runCatching {
                        MediaMetadataRetriever().use { retriever ->
                            retriever.setDataSource(saved.absolutePath)
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        }
                    }.getOrNull()
                }
                check(DownloadFailure.completeDuration(media.duration, actualMs)) {
                    "別の保存エンジンで取得しましたが、最後まで揃ったことを確認できなかったため保存しませんでした。"
                }
            }
            var overlayNotice = ""
            if (pikapika != null && !audioOnly) {
                show("過去コメントと配信背景を読み込んでいます…")
                val timeline = PikapikaTimeline.load(pikapika, (media.duration * 1000).toLong(), ::checkCancel)
                val images = PikapikaRender.images(pikapika, timeline, ::checkCancel)
                try {
                    val source = files.singleOrNull() ?: throw IllegalStateException("合成元の動画を確認できませんでした。")
                    val composedDir = File(task, "composed").apply { check(mkdirs()) }
                    val composed = File(composedDir, source.nameWithoutExtension + " [コメント・背景付き].mp4")
                    show("コメントと配信背景を動画に付けています…")
                    PikapikaRender.render(this, source, composed, pikapika, timeline, (media.duration * 1000).toLong(), images, ::checkCancel) { p ->
                        show("コメントと配信背景を動画に付けています… $p%")
                    }
                    val actualMs = MediaMetadataRetriever().use { retriever ->
                        retriever.setDataSource(composed.absolutePath)
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    }
                    check(DownloadFailure.completeDuration(media.duration, actualMs)) { "動画の最後まで合成できなかったため保存しませんでした。" }
                    files = listOf(composed)
                    if (timeline.comments.isEmpty()) overlayNotice = "\n元サイトから過去コメントが返らなかったため、背景付きで保存しました。動画内にも表示しています。"
                } finally { images.values.forEach { it.recycle() } }
            }
            fun mediaMime(file: File): String = when (file.extension.lowercase()) {
                "mkv" -> "video/x-matroska"; "webm" -> if (audioOnly) "audio/webm" else "video/webm"
                "m4a" -> "audio/mp4"; "mp3" -> "audio/mpeg"; "opus", "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"; "wav" -> "audio/wav"; "aac" -> "audio/aac"; "mka" -> "audio/x-matroska"
                else -> if (audioOnly) "audio/mp4" else "video/mp4"
            }
            val mime = mediaMime(files.first())
            val folder = "Download/MOVIE&AUDIO-TOOL/${MediaLink.folder(url)}/${if (audioOnly) "音声" else "動画"}/${media.uploader.ifBlank { "投稿者不明" }}/"
            show("端末に保存しています…")
            for (file in files) {
                checkCancel()
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                    put(MediaStore.Downloads.MIME_TYPE, mediaMime(file))
                    put(MediaStore.Downloads.RELATIVE_PATH, folder)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("保存先を作成できませんでした。")
                published.add(uri)
                contentResolver.openOutputStream(uri, "w")?.use { dest ->
                    file.inputStream().use { source ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            checkCancel()
                            val n = source.read(buffer)
                            if (n < 0) break
                            dest.write(buffer, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("保存先に書き込めませんでした。")
            }
            checkCancel()
            for (uri in published) contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            finished = true
            val recorded = runCatching {
                history.record(SavedDownload(historyKey, published.mapIndexed { i, uri -> history.describe(uri, mediaMime(files[i])) }, System.currentTimeMillis()))
            }.isSuccess
            val message = if (files.size == 1) "${files.first().name}\nダウンロードしました。" else "${files.size}件のファイルをダウンロードしました。"
            result = DownloadState(message = message + overlayNotice + if (recorded) "" else "\n重複確認用の記録を保存できませんでした。", file = published.first(), mime = mime)
        } catch (e: Exception) {
            val message = when {
                networkInterrupted -> "Wi-Fi・有線接続が切れたため停止しました。通信量を確認して保存し直してください。"
                cancelled || e is CancellationException || e is YoutubeDL.CanceledException -> "キャンセルしました。"
                else -> DownloadFailure.message(e)
            }
            result = DownloadState(message = message)
        } finally {
            if (!finished) published.forEach { uri -> runCatching { contentResolver.delete(uri, null, null) } }
            tasks.deleteRecursively()
            cookieFile = null
            if (wake?.isHeld == true) wake?.release()
            working = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            StateHub.publish(result.copy(requestId = requestId))
        }
    }
    private fun baseRequest(url: String?): YoutubeDLRequest {
        val request = (if (url == null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(url))
            .addOption("--ignore-config").addOption("--no-cache-dir")
            .apply {
                if (url != null && MediaLink.detect(url)?.id == "x" && !url.contains("/spaces/")) addOption("--yes-playlist")
                else addOption("--no-playlist")
                if (url != null) addOption("--playlist-end", 100)
            }
            // Timeout applies to a stalled network operation, not the complete video.
            .addOption("--socket-timeout", 60)
            .addOption("--retries", 5).addOption("--fragment-retries", 5)
            .addOption("--extractor-retries", 3)
            .addOption("--retry-sleep", "http:exp=1:10")
            .addOption("--retry-sleep", "fragment:exp=1:10")
            .addOption("--retry-sleep", "extractor:exp=1:10")
            .addOption("--abort-on-unavailable-fragments")
        cookieFile?.let { request.addOption("--cookies", it.absolutePath) }
        return request
    }
    private fun leaves(item: JSONObject): List<JSONObject> {
        val entries = item.optJSONArray("entries") ?: return listOf(item)
        return (0 until entries.length()).flatMap { i -> entries.optJSONObject(i)?.let { leaves(it) }.orEmpty() }
    }
    private fun cleanPendingRows() {
        // Scoped storage exposes this application's unfinished rows, not other apps' pending data.
        contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.IS_PENDING}=1 AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?", arrayOf("Download/MOVIE&AUDIO-TOOL/%"), null)?.use { rows ->
            val ids = mutableListOf<Long>()
            while (rows.moveToNext()) ids.add(rows.getLong(0))
            ids.forEach { id -> contentResolver.delete(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), null, null) }
        }
    }
    private fun show(message: String) {
        StateHub.publish(DownloadState(true, message))
        getSystemService(NotificationManager::class.java).notify(NOTICE, notification(message))
    }
    private fun notification(message: String): Notification {
        val view = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val cancel = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(jp.muya.xsaver.R.drawable.ic_download)
            .setContentTitle("MOVIE&AUDIO-TOOL").setContentText(message).setContentIntent(view).setOnlyAlertOnce(true)
            .setOngoing(true).addAction(Notification.Action.Builder(null, "キャンセル", cancel).build()).build()
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        cancelProcesses()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() {
        cancelled = true
        cancelProcesses()
        if (wake?.isHeld == true) wake?.release()
        super.onDestroy()
    }
}
