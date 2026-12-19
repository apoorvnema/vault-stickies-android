package app.vaultstickies.sync

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The sync settings, as the Settings screen edits them. Passwords are not in
 * here: they live in [Secrets], encrypted with a key kept in Android Keystore.
 */
data class CloudSettings(
    val enabled: Boolean = false,
    /** "webdav", "s3" or "peer" (a paired computer on the same network). */
    val backend: String = "webdav",
    val webdavUrl: String = "",
    val webdavUser: String = "",
    /** Folder on the server holding the vault (Remotely Sync's base dir); empty = the vault's name. */
    val remoteDir: String = "",
    val s3Endpoint: String = "",
    val s3Region: String = "",
    val s3Bucket: String = "",
    val s3KeyId: String = "",
    val s3PathStyle: Boolean = false,
    /** The notes folder inside the vault; empty = guessed from the picked folder. */
    val vaultPath: String = "",
    /** Names conflict copies; empty = the phone's model. */
    val device: String = "",
    /** The paired computer: its addresses (`host:port`, the last one that worked first). */
    val peerAddrs: List<String> = emptyList(),
    val peerFingerprint: String = "",
    val peerName: String = "",
    /** The computer's id: its mDNS instance name, to find it again on the network. */
    val peerId: String = "",
    /** With a server backend: also sync straight with the paired computer when it's on the same Wi-Fi. */
    val peerNearby: Boolean = false,
    /** The plugin's encryption method: "rclone-base64" (Remotely Save's default) or "openssl-base64" (Remotely Sync); empty = openssl. */
    val e2eMethod: String = "",
) {
    val paired: Boolean get() = peerFingerprint.isNotEmpty() && peerAddrs.isNotEmpty()

    /** The computer when it's nearby, the server when away. */
    val dual: Boolean get() = enabled && backend != "peer" && peerNearby && paired

    /** Syncs with the paired computer, alone or with a server. */
    val usesPeer: Boolean get() = enabled && (backend == "peer" || dual)

    companion object {
        private const val PREFS = "cloud"

        fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun load(c: Context): CloudSettings = prefs(c).let { p ->
            CloudSettings(
                enabled = p.getBoolean("enabled", false),
                backend = p.getString("backend", "webdav") ?: "webdav",
                webdavUrl = p.getString("webdav_url", "").orEmpty(),
                webdavUser = p.getString("webdav_user", "").orEmpty(),
                remoteDir = p.getString("remote_dir", "").orEmpty(),
                s3Endpoint = p.getString("s3_endpoint", "").orEmpty(),
                s3Region = p.getString("s3_region", "").orEmpty(),
                s3Bucket = p.getString("s3_bucket", "").orEmpty(),
                s3KeyId = p.getString("s3_key_id", "").orEmpty(),
                s3PathStyle = p.getBoolean("s3_path_style", false),
                vaultPath = p.getString("vault_path", "").orEmpty(),
                device = p.getString("device", "").orEmpty(),
                peerAddrs = p.getString("peer_addrs", "").orEmpty().split(',').map(String::trim).filter(String::isNotEmpty),
                peerFingerprint = p.getString("peer_fp", "").orEmpty(),
                peerName = p.getString("peer_name", "").orEmpty(),
                peerId = p.getString("peer_id", "").orEmpty(),
                peerNearby = p.getBoolean("peer_nearby", false),
                e2eMethod = p.getString("e2e_method", "").orEmpty(),
            )
        }

        fun defaultDevice(): String = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .let { if (it.size == 2 && it[1].startsWith(it[0], ignoreCase = true)) listOf(it[1]) else it }
            .joinToString(" ").ifBlank { "Android" }
    }

    fun save(c: Context) {
        prefs(c).edit()
            .putBoolean("enabled", enabled)
            .putString("backend", backend)
            .putString("webdav_url", webdavUrl.trim())
            .putString("webdav_user", webdavUser.trim())
            .putString("remote_dir", remoteDir.trim())
            .putString("s3_endpoint", s3Endpoint.trim())
            .putString("s3_region", s3Region.trim())
            .putString("s3_bucket", s3Bucket.trim())
            .putString("s3_key_id", s3KeyId.trim())
            .putBoolean("s3_path_style", s3PathStyle)
            .putString("vault_path", vaultPath.trim())
            .putString("device", device.trim())
            .putString("peer_addrs", peerAddrs.joinToString(","))
            .putString("peer_fp", peerFingerprint)
            .putString("peer_name", peerName)
            .putString("peer_id", peerId)
            .putBoolean("peer_nearby", peerNearby)
            .putString("e2e_method", e2eMethod)
            .apply()
    }
}

/**
 * Passwords for sync: the WebDAV password, the S3 secret key and Remotely
 * Sync's encryption password. Each is encrypted with AES-GCM under a key that
 * never leaves Android Keystore.
 */
object Secrets {
    const val WEBDAV = "webdav_password"
    const val S3 = "s3_secret"
    const val E2E = "e2e_password"
    /** The paired computer's token for this phone. */
    const val PEER = "peer_token"

    private const val ALIAS = "vault-stickies-sync"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("cloud_secrets", Context.MODE_PRIVATE)

    fun get(c: Context, name: String): String {
        val stored = prefs(c).getString(name, null) ?: return ""
        return runCatching {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
            String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun has(c: Context, name: String) = prefs(c).contains(name)

    /** An empty [value] removes the secret. */
    fun set(c: Context, name: String, value: String) {
        if (value.isEmpty()) { prefs(c).edit().remove(name).apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs(c).edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }
}
