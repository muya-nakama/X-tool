package jp.muya.xsaver

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class MultiVideoTest {
    private val url = "https://x.com/test/status/100"
    private fun items(vararg ids: String) = MediaFormats.candidates(url, JSONObject()
        .put("extractor_key", "Twitter").put("entries", JSONArray().apply {
            for (id in ids) put(JSONObject().put("id", id).put("title", "Same")
                .put("format_id", "720").put("height", 720).put("vcodec", "avc1").put("acodec", "aac")
                .put("url", "https://video.twimg.com/$id.mp4"))
        }))

    @Test fun selectionFollowsVideoNotOrderOrFormat() {
        val key = items("one", "two")[1].first.identity
        val chosen = MediaFormats.selected(items("two", "one"), key)
        assertEquals("two", chosen.second.getString("id"))
        assertFalse(chosen.second.has("entries"))
        assertTrue(runCatching { MediaFormats.selected(items("one"), key) }.isFailure)
    }

    @Test fun folderListsOnlyChildrenWithoutFetchingMedia() {
        val calls = mutableListOf<String>()
        val folder = runCatching {
            GofileCenter.resolve("https://twimgfile.com/abc123", read = { link ->
                calls.add(link)
                when (calls.size) {
                    1 -> "<script src='/assets/app-test.js'></script>"
                    2 -> """const origin="https://api.fun800.click";const list="/app-api/flow/land-page/list_by_links_page";"""
                    3 -> """{"code":0,"data":{"rules":{"status":0},"info":{"netDiskInfo":{"isFolder":true}}}}"""
                    else -> """{"code":0,"data":{"list":[{"externalLinks":"one123"},{"externalLinks":"two123"},{"externalLinks":"https://bad.test/"},{"isFolder":true,"externalLinks":"nested"}]}}"""
                }
            })
        }.exceptionOrNull() as GofileCenter.Folder
        assertEquals(listOf("https://twimgfile.com/one123", "https://twimgfile.com/two123"), folder.items.map { it.url })
        assertEquals(4, calls.size)
    }
}
