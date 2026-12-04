package jp.muya.xsaver

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/** Reads public archive metadata only; live, paid and unavailable rooms are rejected. */
object Pikapika {
    const val REFERER = "https://pikapika.live/"
    fun supports(url: String): Boolean = runCatching {
        URI(url).host?.lowercase()?.removePrefix("www.") == "pikapika.live"
    }.getOrDefault(false)
    fun roomId(url: String): String {
        val uri = URI(url)
        require(supports(url) && uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1, 443))
        return Regex("/(?:index/)?room/([0-9]{1,24})/?").matchEntire(uri.path.orEmpty())?.groupValues?.get(1)
            ?: throw IllegalArgumentException("ピカピカのアーカイブのリンクを指定してください。")
    }
    fun parse(page: String, html: String): PikapikaArchive {
        val id = roomId(page)
        // Parse only the one JSON object assigned by the public room page, never execute JavaScript.
        val start = Regex("window\\.initRoomData\\s*=\\s*").find(html)?.range?.last?.plus(1)
            ?: throw IllegalStateException("ピカピカのアーカイブ情報が見つかりませんでした。")
        require(html.getOrNull(start) == '{') { "ピカピカのページ構成が変わったため読み込めません。" }
        var depth = 0; var quoted = false; var escaped = false; var end = -1
        for (i in start until html.length) {
            val c = html[i]
            if (quoted) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { end = i + 1; break } }
            }
        }
        check(end > start) { "ピカピカのアーカイブ情報を読み取れませんでした。" }
        val data = JSONObject(html.substring(start, end))
        require(data.optString("roomIdStr") == id) { "ピカピカの配信IDを確認できませんでした。" }
        check(data.optDouble("goldPrice", -1.0) == 0.0) { "ピカピカの有料・限定アーカイブには対応していません。" }
        check(data.optInt("status", -1) == 10) { "公開済みのピカピカのアーカイブを指定してください。配信中の録音には対応していません。" }
        val source = data.optString("videoUrl")
        require(allowedSource(source) && URI(source).path.endsWith(".m3u8", true)) { "ピカピカのアーカイブ配信先を確認できませんでした。" }
        val user = data.optJSONObject("userInfo")
        val uploader = data.optString("uid").takeIf { it.matches(Regex("[0-9]{1,24}")) } ?: "投稿者不明"
        val cover = user?.optString("headPortraitUrl").orEmpty().let {
            if (it.startsWith("http://res.cdn.hongdoufm.com/")) it.replaceFirst("http:", "https:") else it
        }.takeIf { allowedSource(it) }
        return PikapikaArchive(id, source, data.optString("title").ifBlank { "ピカピカ $id" }.take(300), uploader, cover)
    }
    fun allowedSource(url: String): Boolean = runCatching {
        val uri = URI(url); val host = uri.host.orEmpty().lowercase()
        uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1, 443) &&
            (host.endsWith(".hongdoufm.com") || host.endsWith(".pikapika.live"))
    }.getOrDefault(false)
    fun archiveManifest(url: String, text: String): Pair<Double, String> {
        require(allowedSource(url))
        val lines = text.lineSequence().map { it.trim() }.toList()
        check(lines.firstOrNull() == "#EXTM3U" && "#EXT-X-ENDLIST" in lines) {
            "ピカピカのアーカイブは準備中か、配信が終了していません。時間をおいて読み込み直してください。"
        }
        check(lines.none { it.startsWith("#EXT-X-KEY:") && !it.contains("METHOD=NONE") }) { "このピカピカの配信形式には対応していません。" }
        check(lines.none { it.startsWith("#EXT-X-MAP:") }) { "このピカピカの配信形式には対応していません。" }
        val durations = lines.filter { it.startsWith("#EXTINF:") }.map {
            it.substringAfter(':').substringBefore(',').toDoubleOrNull()?.takeIf { n -> n.isFinite() && n > 0 }
                ?: throw IllegalStateException("アーカイブの長さを確認できませんでした。")
        }
        check(durations.isNotEmpty()) { "アーカイブの動画データが見つかりませんでした。" }
        val segments = lines.filter { it.isNotEmpty() && !it.startsWith('#') }.map { URI(url).resolve(it).toASCIIString() }
        require(segments.size == durations.size && segments.all { allowedSource(it) }) { "アーカイブの配信先を確認できませんでした。" }
        val duration = durations.sum()
        check(duration.isFinite() && duration > 0)
        return duration to segments.first()
    }
    fun read(url: String, checkCancel: () -> Unit, limit: Int = 2 * 1024 * 1024, prefix: Boolean = false): ByteArray {
        val uri = URI(url)
        require((uri.host == "pikapika.live" && uri.scheme == "https" && uri.port in setOf(-1, 443) && uri.userInfo == null) || allowedSource(url))
        require(InetAddress.getAllByName(uri.host).all {
            !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isSiteLocalAddress && !it.isMulticastAddress &&
                !(it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc)
        })
        checkCancel()
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 30000; c.readTimeout = 60000; c.instanceFollowRedirects = false; c.useCaches = false
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            c.setRequestProperty("Referer", REFERER)
            check(c.responseCode == 200) { "ピカピカの配信データを取得できませんでした。元のページで再生できるか確認してください。" }
            return c.inputStream.use { input ->
                val result = ByteArrayOutputStream(); val buffer = ByteArray(16384)
                while (true) {
                    checkCancel()
                    if (prefix && result.size() == limit) break
                    val n = input.read(buffer, 0, if (prefix) minOf(buffer.size, limit - result.size()) else buffer.size)
                    if (n < 0) break
                    check(result.size() + n <= limit) { "ピカピカの応答が大きすぎます。" }
                    result.write(buffer, 0, n)
                }
                result.toByteArray()
            }
        } finally { c.disconnect() }
    }
}

data class PikapikaTracks(val video: String?, val audio: String?, val width: Int = 0, val height: Int = 0)
data class PikapikaArchive(val id: String, val url: String, val title: String, val uploader: String, val thumbnail: String?) {
    fun annotate(info: JSONObject, duration: Double, tracks: PikapikaTracks): JSONObject {
        check(tracks.audio != null) { "ピカピカの音声トラックを確認できませんでした。" }
        info.put("id", id).put("extractor_key", "Pikapika").put("extractor", "pikapika")
            .put("title", title).put("uploader_id", uploader).put("uploader", uploader)
            .put("duration", duration).put("is_live", false).put("live_status", "was_live")
        thumbnail?.let { info.put("thumbnail", it) }
        info.put("http_headers", JSONObject().put("Referer", Pikapika.REFERER).put("User-Agent", "Mozilla/5.0"))
        val formats = info.optJSONArray("formats")
        val rows = if (formats == null) listOf(info) else (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
        for (row in rows) {
            row.put("vcodec", tracks.video ?: "none").put("acodec", tracks.audio)
            if (tracks.width > 0) row.put("width", tracks.width)
            if (tracks.height > 0) row.put("height", tracks.height)
        }
        return info
    }
}
