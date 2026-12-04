package jp.muya.xsaver

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PikapikaTimelineTest {
    private fun row(room:String,time:Long,type:Int,content:JSONObject)=JSONObject().put("roomId",room).put("relativeTime",time).put("bizType",type).put("content",content.toString())
    @Test fun commentsAreTimedDeduplicatedAndNeverBorrowedFromAnotherRoom() {
        val a=row("123",1000,4,JSONObject().put("n","話者").put("c","こんにちは"))
        val b=row("123",2000,4,JSONObject().put("n","別の人").put("c","二つ目"))
        val foreign=row("999",500,4,JSONObject().put("n","無関係").put("c","混ぜない"))
        val t=PikapikaTimeline.parse("123",5000,listOf(b,a,a,foreign))
        assertTrue(t.visible(999).isEmpty())
        assertEquals(listOf("こんにちは"),t.visible(1000).map { it.text })
        assertEquals(listOf("こんにちは","二つ目"),t.visible(2000).map { it.text })
    }
    @Test fun backgroundChangesFollowTheReplayClock() {
        val t=PikapikaTimeline.parse("123",5000,listOf(
            row("123",1000,1,JSONObject().put("picUrl","room-background.png")),
            row("123",3000,1,JSONObject().put("picUrl",""))))
        assertNull(t.background(999));assertEquals("https://res.cdn.hongdoufm.com/room-background.png",t.background(1000));assertNull(t.background(3000))
    }
    @Test fun pagesAndWindowsAreAllRequestedWithoutPersistingChat() {
        val archive=PikapikaArchive("123","https://record.cdn.hongdoufm.com/a.m3u8","test","1",null)
        val calls=mutableListOf<String>()
        val t=PikapikaTimeline.load(archive,400_000,{},read={url->
            calls.add(url)
            val rows=org.json.JSONArray()
            if(url.contains("bizType=4") && url.contains("cursor=300000")) rows.put(row("123",310000,4,JSONObject().put("n","a").put("c","late")))
            JSONObject().put("h",JSONObject().put("code",200)).put("b",JSONObject().put("pageTotal",1).put("data",rows)).toString()
        })
        assertEquals(3,calls.size);assertEquals("late",t.comments.single().text)
    }
}
