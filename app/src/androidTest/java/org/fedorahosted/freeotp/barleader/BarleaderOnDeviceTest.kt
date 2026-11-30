package org.fedorahosted.freeotp.barleader

import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.kamilkrzywanski.barleader.BarcodeReader
import io.github.kamilkrzywanski.barleader.QrCode
import io.github.kamilkrzywanski.barleader.QrOptions
import io.github.kamilkrzywanski.barleader.ReadOptions
import io.github.kamilkrzywanski.barleader.Symbology
import io.github.kamilkrzywanski.barleader.decode.TextDecoder
import org.fedorahosted.freeotp.ui.dialogs.encodeQrImageBitmap
import org.fedorahosted.freeotp.util.renderQrCode
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.charset.Charset

/** Verifies Barleader on the device's own ART and ICU, not on a desktop JVM. */
@RunWith(AndroidJUnit4::class)
class BarleaderOnDeviceTest {
    private val tag = "BarleaderOnDevice"
    private val uri = "otpauth://totp/Example:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Example"
    private val quickQr = ReadOptions.quick().symbologies(Symbology.QR_CODE)

    @Test
    fun charsetsOnThisDevice() {
        val names = listOf("IBM437", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5", "ISO-8859-6",
            "ISO-8859-7", "ISO-8859-8", "ISO-8859-9", "ISO-8859-11", "ISO-8859-13", "ISO-8859-15", "ISO-8859-16",
            "Shift_JIS", "windows-1250", "windows-1251", "windows-1252", "windows-1256", "Big5", "GB2312", "GBK",
            "GB18030", "EUC-KR", "UTF-32BE", "UTF-32LE")
        val missing = names.filter { !runCatching { Charset.isSupported(it) }.getOrDefault(false) }
        Log.i(tag, "API ${Build.VERSION.SDK_INT}: charsets missing on this device: $missing")
        // The class initialiser must survive whatever is missing, and every ECI must decode.
        val sample = "Zażółć ABC 123".toByteArray(Charsets.ISO_8859_1)
        for (eci in 0..35) TextDecoder.decodeOrLatin1(sample, eci)
    }

    @Test
    fun eciRoundTripForEverySupportedCharset() {
        val reader = BarcodeReader()
        val cases = listOf("ISO-8859-2" to "Zażółć gęślą jaźń", "windows-1251" to "Привет мир",
            "Shift_JIS" to "こんにちは", "UTF-8" to "otpauth ✓ ünïcødé")
        for ((name, text) in cases) {
            if (!Charset.isSupported(name)) { Log.i(tag, "skip $name"); continue }
            val qr = QrCode.encode(text, QrOptions.defaults().charset(Charset.forName(name)))
            val (y, w, h) = rasterize(qr, 6)
            val hits = reader.read(y, w, h, quickQr)
            assertThat(hits.map { it.text() }).contains(text)
        }
    }

    @Test
    fun sharedQrBitmapReadsBack() {
        val bitmap = encodeQrImageBitmap(uri, 512).asAndroidBitmap()
        val y = luminance(bitmap)
        val hits = BarcodeReader().read(y, bitmap.width, bitmap.height, quickQr)
        assertThat(hits.map { it.text() }).containsExactly(uri)
    }

    @Test
    fun paddedCameraLikeFrame() {
        val w = 640; val h = 480; val stride = 704
        val mask = renderQrCode(uri, 300, 300)
        val y = ByteArray(stride * h) { 0x80.toByte() }
        for (r in 0 until 300) for (c in 0 until 300) y[(r + 90) * stride + c + 170] = if (mask[r * 300 + c]) 20 else 230.toByte()
        val hits = BarcodeReader().read(y, 0, stride, w, h, quickQr)
        assertThat(hits.map { it.text() }).containsExactly(uri)
    }

    @Test
    fun realPhotosMatchDesktopJvm() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val reader = BarcodeReader()
        var same = 0; var total = 0; var reads = 0; var nanos = 0L
        val diffs = mutableListOf<String>()
        assets.open("barleader-frames/manifest.txt").bufferedReader().readLines().filter { it.isNotBlank() }.forEach { line ->
            val (name, ws, hs, exp) = line.split(' ')
            val y = assets.open("barleader-frames/$name").readBytes()
            val t = System.nanoTime()
            // Attempt budget only: the same hits on every machine, however slow the emulator.
            val text = reader.read(y, ws.toInt(), hs.toInt(), quickQr.timeBudgetMillis(Long.MAX_VALUE)).firstOrNull()?.text()
            nanos += System.nanoTime() - t
            val expected = if (exp == "-") null else String(Base64.decode(exp, Base64.DEFAULT), Charsets.UTF_8)
            total++; if (text != null) reads++
            if (text == expected) same++ else diffs += "$name device=$text jvm=$expected"
        }
        Log.i(tag, "API ${Build.VERSION.SDK_INT}: photos=$total read=$reads sameAsJvm=$same avgMs=${nanos / 1e6 / total} diffs=$diffs")
        assertThat(diffs).isEmpty()
    }

    private fun rasterize(qr: QrCode, module: Int): Triple<ByteArray, Int, Int> {
        val side = (qr.size() + 8) * module
        val y = ByteArray(side * side) { 0xFF.toByte() }
        for (my in 0 until qr.size()) for (mx in 0 until qr.size()) if (qr.isDark(mx, my))
            for (py in 0 until module) for (px in 0 until module) y[((my + 4) * module + py) * side + (mx + 4) * module + px] = 0
        return Triple(y, side, side)
    }

    private fun luminance(bitmap: Bitmap): ByteArray {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return ByteArray(px.size) { i -> val c = px[i]; ((((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8).toByte() }
    }
}
