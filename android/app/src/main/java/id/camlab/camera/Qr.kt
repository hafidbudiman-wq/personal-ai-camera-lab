package id.camlab.camera

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

object Qr {
    fun read(argb: IntArray, w: Int, h: Int): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, argb))), mapOf(DecodeHintType.TRY_HARDER to true)).text
    } catch (e: ReaderException) { null }
}
