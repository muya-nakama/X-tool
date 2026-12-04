package jp.muya.xsaver

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PikapikaTest {
    private val page = "https://pikapika.live/room/1234567890123456789?l=jp-jp&fr=13"
    private fun html(status: Int = 10, price: Int = 0, source: String = "https://record.cdn.hongdoufm.com/record/test/archive.m3u8"): String {
        val json = JSONObject().put("roomIdStr", "1234567890123456789").put("uid", "1234")
            .put("status", status).put("goldPrice", price).put("title", "Sample } archive \"title\"")
            .put("videoUrl", source).put("pushFlow", "never-use-this-push-url")
        return "<script>window.initRoomData = $json; window.other = {};</script>"
    }
    @Test fun readsOnlyArchiveMetadataAndPreservesLargeId() {
        val archive = Pikapika.parse(page, html())
        assertEquals("1234567890123456789", archive.id)
        assertEquals("1234", archive.uploader)
        assertTrue(archive.title.contains('}'))
        assertEquals("ピカピカ", MediaLink.folder(page))
        assertFalse(Pikapika.supports("https://pikapika.live.evil.test/room/1234"))
        assertEquals("1234", Pikapika.roomId("https://pikapika.live/index/room/1234"))
    }
    @Test(expected = IllegalStateException::class) fun rejectsLiveRooms() { Pikapika.parse(page, html(status = 4)) }
    @Test(expected = IllegalStateException::class) fun rejectsPaidRooms() { Pikapika.parse(page, html(price = 100)) }
    @Test(expected = IllegalArgumentException::class) fun rejectsUnexpectedMediaHost() { Pikapika.parse(page, html(source = "https://hongdoufm.com.evil.test/test.m3u8")) }
    @Test fun finishedManifestProvidesLengthAndFirstSegment() {
        val archive = Pikapika.parse(page, html())
        val result = Pikapika.archiveManifest(archive.url, "#EXTM3U\n#EXTINF:5.5,\n1.ts\n#EXTINF:3.2,\n2.ts\n#EXT-X-ENDLIST\n")
        assertEquals(8.7, result.first, 0.001)
        assertEquals("https://record.cdn.hongdoufm.com/record/test/1.ts", result.second)
    }
    @Test(expected = IllegalStateException::class) fun rejectsUnfinishedManifest() {
        Pikapika.archiveManifest(Pikapika.parse(page, html()).url, "#EXTM3U\n#EXTINF:5,\n1.ts\n")
    }
    @Test fun realTrackKindsControlAudioAndVideoChoices() {
        val archive = Pikapika.parse(page, html())
        fun raw() = JSONObject("""{"format_id":"hls","url":"https://record.cdn.hongdoufm.com/record/test/archive.m3u8","ext":"mp4","protocol":"m3u8_native"}""")
        val both = MediaFormats.parse(page, archive.annotate(raw(), 8.7, PikapikaTracks("h264", "aac", 320, 240)))
        assertTrue(both.choices.any { !it.audio })
        assertTrue(both.choices.any { it.audio })
        assertEquals("1234", both.uploader)
        assertNotNull(both.preview)
        val audio = MediaFormats.parse(page, archive.annotate(raw(), 8.7, PikapikaTracks(null, "aac")))
        assertTrue(audio.choices.any { it.audio })
        assertTrue(audio.choices.any { !it.audio && it.label.contains("コメント") })
        assertNull(audio.preview?.video)
        assertNotNull(audio.audioPreview)
        assertEquals(DownloadIdentity.media(archive.annotate(raw(), 8.7, PikapikaTracks(null, "aac")), page),
            DownloadIdentity.media(archive.annotate(raw().put("url", "https://record.cdn.hongdoufm.com/new.m3u8"), 8.7, PikapikaTracks(null, "aac")), page))
    }
}
