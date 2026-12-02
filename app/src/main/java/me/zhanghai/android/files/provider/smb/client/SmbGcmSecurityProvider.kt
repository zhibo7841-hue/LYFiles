package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceSecurityProvider
import java.security.GeneralSecurityException
import java.security.Provider
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Only the AES-GCM transformation is routed to the preflighted JCA provider. */
internal class SmbGcmSecurityProvider private constructor(val platform: Provider) : BCSecurityProvider() {
    private val gcm = JceSecurityProvider(platform)

    override fun getAEADBlockCipher(name: String): AEADBlockCipher =
        if (name == GCM) gcm.getAEADBlockCipher(name) else super.getAEADBlockCipher(name)

    companion object {
        const val GCM = "AES/GCM/NoPadding"

        /** SMB 2.x, CCM and authentication do not require a working JCA GCM implementation. */
        fun forClient(): BCSecurityProvider = object : BCSecurityProvider() {
            private val selected by lazy { select() }
            override fun getAEADBlockCipher(name: String): AEADBlockCipher =
                if (name == GCM) selected.getAEADBlockCipher(name) else super.getAEADBlockCipher(name)
        }

        /** Resolve support once, before negotiation, without touching session secrets or provider order. */
        fun select(): BCSecurityProvider {
            val random = SecureRandom()
            val key = SecretKeySpec(ByteArray(16).also(random::nextBytes), "AES")
            val iv = GCMParameterSpec(128, ByteArray(12).also(random::nextBytes))
            val encrypt: Cipher
            val decrypt: Cipher
            try {
                encrypt = Cipher.getInstance(GCM)
                encrypt.init(Cipher.ENCRYPT_MODE, key, iv)
                decrypt = Cipher.getInstance(GCM, encrypt.provider)
                decrypt.init(Cipher.DECRYPT_MODE, key, iv)
            } catch (_: GeneralSecurityException) {
                return BCSecurityProvider()
            } catch (_: ProviderException) {
                return BCSecurityProvider()
            }
            val aad = ByteArray(32)
            val sample = ByteArray(17) { it.toByte() }
            encrypt.updateAAD(aad)
            val sealed = encrypt.doFinal(sample)
            check(sealed.size == sample.size + 16)
            decrypt.updateAAD(aad)
            val prefix = decrypt.update(sealed, 0, sample.size) ?: byteArrayOf()
            val last = decrypt.doFinal(sealed, sample.size, 16)
            check((prefix + last).contentEquals(sample))
            return SmbGcmSecurityProvider(encrypt.provider)
        }
    }
}
