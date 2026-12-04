package jp.muya.xsaver

import android.graphics.*
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
@androidx.media3.common.util.UnstableApi
class PikapikaRenderTest {
    @Test fun exportIncludesBackgroundTimedJapaneseCommentsAndAudio() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val dir=File(instrumentation.targetContext.cacheDir,"pikapika-render-test").apply{mkdirs()}
        val source=File(dir,"source.mp4");val out=File(dir,"result.mp4")
        val background=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.rgb(180,30,40))}
        val archive=PikapikaArchive("123","https://record.cdn.hongdoufm.com/a.m3u8","配信背景テスト","456","https://res.cdn.hongdoufm.com/test.png")
        val timeline=PikapikaTimeline(listOf(PikapikaComment(800,"リスナー","日本語コメントが音声に同期する")),emptyList())
        try {
            instrumentation.context.assets.open("pikapika-compose-test.mp4").use{i->source.outputStream().use{i.copyTo(it)}}
            PikapikaRender.render(instrumentation.targetContext,source,out,archive,timeline,2000,mapOf(archive.thumbnail!! to background),{}, {})
            MediaMetadataRetriever().use { r ->
                r.setDataSource(out.absolutePath)
                assertEquals("yes",r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                assertTrue(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()>=1800)
                val before=r.getFrameAtTime(200000,MediaMetadataRetriever.OPTION_CLOSEST)!!
                val after=r.getFrameAtTime(1200000,MediaMetadataRetriever.OPTION_CLOSEST)!!
                try {
                    assertTrue(Color.red(after.getPixel(after.width/2,after.height/3))>100)
                    var changed=0
                    for(y in after.height*7/10 until after.height*95/100 step 2)for(x in 10 until after.width-10 step 2)
                        if(kotlin.math.abs(Color.red(before.getPixel(x,y))-Color.red(after.getPixel(x,y)))>35)changed++
                    assertTrue("Timed comment must become visible",changed>30)
                }finally{before.recycle();after.recycle()}
            }
        } finally {background.recycle();dir.deleteRecursively()}
    }
    @Test fun radioWithoutVideoAlsoExportsABackgroundMovie() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val dir=File(inst.targetContext.cacheDir,"pikapika-audio-compose").apply{mkdirs()}
        val input=File(dir,"audio.m4a");val output=File(dir,"visual.mp4")
        val bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLUE)}
        val archive=PikapikaArchive("123","https://record.cdn.hongdoufm.com/a.m3u8","音声配信","1","https://res.cdn.hongdoufm.com/test.png")
        try {
            inst.context.assets.open("preview-test-audio.m4a").use{i->input.outputStream().use{i.copyTo(it)}}
            PikapikaRender.render(inst.targetContext,input,output,archive,PikapikaTimeline(emptyList(),emptyList()),2000,mapOf(archive.thumbnail!! to bitmap),{}, {})
            MediaMetadataRetriever().use{r->
                r.setDataSource(output.absolutePath)
                assertEquals("yes",r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertEquals("yes",r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                assertTrue(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()>=1800)
            }
        }finally{bitmap.recycle();dir.deleteRecursively()}
    }

}
