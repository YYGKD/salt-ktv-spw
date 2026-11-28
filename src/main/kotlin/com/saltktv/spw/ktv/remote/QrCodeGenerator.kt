package com.saltktv.spw.ktv.remote

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

data class QrMatrix(
    val size: Int,
    val modules: BooleanArray
) {
    fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]
}

object QrCodeGenerator {
    fun encode(text: String, preferredSize: Int = 256): QrMatrix? {
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
            val w = matrix.width
            val h = matrix.height
            val size = maxOf(w, h)
            val bits = BooleanArray(size * size)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    bits[y * size + x] = matrix.get(x, y)
                }
            }
            QrMatrix(size, bits)
        }.getOrNull()
    }
}
