package io.localsync.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.localsync.core.SyncStore
import io.localsync.crypto.Bytes
import io.localsync.crypto.DeviceIdentity
import io.localsync.crypto.KeyProvider
import io.localsync.crypto.StoreKeyProvider
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreKeyProvider(
    private val store: SyncStore,
    private val alias: String = "localsync.identity.wrap.v1",
    private val logger: (String, Throwable?) -> Unit = { _, _ -> }
) : KeyProvider {
    override val kind: String get() = if (plainFallback) "store-plain" else "android-keystore"

    @Volatile
    var migrationError: Throwable? = null
        private set

    @Volatile
    var migrated = false
        private set

    @Volatile
    var identityReset = false
        private set

    @Volatile
    var plainFallback = false
        private set

    override fun load(): DeviceIdentity? {
        val pub = store.getMeta(META_PUB)
        val wrapped = store.getMeta(META_PRIV_KS)
        val plain = store.getMeta(META_PRIV)
        if (pub != null && wrapped != null) {
            val priv = try {
                unwrap(wrapped, pub)
            } catch (e: Exception) {
                if (plain != null) {
                    logger("keystore: wrapped identity unreadable, retrying migration from plaintext", e)
                    return migrate(plain, pub)
                }
                logger("keystore: wrapped identity cannot be unwrapped (master key lost?) — generating a new identity", e)
                identityReset = true
                store.transaction { store.setMeta(META_PRIV_KS, null) }
                return null
            }
            val id = DeviceIdentity.import(Bytes.b64(priv), pub)
            priv.fill(0)
            if (plain != null) shred()
            return id
        }
        if (pub != null && plain != null) return migrate(plain, pub)
        return null
    }

    private fun migrate(plain: String, pub: String): DeviceIdentity {
        val id = DeviceIdentity.import(plain, pub)
        try {
            val raw = Bytes.unb64(plain)
            val w = wrap(raw, pub)
            store.transaction { store.setMeta(META_PRIV_KS, w) }
            val back = unwrap(store.getMeta(META_PRIV_KS) ?: error("wrapped key not persisted"), pub)
            check(back.contentEquals(raw)) { "unwrapped key differs from original" }
            back.fill(0); raw.fill(0)
            check(id.fingerprint == DeviceIdentity.fingerprintOf(Bytes.unb64(pub))) { "fingerprint mismatch" }
            shred()
            migrated = true; migrationError = null
            logger("keystore: identity private key migrated into Android Keystore wrapping (fingerprint ${id.fingerprint} unchanged)", null)
        } catch (e: Exception) {
            runCatching { store.transaction { store.setMeta(META_PRIV_KS, null) } }
            migrationError = e; plainFallback = true
            logger("keystore: migration failed, keeping plaintext identity for now", e)
        }
        return id
    }

    override fun save(identity: DeviceIdentity) {
        val pub = identity.publicB64
        try {
            val raw = identity.keyPair.private.encoded
            val w = wrap(raw, pub)
            raw.fill(0)
            store.transaction {
                store.setMeta(META_PUB, pub); store.setMeta(META_PRIV_KS, w)
            }
            if (store.getMeta(META_PRIV) != null) shred()
            plainFallback = false
        } catch (e: Exception) {
            migrationError = e; plainFallback = true
            logger("keystore: unavailable, storing identity in plaintext", e)
            store.transaction { store.setMeta(META_PUB, pub); store.setMeta(META_PRIV, identity.exportPrivate()) }
        }
    }

    override fun delete() {
        store.transaction { store.setMeta(META_PRIV_KS, null); store.setMeta(META_PUB, null) }
        shred()
        runCatching { keyStore().deleteEntry(alias) }
    }

    override fun exportFingerprint(): String? =
        store.getMeta(META_PUB)?.let { runCatching { DeviceIdentity.fingerprintOf(Bytes.unb64(it)) }.getOrNull() }

    private fun shred() {
        if (store is SqliteSyncStore) store.shredMeta(META_PRIV) else store.transaction { store.setMeta(META_PRIV, null) }
    }

    // ---------------- Keystore ----------------

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun masterKey(create: Boolean): SecretKey? {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    private fun aad(pub: String) = Bytes.utf8("localsync-identity-v1|$pub")

    private fun wrap(raw: ByteArray, pub: String): String {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, masterKey(create = true))
        c.updateAAD(aad(pub))
        val ct = c.doFinal(raw)
        return "$PREFIX:${Bytes.b64(c.iv)}:${Bytes.b64(ct)}"
    }

    private fun unwrap(v: String, pub: String): ByteArray {
        val parts = v.split(':')
        require(parts.size == 3 && parts[0] == PREFIX) { "unknown wrapped key format" }
        val key = masterKey(create = false) ?: throw IllegalStateException("keystore master key missing")
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Bytes.unb64(parts[1])))
        c.updateAAD(aad(pub))
        return c.doFinal(Bytes.unb64(parts[2]))
    }

    companion object {
        const val META_PRIV = StoreKeyProvider.META_PRIV
        const val META_PUB = StoreKeyProvider.META_PUB
        const val META_PRIV_KS = "identity.priv.ks"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val PREFIX = "ks1"
    }
}
