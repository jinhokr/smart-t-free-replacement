package com.ucom.smartlink.car.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin/JVM implementation of the EasyCar `EzCar10\0` wire encryption,
 * framing, and XOR16 checksum.
 */
object EzCar10Crypto {
    val MAGIC: ByteArray = "EzCar10\u0000".toByteArray(StandardCharsets.US_ASCII)
    const val HEADER_SIZE = 16
    const val AES_KEY = "iEzCarsmartTfree"

    const val FLAG_JSON = 0x00010000
    const val FLAG_BINARY = 0x00020000
    const val FLAG_AES = 0x00100000
    const val FLAG_REQ = 0x20000000
    const val FLAG_SERVER_OR_AUTH = 0x40000000
    const val FLAG_RESP_FAIL = 0x80000000.toInt()
    const val FLAG_RESP_OK = 0xC0000000.toInt()

    private const val MAX_PAYLOAD_LEN = 4 * 1024 * 1024
    private val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()
    private val BASE64_INV = IntArray(256) { -1 }.apply {
        BASE64_ALPHABET.forEachIndexed { idx, c -> this[c.code] = idx }
    }

    private val keySpec = SecretKeySpec(AES_KEY.toByteArray(StandardCharsets.UTF_8), "AES")

    fun computeXor16Checksum(body: ByteArray): Int {
        var xorLo = 0
        var xorHi = 0
        var i = 0
        while (i + 1 < body.size) {
            xorLo = xorLo xor (body[i].toInt() and 0xFF)
            xorHi = xorHi xor (body[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < body.size) {
            xorLo = xorLo xor (body[i].toInt() and 0xFF)
        }
        return ((xorLo and 0xFF) shl 8) or (xorHi and 0xFF)
    }

    fun encryptAesEcbBase64(plainBytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec)
        val encrypted = cipher.doFinal(plainBytes)
        return encodeBase64(encrypted).toByteArray(StandardCharsets.UTF_8)
    }

    fun decryptAesEcbBase64(encodedBytes: ByteArray): ByteArray {
        val raw = decodeBase64(encodedBytes.toString(StandardCharsets.UTF_8))
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec)
        return cipher.doFinal(raw)
    }

