package com.music.nightingale.data.neri

import android.annotation.SuppressLint
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ported from NeriPlayer (GPL-3.0): Netease Cloud Music WEAPI / EAPI / LinuxAPI crypto
 * and overseas search response cipher.
 */
object NeteaseCrypto {
    private const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val IV = "0102030405060708"
    private const val LINUX_KEY = "rFgB&h#%2?^eDg:Q"
    private const val EAPI_KEY = "e82ckenh8dichen8"
    private const val EAPI_FORMAT = "%s-36cd479b6b5-%s-36cd479b6b5-%s"
    private const val EAPI_SALT = "nobody%suse%smd5forencrypt"
    private const val PUBLIC_KEY_PEM = """
        -----BEGIN PUBLIC KEY-----
        MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFb
        t7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZ
        MldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB
        -----END PUBLIC KEY-----
    """

    private val secureRandom = SecureRandom()

    fun randomKey(): String = buildString(16) {
        repeat(16) { append(BASE62[secureRandom.nextInt(BASE62.length)]) }
    }

    fun toJson(value: Any?): String = when (value) {
        null -> "null"
        is Map<*, *> -> JSONObject(value.entries.associate { (k, v) -> k.toString() to wrapJson(v) }).toString()
        is Collection<*> -> JSONArray(value.map(::wrapJson)).toString()
        else -> value.toString()
    }

