package jp.muya.xsaver

import org.json.JSONArray
import org.json.JSONObject

/** Public replay events only. The live chat embedded in a page may belong to another room. */
data class PikapikaComment(val timeMs: Long, val author: String, val text: String)
data class PikapikaBackground(val timeMs: Long, val url: String?)
data class PikapikaTimeline(val comments: List<PikapikaComment>, val backgrounds: List<PikapikaBackground>) {
    fun visible(timeMs: Long): List<PikapikaComment> {
        var lo = 0; var hi = comments.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (comments[mid].timeMs <= timeMs) lo = mid + 1 else hi = mid }
        return comments.subList(maxOf(0, lo - 8), lo)
    }
    fun background(timeMs: Long) = backgrounds.lastOrNull { it.timeMs <= timeMs }?.url
    companion object {
        fun parse(roomId: String, durationMs: Long, rows: List<JSONObject>): PikapikaTimeline {
            val comments = mutableListOf<PikapikaComment>()
            val backgrounds = mutableListOf<PikapikaBackground>()
            for (row in rows) {
                if (row.optString("roomId") != roomId) continue
                val time = row.optLong("relativeTime", -1)
                if (time < 0 || time > durationMs) continue
                val content = when (val raw = row.opt("content")) {
                    is JSONObject -> raw
                    is String -> runCatching { JSONObject(raw) }.getOrNull()
                    else -> null
                } ?: continue
                when (row.optInt("bizType")) {
                    4 -> {
                        val text = content.optString("c").trim()
                        if (text.isNotEmpty() && text != "null") comments.add(PikapikaComment(time, content.optString("n").take(80), text.take(1000)))
                    }
                    1 -> {
                        val raw = content.optString("picUrl")
                        if (raw.isBlank()) backgrounds.add(PikapikaBackground(time, null))
                        else {
                            val url = if (raw.startsWith("http://res.cdn.hongdoufm.com/")) raw.replaceFirst("http:", "https:")
                                else if (raw.startsWith("https://")) raw else "https://res.cdn.hongdoufm.com/" + raw.trimStart('/')
                            if (Pikapika.allowedSource(url)) backgrounds.add(PikapikaBackground(time, url))
                        }
                    }
                }
            }
            return PikapikaTimeline(comments.distinct().sortedBy { it.timeMs }, backgrounds.distinct().sortedBy { it.timeMs })
        }
        fun load(archive: PikapikaArchive, durationMs: Long, checkCancel: () -> Unit,
                 read: (String) -> String = { Pikapika.read(it, checkCancel, 4 * 1024 * 1024).toString(Charsets.UTF_8) }): PikapikaTimeline {
            require(durationMs in 1..43_200_000L) { "コメント付き動画は12時間以内のアーカイブに対応しています。" }
            val rows = mutableListOf<JSONObject>()
            fun fetch(type: Int, cursor: Long, pageNo: Int): JSONObject {
                checkCancel()
                val url = "https://pikapika.live/api/v201/message/readMsg?roomId=${archive.id}&bizType=$type&cursor=$cursor&pageSize=1000&pageNo=$pageNo"
                val root = JSONObject(read(url))
                check(root.optJSONObject("h")?.optInt("code") == 200) { "ピカピカの過去コメント・背景を取得できませんでした。時間をおいて再試行してください。" }
                val body = root.optJSONObject("b") ?: throw IllegalStateException("過去コメントの応答を読み取れませんでした。")
                val data = body.optJSONArray("data") ?: JSONArray()
                check(rows.size + data.length() <= 50_000) { "過去コメントが多すぎるため、このアーカイブの合成には対応していません。" }
                for (i in 0 until data.length()) data.optJSONObject(i)?.let { rows.add(it) }
                return body
            }
            var cursor = 0L
            while (cursor <= durationMs) {
                val first = fetch(4, cursor, 1)
                val pages = first.optInt("pageTotal", 1).coerceAtLeast(1)
                check(pages <= 100) { "過去コメントの件数が多すぎます。" }
                for (p in 2..pages) fetch(4, cursor, p)
                val next = first.optLong("cursor", cursor + 300_000L)
                cursor = if (next > cursor) next else cursor + 300_000L
            }
            val images = fetch(27, 0, 1)
            val imagePages = images.optInt("pageTotal", 1).coerceAtLeast(1)
            check(imagePages <= 100)
            for (p in 2..imagePages) fetch(27, 0, p)
            return parse(archive.id, durationMs, rows)
        }
    }
}
