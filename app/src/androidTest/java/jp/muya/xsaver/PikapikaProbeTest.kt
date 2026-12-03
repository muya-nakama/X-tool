package jp.muya.xsaver

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PikapikaProbeTest {
    @Test fun detectsAudioAndVideoFromGeneratedTransportStream() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "pikapika-probe-test.ts")
        try {
            instrumentation.context.assets.open("pikapika-test.ts").use { input -> file.outputStream().use { input.copyTo(it) } }
            val tracks = PikapikaProbe.tracks(file)
            assertEquals("h264", tracks.video)
            assertEquals("aac", tracks.audio)
            assertEquals(128, tracks.width)
            assertEquals(128, tracks.height)
        } finally { file.delete() }
    }
}
