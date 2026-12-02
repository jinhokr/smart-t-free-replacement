package com.ucom.smartlink.user.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Binary TCP framing (`EzCar10\0` 16B header + body + 2B XOR16 checksum) for User mode.
 * User sends plaintext JSON (`FLAG_AES == 0`) while supporting defensive AES decode on RX.
 */
object EzCar10Wire {
    val MAGIC: ByteArray = "EzCar10\u0000".toByteArray(StandardCharsets.US_ASCII)
    const val HEADER_SIZE = 16
    private const val AES_KEY = "iEzCarsmartTfree"

    const val FLAG_JSON = 0x00010000
    const val FLAG_BINARY = 0x00020000
    const val FLAG_AES = 0x00100000
    const val FLAG_REQ = 0x20000000
    const val FLAG_SERVER_OR_AUTH = 0x40000000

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
        encryptAes: Boolean = false
    ): ByteArray {
        var effectiveFlags = flags or FLAG_JSON
        var jsonBytes = jsonText.toByteArray(StandardCharsets.UTF_8)
        if (encryptAes) {
            effectiveFlags = effectiveFlags or FLAG_AES
            jsonBytes = encryptAesEcbBase64(jsonBytes)
        }
        val bodyBuf = ByteBuffer.allocate(4 + jsonBytes.size).order(ByteOrder.BIG_ENDIAN)
        bodyBuf.putInt(jsonBytes.size)
        bodyBuf.put(jsonBytes)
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
        val isKeepAlive: Boolean
    )

    fun unpackPayload(flags: Int, payload: ByteArray): DecodedPacket {
        if (isKeepAlive(flags, payload.size)) {
            return DecodedPacket(flags = flags, jsonText = null, isKeepAlive = true)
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
        val buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)
        var jsonText: String? = null
        if (hasJson && buf.remaining() >= 4) {
            val jsonLen = buf.int
            require(jsonLen in 0..buf.remaining()) { "Invalid jsonLen=$jsonLen remaining=${buf.remaining()}" }
            val rawJson = ByteArray(jsonLen)
            buf.get(rawJson)
            val plain = if (isAes && rawJson.isNotEmpty()) decryptAesEcbBase64(rawJson) else rawJson
            jsonText = plain.toString(StandardCharsets.UTF_8)
        }
        return DecodedPacket(flags = flags, jsonText = jsonText, isKeepAlive = false)
    }

    private fun encryptAesEcbBase64(plainBytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec)
        val encrypted = cipher.doFinal(plainBytes)
        return encodeBase64(encrypted).toByteArray(StandardCharsets.UTF_8)
    }

    private fun decryptAesEcbBase64(encodedBytes: ByteArray): ByteArray {
        val raw = decodeBase64(encodedBytes.toString(StandardCharsets.UTF_8))
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec)
        return cipher.doFinal(raw)
    }

    private fun encodeBase64(input: ByteArray): String {
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i++].toInt() and 0xFF
            val has1 = i < input.size
            val b1 = if (has1) input[i++].toInt() and 0xFF else 0
            val has2 = i < input.size
            val b2 = if (has2) input[i++].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (has1) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (has2) BASE64_ALPHABET[triple and 0x3F] else '=')
        }
        return out.toString()
    }

    private fun decodeBase64(text: String): ByteArray {
        val clean = text.trim()
        if (clean.isEmpty()) return ByteArray(0)
        val out = ArrayList<Byte>((clean.length * 3) / 4)
        var buffer = 0
        var bits = 0
        for (ch in clean) {
            if (ch == '=') break
            if (ch.isWhitespace()) continue
            val val6 = if (ch.code < 256) BASE64_INV[ch.code] else -1
            if (val6 < 0) continue
            buffer = (buffer shl 6) or val6
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.add(((buffer ushr bits) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }
}
