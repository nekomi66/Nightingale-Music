package io.github.nekomi66.nightingale.desktop

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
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
 * Pure JVM Netease Cloud Music WEAPI / EAPI crypto (zero Android dependencies).
 */
object DesktopNeteaseCrypto {
    private const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val IV = "0102030405060708"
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

    fun randomHex(bytes: Int): String {
        val buf = ByteArray(bytes).also(secureRandom::nextBytes)
        return buf.joinToString("") { "%02x".format(it) }
    }
}
