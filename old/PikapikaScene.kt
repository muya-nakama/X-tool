package jp.muya.xsaver

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/** Local reconstruction from the actual background images and timestamped replay comments. */
class PikapikaScene(val archive: PikapikaArchive, val timeline: PikapikaTimeline,
                    val images: Map<String, Bitmap>, val fullBackground: Boolean) {
    fun draw(canvas: Canvas, timeMs: Long) {
        val w = canvas.width.toFloat(); val h = canvas.height.toFloat()
        canvas.save(); canvas.scale(w / 720f, h / 1280f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (fullBackground) {
            canvas.drawColor(Color.rgb(24, 28, 39))
            val current = timeline.background(timeMs)
            val image = images[current ?: archive.thumbnail]
            if (image != null) {
                val dest = RectF(0f, 0f, 720f, 1280f)
                val scale = maxOf(720f / image.width, 1280f / image.height)
                val rw = image.width * scale; val rh = image.height * scale
                canvas.drawBitmap(image, null, RectF((720-rw)/2, (1280-rh)/2, (720+rw)/2, (1280+rh)/2), paint)
                paint.color = 0x66000000; canvas.drawRect(dest, paint)
                val fit = minOf(680f/image.width, 650f/image.height)
                val iw = image.width*fit; val ih=image.height*fit
                canvas.drawBitmap(image, null, RectF((720-iw)/2, 360-ih/2, (720+iw)/2, 360+ih/2), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
        }
        paint.color = 0x99000000.toInt(); canvas.drawRect(0f, 0f, 720f, 135f, paint)
        text(canvas, archive.title, 24f, 20f, 672, 28f, Color.WHITE, 2)
        text(canvas, "ピカピカ  ·  ${archive.uploader}", 24f, 95f, 672, 20f, 0xffe0e0e0.toInt(), 1)
        val visible = timeline.visible(timeMs)
        paint.shader = LinearGradient(0f, 700f, 0f, 1280f, intArrayOf(Color.TRANSPARENT, 0xe6000000.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 700f, 720f, 1280f, paint); paint.shader = null
        var y = 1190f
        if (timeline.comments.isEmpty()) {
            text(canvas, "元サイトから過去コメントが返りませんでした", 24f, 1120f, 672, 23f, 0xffdddddd.toInt(), 2)
        } else for (comment in visible.asReversed()) {
            val value = "${comment.author}：${comment.text}"
            val layout = layout(value, 672, 26f, Color.WHITE, 3)
            y -= layout.height + 16
            if (y < 710) break
            canvas.save();canvas.translate(24f,y);layout.draw(canvas);canvas.restore()
        }
        text(canvas, "%02d:%02d".format(timeMs/60000, timeMs/1000%60),24f,1234f,672,20f,Color.LTGRAY,1)
        canvas.restore()
    }
    private fun layout(value:String,width:Int,size:Float,color:Int,lines:Int):StaticLayout {
        val p=TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize=size; this.color=color; setShadowLayer(3f,0f,1f,Color.BLACK) }
        return StaticLayout.Builder.obtain(value,0,value.length,p,width).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setMaxLines(lines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
    }
    private fun text(c:Canvas,value:String,x:Float,y:Float,width:Int,size:Float,color:Int,lines:Int) {
        c.save();c.translate(x,y);layout(value,width,size,color,lines).draw(c);c.restore()
    }
}
