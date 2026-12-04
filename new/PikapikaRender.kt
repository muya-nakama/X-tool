package jp.muya.xsaver

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@androidx.media3.common.util.UnstableApi
object PikapikaRender {
    fun images(archive:PikapikaArchive,timeline:PikapikaTimeline,checkCancel:()->Unit):Map<String,Bitmap> {
        val urls=(listOfNotNull(archive.thumbnail)+timeline.backgrounds.mapNotNull { it.url }).distinct()
        check(urls.size<=32) { "背景画像が多すぎるため、このアーカイブの合成には対応していません。" }
        val result=mutableMapOf<String,Bitmap>()
        try {
            for(url in urls) {
                checkCancel()
                val bytes=Pikapika.read(url,checkCancel,4*1024*1024)
                val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                check(bounds.outWidth>0 && bounds.outHeight>0) { "配信背景の画像を読み取れませんでした。" }
                var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>720)sample*=2
                val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})
                    ?: throw IllegalStateException("配信背景を読み取れませんでした。")
                check(result.values.sumOf { it.byteCount.toLong() } + bitmap.byteCount <= 48L*1024*1024) {
                    bitmap.recycle()
                    "背景画像の合計容量が大きすぎます。音声のみの保存は利用できます。"
                }
                result[url]=bitmap
            }
            check(result.isNotEmpty()) { "配信背景を取得できませんでした。音声のみの保存は利用できます。" }
            return result
        }catch(e:Exception){result.values.forEach { it.recycle() };throw e}
    }
    private fun placeholder(input:File):Boolean = MediaMetadataRetriever().use { r ->
        r.setDataSource(input.absolutePath)
        if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return@use true
        val duration=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0
        for(ms in listOf(0L,duration/2,maxOf(0,duration-1000))) {
            val b=r.getScaledFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,16,16)?:continue
            try { for(y in 0 until b.height)for(x in 0 until b.width) {
                val c=b.getPixel(x,y);if(Color.red(c)>24||Color.green(c)>24||Color.blue(c)>24)return@use false
            }}finally{b.recycle()}
        }
        true
    }
    fun render(context:Context,input:File,output:File,archive:PikapikaArchive,timeline:PikapikaTimeline,
               durationMs:Long,images:Map<String,Bitmap>,checkCancel:()->Unit,progress:(Int)->Unit) {
        val full=placeholder(input)
        val scene=PikapikaScene(archive,timeline,images,full)
        val bitmap=Bitmap.createBitmap(720,1280,Bitmap.Config.ARGB_8888)
        val overlay=object:BitmapOverlay(){
            private var last=-1L
            override fun getBitmap(presentationTimeUs:Long):Bitmap {
                val tick=presentationTimeUs/100_000
                if(tick!=last){bitmap.eraseColor(Color.TRANSPARENT);scene.draw(Canvas(bitmap),presentationTimeUs/1000);last=tick}
                return bitmap
            }
        }
        val effects=Effects(emptyList(),listOf(Presentation.createForWidthAndHeight(720,1280,Presentation.LAYOUT_SCALE_TO_FIT),OverlayEffect(listOf<androidx.media3.effect.TextureOverlay>(overlay))))
        val source=MediaItem.fromUri(input.toURI().toString())
        val video=EditedMediaItem.Builder(source).setEffects(effects).build()
        val thread=HandlerThread("pikapika-compose").apply{start()};val handler=Handler(thread.looper)
        val done=CountDownLatch(1);val error=AtomicReference<Throwable?>();var transformer:Transformer?=null
        handler.post {
            try {
                transformer=Transformer.Builder(context).setLooper(thread.looper).setVideoMimeType(MimeTypes.VIDEO_H264)
                    .addListener(object:Transformer.Listener {
                        override fun onCompleted(composition:Composition,result:ExportResult){done.countDown()}
                        override fun onError(composition:Composition,result:ExportResult,exception:ExportException){error.set(exception);done.countDown()}
                    }).build()
                // Radio archives normally contain a black video track. Preserve genuine camera footage.
                val tracks=android.media.MediaExtractor()
                val hasVideo=try{tracks.setDataSource(input.absolutePath);(0 until tracks.trackCount).any{tracks.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("video/")}}finally{tracks.release()}
                if(hasVideo) transformer!!.start(video,output.absolutePath)
                else {
                    val still=File(output.parentFile,"scene.png")
                    bitmap.eraseColor(Color.TRANSPARENT);scene.draw(Canvas(bitmap),0)
                    still.outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
                    val image=MediaItem.Builder().setUri(still.toURI().toString()).setImageDurationMs(durationMs).build()
                    val visual=EditedMediaItem.Builder(image).setFrameRate(10).setEffects(effects).build()
                    val audio=EditedMediaItem.Builder(source).setRemoveVideo(true).build()
                    transformer!!.start(Composition.Builder(EditedMediaItemSequence.Builder(visual).build(),EditedMediaItemSequence.Builder(audio).build()).build(),output.absolutePath)
                }
            }catch(e:Throwable){error.set(e);done.countDown()}
        }
        try {
            while(!done.await(250,TimeUnit.MILLISECONDS)) {
                checkCancel()
                handler.post { val holder=ProgressHolder();if(transformer?.getProgress(holder)==Transformer.PROGRESS_STATE_AVAILABLE)progress(holder.progress) }
            }
            checkCancel()
            error.get()?.let { throw IllegalStateException("コメント・背景付き動画の作成に失敗しました。音声のみの保存は利用できます。",it) }
            check(output.isFile && output.length()>0) { "コメント付き動画を作成できませんでした。" }
        }finally {
            val stopped=CountDownLatch(1)
            handler.post { try{transformer?.cancel()}finally{stopped.countDown()} }
            stopped.await(5,TimeUnit.SECONDS);thread.quitSafely();thread.join(5000)
            if(!thread.isAlive)bitmap.recycle()
        }
    }
}
