package jp.muya.xsaver

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

object PikapikaProbe {
    fun tracks(file: File): PikapikaTracks {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(file.absolutePath)
            var video: String? = null; var audio: String? = null; var width = 0; var height = 0
            for (i in 0 until reader.trackCount) {
                val track = reader.getTrackFormat(i)
                val mime = track.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    video = when (mime) { "video/avc" -> "h264"; "video/hevc" -> "hevc"; else -> mime.substringAfter('/') }
                    if (track.containsKey(MediaFormat.KEY_WIDTH)) width = track.getInteger(MediaFormat.KEY_WIDTH)
                    if (track.containsKey(MediaFormat.KEY_HEIGHT)) height = track.getInteger(MediaFormat.KEY_HEIGHT)
                }
                if (mime.startsWith("audio/")) audio = when (mime) { "audio/mp4a-latm" -> "aac"; else -> mime.substringAfter('/') }
            }
            check(audio != null) { "ピカピカの音声形式を確認できませんでした。" }
            return PikapikaTracks(video, audio, width, height)
        } finally { reader.release() }
    }
}