    fun buildKeepAlive(): ByteArray {
        val buf = ByteBuffer.allocate(18).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC)
        buf.putInt(0)
        buf.putInt(2)
        buf.putShort(0)
        return buf.array()
    }

    fun isKeepAlive(flags: Int, payloadLen: Int): Boolean = flags == 0 && payloadLen == 2

    fun packFrame(
        flags: Int,
        jsonText: String,
        binaryData: ByteArray? = null,
        encryptAes: Boolean = true
    ): ByteArray {
        var effectiveFlags = flags or FLAG_JSON
        var jsonBytes = jsonText.toByteArray(StandardCharsets.UTF_8)
        var binBytes = binaryData
        if (encryptAes) {
            effectiveFlags = effectiveFlags or FLAG_AES
            jsonBytes = encryptAesEcbBase64(jsonBytes)
            if (binBytes != null) {
                binBytes = encryptAesEcbBase64(binBytes)
            }
        }
        val bodySize = 4 + jsonBytes.size + if (binBytes != null) 4 + binBytes.size else 0
        if (binBytes != null) {
            effectiveFlags = effectiveFlags or FLAG_BINARY
        }
        val bodyBuf = ByteBuffer.allocate(bodySize).order(ByteOrder.BIG_ENDIAN)
        bodyBuf.putInt(jsonBytes.size)
        bodyBuf.put(jsonBytes)
        if (binBytes != null) {
            bodyBuf.putInt(binBytes.size)
            bodyBuf.put(binBytes)
        }
        val body = bodyBuf.array()
        val checksum = computeXor16Checksum(body)
        val payloadLen = body.size + 2

        val frameBuf = ByteBuffer.allocate(HEADER_SIZE + payloadLen).order(ByteOrder.BIG_ENDIAN)
        frameBuf.put(MAGIC)
        frameBuf.putInt(effectiveFlags)
        frameBuf.putInt(payloadLen)
        frameBuf.put(body)
        frameBuf.putShort(checksum.toShort())
        return frameBuf.array()
    }

    data class DecodedPacket(
        val flags: Int,
        val jsonText: String?,
        val binaryData: ByteArray?,
        val isKeepAlive: Boolean
    )

    fun unpackPayload(flags: Int, payload: ByteArray): DecodedPacket {
        if (isKeepAlive(flags, payload.size)) {
            return DecodedPacket(flags = flags, jsonText = null, binaryData = null, isKeepAlive = true)
        }
        require(payload.size >= 2) { "Payload too short: ${payload.size}" }
        val body = payload.copyOfRange(0, payload.size - 2)
        val expectedChecksum =
            ((payload[payload.size - 2].toInt() and 0xFF) shl 8) or
                (payload[payload.size - 1].toInt() and 0xFF)
        val actualChecksum = computeXor16Checksum(body)
        if (expectedChecksum != actualChecksum) {
            throw IllegalArgumentException(
                "Checksum mismatch: expected=0x%04x actual=0x%04x".format(expectedChecksum, actualChecksum)
            )
        }
        if (payload.size > MAX_PAYLOAD_LEN) {
            throw IllegalArgumentException("Payload too large: ${payload.size}")
        }

        val isAes = (flags and FLAG_AES) != 0
        val hasJson = (flags and FLAG_JSON) != 0 || body.size >= 4
        val hasBinary = (flags and FLAG_BINARY) != 0
        val buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)

        var jsonText: String? = null
        var binData: ByteArray? = null

        if (hasJson && buf.remaining() >= 4) {
            val jsonLen = buf.int
            require(jsonLen in 0..buf.remaining()) { "Invalid jsonLen=$jsonLen remaining=${buf.remaining()}" }
            val rawJson = ByteArray(jsonLen)
            buf.get(rawJson)
            val plainJson = if (isAes && rawJson.isNotEmpty()) decryptAesEcbBase64(rawJson) else rawJson
            jsonText = plainJson.toString(StandardCharsets.UTF_8)
        }
        if (hasBinary && buf.remaining() >= 4) {
            val binLen = buf.int
            require(binLen in 0..buf.remaining()) { "Invalid binLen=$binLen remaining=${buf.remaining()}" }
            val rawBin = ByteArray(binLen)
            buf.get(rawBin)
            binData = if (isAes && rawBin.isNotEmpty()) decryptAesEcbBase64(rawBin) else rawBin
        }
        return DecodedPacket(flags = flags, jsonText = jsonText, binaryData = binData, isKeepAlive = false)
    }

    internal fun encodeBase64(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) BASE64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    internal fun decodeBase64(text: String): ByteArray {
        val clean = text.trim()
        if (clean.isEmpty()) return ByteArray(0)
        val filtered = clean.filter { !it.isWhitespace() }
        require(filtered.length % 4 == 0) { "Invalid Base64 length: ${filtered.length}" }
        val padding = when {
            filtered.endsWith("==") -> 2
            filtered.endsWith("=") -> 1
            else -> 0
        }
        val outLen = (filtered.length / 4) * 3 - padding
        val out = ByteArray(outLen)
        var outIdx = 0
        var i = 0
        while (i < filtered.length) {
            val c0 = BASE64_INV[filtered[i].code and 0xFF]
            val c1 = BASE64_INV[filtered[i + 1].code and 0xFF]
            val c2 = if (filtered[i + 2] == '=') 0 else BASE64_INV[filtered[i + 2].code and 0xFF]
            val c3 = if (filtered[i + 3] == '=') 0 else BASE64_INV[filtered[i + 3].code and 0xFF]
            require(c0 >= 0 && c1 >= 0 && c2 >= 0 && c3 >= 0) { "Invalid Base64 char" }
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
            if (outIdx < outLen) out[outIdx++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out
    }
}
