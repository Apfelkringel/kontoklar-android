package de.kontoklar.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReceiptScanAndroidTest {
    @Test fun readsTheTotalFromAPicture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(900, 700, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            val paint = Paint().apply { color = Color.BLACK; textSize = 56f; isAntiAlias = true }
            listOf("Papierladen", "Datum 03.12.2026", "Heft 5,00", "Summe 34,90 EUR").forEachIndexed { i, line -> drawText(line, 60f, 120f + i * 120, paint) }
        }
        val file = File(context.cacheDir, "receipt.png").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val result = CompletableFuture<ReceiptScan>()
        scanReceipt(context, Uri.fromFile(file), { result.complete(it) }, { result.completeExceptionally(IllegalStateException(it)) })
        val scan = result.get(60, TimeUnit.SECONDS)
        assertEquals(3_490L, scan.amountCents)
    }
}
