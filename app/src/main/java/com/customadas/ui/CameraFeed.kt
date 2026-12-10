package com.customadas.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.customadas.camera.FrameRingBuffer
import com.customadas.util.CalibOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Pratinjau kamera dari ring buffer (I420 1280×720 → ARGB 640×360) untuk sumber tanpa pratinjau native
 * (Camera2 / ADAS Mobile). Bukan hot path: coroutine UI ±[fps], buffer & 2 bitmap dialokasikan sekali,
 * berhenti sendiri saat composable keluar dari layar.
 */
@Composable
fun CameraFeed(ring: FrameRingBuffer, modifier: Modifier = Modifier, fw: Int = 1280, fh: Int = 720, fps: Int = 12) {
    val tw = fw / 2
    val th = fh / 2
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(ring, fw, fh) {
        val buf = ByteArray(fw * fh * 3 / 2)
        val px = IntArray(tw * th)
        val bmps = arrayOf(Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888), Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888))
        var which = 0
        var last = 0L
        val period = (1000L / fps.coerceIn(1, 30))
        while (isActive) {
            val seq = ring.latestSequence()
            if (seq > 0L && seq != last) {
                val bmp = bmps[which]
                val ok = withContext(Dispatchers.Default) {
                    if (ring.copyLatest(buf) < 0) false else {
                        CalibOverlay.i420ToArgbHalf(buf, fw, fh, px)
                        bmp.setPixels(px, 0, tw, 0, 0, tw, th)
                        true
                    }
                }
                if (ok) { frame = bmp.asImageBitmap(); which = 1 - which; last = seq }
            }
            delay(period)
        }
    }
    Canvas(modifier) {
        val img = frame
        if (img != null) drawImage(img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}
