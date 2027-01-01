package moe.kirikira.tsuzuru.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import moe.kirikira.tsuzuru.core.ImageHost
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

object Prefs {
    lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    private class P<T>(val def: T, val get: SharedPreferences.(String, T) -> T, val put: SharedPreferences.Editor.(String, T) -> Unit) : ReadWriteProperty<Any?, T> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.get(property.name, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = sp.edit().apply { put(property.name, value) }.apply()
    }

    private fun int(d: Int) = P(d, { k, v -> getInt(k, v) }, { k, v -> putInt(k, v) })
    private fun bool(d: Boolean) = P(d, { k, v -> getBoolean(k, v) }, { k, v -> putBoolean(k, v) })
    private fun str(d: String) = P(d, { k, v -> getString(k, v)!! }, { k, v -> putString(k, v) })

    /** 0 follows the system, 1 light, 2 dark. */
    var theme by int(0)
    var fontSize by int(15)
    var lineHeight by int(185)
    var typewriter by bool(false)
    var pairs by bool(true)
    var breathing by bool(true)
    var readFirst by bool(false)
    var lock by bool(false)
    var shrink by bool(true)
    var wifiOnly by bool(false)

    /** The article on screen, to come back to next time; empty when the list was. */
    var last by str("")

    /** The list of articles beside the open one, where there is room for both. */
    var sidebar by bool(true)

    /** One per line, `name=text`; `{|}` is where the caret ends up. */
    var snippets by str("日期={yyyy-MM-dd}\n时间={HH:mm}\n「」=「{|}」\n折叠=<details>\\n<summary>{|}</summary>\\n\\n\\n\\n</details>")

    /** 0 = none, 1 = S3 compatible, 2 = S.EE, 3 = SM.MS. */
    var host by int(0)
    var s3Endpoint by str("")
    var s3Region by str("auto")
    var s3Bucket by str("")
    var s3Public by str("")
    var s3Path by str(ImageHost.DEFAULT_PATH)

    fun imageHost(): ImageHost? = when (host) {
        1 -> ImageHost.S3(s3Endpoint, s3Region, s3Bucket, Secrets["s3Key"], Secrets["s3Secret"], s3Public, s3Path)
            .takeIf { it.endpoint.startsWith("https://") && it.bucket.isNotBlank() && it.accessKey.isNotBlank() && it.secretKey.isNotBlank() && it.publicBase.startsWith("http") }
        2 -> ImageHost.Smms(Secrets["see"]).takeIf { it.token.isNotBlank() }
        3 -> ImageHost.Smms(Secrets["smms"], ImageHost.SMMS).takeIf { it.token.isNotBlank() }
        else -> null
    }
}

/** Keys for image hosts, sealed with a key that never leaves this phone's keystore. */
object Secrets {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("secrets", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("secrets", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
            generateKey()
        }
    }

    operator fun get(name: String): String {
        val raw = sp.getString(name, null) ?: return ""
        return try {
            val b = Base64.decode(raw, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12))
        } catch (_: Exception) {
            ""
        }
    }

    operator fun set(name: String, value: String) {
        if (value.isEmpty()) {
            sp.edit().remove(name).apply()
            return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        sp.edit().putString(name, Base64.encodeToString(c.iv + c.doFinal(value.toByteArray()), Base64.NO_WRAP)).apply()
    }
}