    private fun wrapJson(value: Any?): Any? = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject(value.entries.associate { (k, v) -> k.toString() to wrapJson(v) })
        is Collection<*> -> JSONArray(value.map(::wrapJson))
        is Array<*> -> JSONArray(value.map(::wrapJson))
        else -> value
    }

    @SuppressLint("GetInstance")
    private fun aesEncrypt(text: String, key: String, ivStr: String, mode: String, format: String): String {
        val secretKey = SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "AES")
        val cipher = when (mode.lowercase(Locale.ROOT)) {
            "cbc" -> Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(Cipher.ENCRYPT_MODE, secretKey, IvParameterSpec(ivStr.toByteArray(StandardCharsets.UTF_8)))
            }
            "ecb" -> Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
                init(Cipher.ENCRYPT_MODE, secretKey)
            }
            else -> throw IllegalArgumentException("Unsupported AES mode: $mode")
        }
        val encrypted = cipher.doFinal(text.toByteArray(StandardCharsets.UTF_8))
        return when (format.lowercase(Locale.ROOT)) {
            "base64" -> Base64.getEncoder().encodeToString(encrypted)
            "hex" -> encrypted.joinToString("") { "%02x".format(it) }
            else -> throw IllegalArgumentException("Unsupported format: $format")
        }
    }

    private fun rsaEncrypt(text: String): String {
        val cleanedKey = PUBLIC_KEY_PEM
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\s".toRegex(), "")
        val keyBytes = Base64.getDecoder().decode(cleanedKey)
        val pubKey = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(keyBytes)) as RSAPublicKey

        val message = BigInteger(1, text.toByteArray(StandardCharsets.UTF_8))
        val result = message.modPow(pubKey.publicExponent, pubKey.modulus)

        val keySize = (pubKey.modulus.bitLength() + 7) / 8
        var bytes = result.toByteArray()
        if (bytes.size > keySize) {
            bytes = bytes.copyOfRange(bytes.size - keySize, bytes.size)
        } else if (bytes.size < keySize) {
            val padded = ByteArray(keySize)
            System.arraycopy(bytes, 0, padded, keySize - bytes.size, bytes.size)
            bytes = padded
        }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun md5Hex(data: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(data.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun weApiEncrypt(payload: Map<String, Any>): Map<String, String> {
        val json = toJson(payload)
        val secretKey = randomKey()
        val enc1 = aesEncrypt(json, PRESET_KEY, IV, "cbc", "base64")
        val params = aesEncrypt(enc1, secretKey, IV, "cbc", "base64")
        val encSecKey = rsaEncrypt(secretKey.reversed())
        return mapOf("params" to params, "encSecKey" to encSecKey)
    }

    fun eApiEncrypt(url: String, payload: Map<String, Any>): Map<String, String> {
        val data = toJson(payload)
        val apiPath = url.replace("/eapi", "/api")
        val message = String.format(
            Locale.ROOT,
            EAPI_FORMAT,
            apiPath,
            data,
            md5Hex(String.format(Locale.ROOT, EAPI_SALT, apiPath, data)),
        )
        val cipher = aesEncrypt(message, EAPI_KEY, "", "ecb", "hex").uppercase(Locale.ROOT)
        return mapOf("params" to cipher)
    }

    fun generateWnmcId(): String {
        val letters = CharArray(6) { ('a'.code + secureRandom.nextInt(26)).toChar() }
        return "${letters.concatToString()}.${System.currentTimeMillis()}.01.0"
    }

    fun randomHex(bytes: Int): String {
        val buf = ByteArray(bytes).also(secureRandom::nextBytes)
        return buf.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Overseas Netease search payload decoder (double inverse AES S-Box), ported from NeriPlayer.
 */
object NeteaseAbroadCipher {
    private const val SEARCH_KEY = "fuck~#\$%^&*(458"
    private const val BLOCK_SIZE = 64
    private const val LENGTH_PREFIX_BYTES = 4

    private val INVERSE_SBOX = intArrayOf(
        0x52, 0x09, 0x6a, 0xd5, 0x30, 0x36, 0xa5, 0x38, 0xbf, 0x40, 0xa3, 0x9e, 0x81, 0xf3, 0xd7, 0xfb,
        0x7c, 0xe3, 0x39, 0x82, 0x9b, 0x2f, 0xff, 0x87, 0x34, 0x8e, 0x43, 0x44, 0xc4, 0xde, 0xe9, 0xcb,
        0x54, 0x7b, 0x94, 0x32, 0xa6, 0xc2, 0x23, 0x3d, 0xee, 0x4c, 0x95, 0x0b, 0x42, 0xfa, 0xc3, 0x4e,
        0x08, 0x2e, 0xa1, 0x66, 0x28, 0xd9, 0x24, 0xb2, 0x76, 0x5b, 0xa2, 0x49, 0x6d, 0x8b, 0xd1, 0x25,
        0x72, 0xf8, 0xf6, 0x64, 0x86, 0x68, 0x98, 0x16, 0xd4, 0xa4, 0x5c, 0xcc, 0x5d, 0x65, 0xb6, 0x92,
        0x6c, 0x70, 0x48, 0x50, 0xfd, 0xed, 0xb9, 0xda, 0x5e, 0x15, 0x46, 0x57, 0xa7, 0x8d, 0x9d, 0x84,
        0x90, 0xd8, 0xab, 0x00, 0x8c, 0xbc, 0xd3, 0x0a, 0xf7, 0xe4, 0x58, 0x05, 0xb8, 0xb3, 0x45, 0x06,
        0xd0, 0x2c, 0x1e, 0x8f, 0xca, 0x3f, 0x0f, 0x02, 0xc1, 0xaf, 0xbd, 0x03, 0x01, 0x13, 0x8a, 0x6b,
        0x3a, 0x91, 0x11, 0x41, 0x4f, 0x67, 0xdc, 0xea, 0x97, 0xf2, 0xcf, 0xce, 0xf0, 0xb4, 0xe6, 0x73,
        0x96, 0xac, 0x74, 0x22, 0xe7, 0xad, 0x35, 0x85, 0xe2, 0xf9, 0x37, 0xe8, 0x1c, 0x75, 0xdf, 0x6e,
        0x47, 0xf1, 0x1a, 0x71, 0x1d, 0x29, 0xc5, 0x89, 0x6f, 0xb7, 0x62, 0x0e, 0xaa, 0x18, 0xbe, 0x1b,
        0xfc, 0x56, 0x3e, 0x4b, 0xc6, 0xd2, 0x79, 0x20, 0x9a, 0xdb, 0xc0, 0xfe, 0x78, 0xcd, 0x5a, 0xf4,
        0x1f, 0xdd, 0xa8, 0x33, 0x88, 0x07, 0xc7, 0x31, 0xb1, 0x12, 0x10, 0x59, 0x27, 0x80, 0xec, 0x5f,
        0x60, 0x51, 0x7f, 0xa9, 0x19, 0xb5, 0x4a, 0x0d, 0x2d, 0xe5, 0x7a, 0x9f, 0x93, 0xc9, 0x9c, 0xef,
        0xa0, 0xe0, 0x3b, 0x4d, 0xae, 0x2a, 0xf5, 0xb0, 0xc8, 0xeb, 0xbb, 0x3c, 0x83, 0x53, 0x99, 0x61,
        0x17, 0x2b, 0x04, 0x7e, 0xba, 0x77, 0xd6, 0x26, 0xe1, 0x69, 0x14, 0x63, 0x55, 0x21, 0x0c, 0x7d,
    )

    @Throws(IOException::class)
    fun decryptSearchResult(cipherHex: String): String {
        val cipher = decodeHex(cipherHex)
        if (cipher.isEmpty() || cipher.size % BLOCK_SIZE != 0) {
            throw IOException("NetEase abroad payload size ${cipher.size} is not a multiple of $BLOCK_SIZE")
        }
        val keyBytes = SEARCH_KEY.toByteArray(StandardCharsets.UTF_8)
        val expandedKey = IntArray(BLOCK_SIZE) { i -> keyBytes[i % keyBytes.size].toInt() and 0xff }
        val plain = ByteArray(cipher.size)
        var chain = expandedKey
        for (offset in cipher.indices step BLOCK_SIZE) {
            val block = IntArray(BLOCK_SIZE) { i -> cipher[offset + i].toInt() and 0xff }
            for (i in 0 until BLOCK_SIZE) {
                val substituted = INVERSE_SBOX[INVERSE_SBOX[block[i]]]
                val unchained = ((substituted xor chain[i]) - chain[i]) and 0xff
                plain[offset + i] = (unchained xor expandedKey[i]).toByte()
            }
            chain = block
        }
        val declaredLength = ByteBuffer.wrap(plain, plain.size - LENGTH_PREFIX_BYTES, LENGTH_PREFIX_BYTES).int
        if (declaredLength < 0 || declaredLength > plain.size - LENGTH_PREFIX_BYTES) {
            throw IOException("NetEase abroad payload declares invalid length $declaredLength")
        }
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plain.copyOf(declaredLength)))
                .toString()
        } catch (error: CharacterCodingException) {
            throw IOException("NetEase abroad payload is not valid UTF-8", error)
        }
    }

    private fun decodeHex(hex: String): ByteArray {
        val text = hex.trim()
        if (text.length % 2 != 0) throw IOException("Odd hex length")
        return ByteArray(text.length / 2) { i ->
            val hi = Character.digit(text[i * 2], 16)
            val lo = Character.digit(text[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) throw IOException("Invalid hex")
            ((hi shl 4) or lo).toByte()
        }
    }
}
