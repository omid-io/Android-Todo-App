package com.example.util

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject

data class SyncSharePayload(
    val serverUrl: String,
    val apiToken: String
)

object SyncShareCodec {

    const val DEEP_LINK_PREFIX = "mytasks://sync?d="

    fun encode(serverUrl: String, apiToken: String): String {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanToken = apiToken.trim()
        val json = JSONObject()
            .put("u", cleanUrl)
            .put("t", cleanToken)
            .toString()
        val b64 = Base64.encodeToString(
            json.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        return "$DEEP_LINK_PREFIX$b64"
    }

    fun decode(rawInput: String): SyncSharePayload? {
        val input = rawInput.trim()
        if (input.isBlank()) return null

        // 1) Deep-link format: mytasks://sync?d=<base64url>
        if (input.startsWith("mytasks://sync", ignoreCase = true)) {
            val encoded = try {
                Uri.parse(input).getQueryParameter("d")
            } catch (_: Exception) {
                input.substringAfter("d=", "").substringBefore("&")
            } ?: return null
            return decodeBase64Json(encoded)
        }

        // 2) Raw JSON format: {"u":"...","t":"..."} or {"url":"...","token":"..."}
        if (input.startsWith("{")) {
            return parseJsonPayload(input)
        }

        // 3) Bare base64url payload
        return decodeBase64Json(input)
    }

    private fun decodeBase64Json(encoded: String): SyncSharePayload? {
        if (encoded.isBlank()) return null
        return try {
            val decoded = Base64.decode(
                encoded.trim(),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            ).toString(Charsets.UTF_8)
            parseJsonPayload(decoded)
        } catch (_: Exception) {
            try {
                val decoded = Base64.decode(encoded.trim(), Base64.DEFAULT).toString(Charsets.UTF_8)
                parseJsonPayload(decoded)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun parseJsonPayload(jsonStr: String): SyncSharePayload? {
        return try {
            val obj = JSONObject(jsonStr)
            val url = (obj.optString("u").ifBlank { obj.optString("url") }).trim().trimEnd('/')
            val token = (obj.optString("t").ifBlank { obj.optString("token") }).trim()
            if (url.startsWith("http") && token.isNotBlank()) {
                SyncSharePayload(url, token)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? {
        if (content.isBlank() || sizePx <= 0) return null
        return try {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (_: Exception) {
            null
        }
    }
}
