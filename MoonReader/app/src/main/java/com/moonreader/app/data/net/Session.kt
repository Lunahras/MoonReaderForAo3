package com.moonreader.app.data.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM encryption with a key that lives in the Android Keystore
 * (hardware-backed where available, never exportable).
 */
class KeystoreCrypto(private val alias: String) {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(s: String): String {
        val bytes = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return String(c.doFinal(bytes.copyOfRange(12, bytes.size)))
    }
}

@Serializable
data class StoredCookie(
    val name: String, val value: String, val domain: String, val path: String,
    val expiresAt: Long, val secure: Boolean, val httpOnly: Boolean, val hostOnly: Boolean,
)

/**
 * Holds the login session. The PASSWORD IS NEVER STORED – only AO3's session cookies,
 * encrypted with a Keystore key, plus the (non-secret) username.
 */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val crypto = KeystoreCrypto("moonreader_session_key")
    private val json = Json { ignoreUnknownKeys = true }
    private val _username = MutableStateFlow(prefs.getString("username", null))
    val username: StateFlow<String?> = _username

    fun loadCookies(): List<StoredCookie> {
        val enc = prefs.getString("cookies", null) ?: return emptyList()
        return try {
            json.decodeFromString(crypto.decrypt(enc))
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveCookies(list: List<StoredCookie>) {
        try {
            prefs.edit().putString("cookies", crypto.encrypt(json.encodeToString(list))).apply()
        } catch (_: Exception) {
        }
    }

    fun setUsername(name: String?) {
        prefs.edit().putString("username", name).apply()
        _username.value = name
    }
}

class PersistentCookieJar(private val store: SessionStore) : CookieJar {
    private val cookies = LinkedHashMap<String, Cookie>()

    init {
        store.loadCookies().forEach { sc ->
            runCatching {
                val b = Cookie.Builder().name(sc.name).value(sc.value).path(sc.path).expiresAt(sc.expiresAt)
                if (sc.hostOnly) b.hostOnlyDomain(sc.domain) else b.domain(sc.domain)
                if (sc.secure) b.secure()
                if (sc.httpOnly) b.httpOnly()
                val c = b.build()
                cookies[key(c)] = c
            }
        }
    }

    private fun key(c: Cookie) = "${c.name}|${c.domain}|${c.path}"

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.forEach { this.cookies[key(it)] = it }
        persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val removed = cookies.values.removeAll { it.expiresAt < now }
        if (removed) persist()
        return cookies.values.filter { it.matches(url) }
    }

    @Synchronized
    fun clear() {
        cookies.clear()
        persist()
    }

    private fun persist() {
        store.saveCookies(cookies.values.map {
            StoredCookie(it.name, it.value, it.domain, it.path, it.expiresAt, it.secure, it.httpOnly, it.hostOnly)
        })
    }
}
