package com.questoptimizer.core.adb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.security.auth.x500.X500Principal

internal data class AdbIdentity(val privateKey: PrivateKey, val certificate: X509Certificate)

/** LibADB requires a software RSA identity. The private key is encrypted by Android Keystore at rest. */
internal class AdbIdentityStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "wireless-adb-identity"))

    fun loadOrCreate(): AdbIdentity {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (file.baseFile.exists()) {
            val wrappingKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                ?: error("The saved ADB identity cannot be decrypted. Clear app data and pair again.")
            return readIdentity(wrappingKey)
        }

        val wrappingKey = (keyStore.getKey(KEY_ALIAS, null) as? SecretKey) ?: createWrappingKey()
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val identity = AdbIdentity(keyPair.private, selfSignedCertificate(keyPair))
        writeIdentity(identity, wrappingKey)
        return identity
    }

    private fun createWrappingKey(): SecretKey = KeyGenerator.getInstance(
        KeyProperties.KEY_ALGORITHM_AES,
        "AndroidKeyStore",
    ).apply {
        init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
    }.generateKey()

    private fun writeIdentity(identity: AdbIdentity, wrappingKey: SecretKey) {
        val privateKeyBytes = identity.privateKey.encoded
        val certificateBytes = identity.certificate.encoded
        val plaintext = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeInt(privateKeyBytes.size)
                out.write(privateKeyBytes)
                out.write(certificateBytes)
            }
        }.toByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
            val encrypted = cipher.doFinal(plaintext)
            val stream = file.startWrite()
            try {
                val out = DataOutputStream(stream)
                out.writeInt(cipher.iv.size)
                out.write(cipher.iv)
                out.write(encrypted)
                out.flush()
                file.finishWrite(stream)
            } catch (failure: Exception) {
                file.failWrite(stream)
                throw failure
            }
        } finally {
            privateKeyBytes.fill(0)
            plaintext.fill(0)
        }
    }

    private fun readIdentity(wrappingKey: SecretKey): AdbIdentity {
        val encrypted = file.readFully()
        val input = DataInputStream(ByteArrayInputStream(encrypted))
        val ivLength = input.readInt()
        require(ivLength == 12) { "Invalid ADB identity format" }
        val iv = ByteArray(ivLength).also(input::readFully)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(128, iv))
        val plaintext = cipher.doFinal(input.readBytes())
        try {
            val decoded = DataInputStream(ByteArrayInputStream(plaintext))
            val keyLength = decoded.readInt()
            require(keyLength in 1..4096 && keyLength < decoded.available()) { "Invalid ADB identity key" }
            val keyBytes = ByteArray(keyLength).also(decoded::readFully)
            val privateKey = try {
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
            } finally {
                keyBytes.fill(0)
            }
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(decoded) as X509Certificate
            return AdbIdentity(privateKey, certificate)
        } finally {
            plaintext.fill(0)
        }
    }

    private companion object {
        const val KEY_ALIAS = "questoptimizer_adb_identity_v1"
    }
}

/** Creates the X.509 wrapper that the ADB TLS handshake requires, using JCA for signing. */
internal fun selfSignedCertificate(keyPair: KeyPair): X509Certificate {
    val subject = X500Principal("CN=Quest Optimizer").encoded
    val sha256WithRsa = der(0x30, byteArrayOf(0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b), byteArrayOf(0x05, 0x00))
    val now = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    val expires = (now.clone() as Calendar).apply { add(Calendar.YEAR, 10) }
    now.add(Calendar.DAY_OF_YEAR, -1)
    val serial = BigInteger(128, SecureRandom()).setBit(0).toByteArray()
    val body = der(
        0x30,
        der(0x02, serial),
        sha256WithRsa,
        subject,
        der(0x30, certificateTime(now), certificateTime(expires)),
        subject,
        keyPair.public.encoded,
    )
    val signature = Signature.getInstance("SHA256withRSA").apply {
        initSign(keyPair.private)
        update(body)
    }.sign()
    val encoded = der(0x30, body, sha256WithRsa, der(0x03, byteArrayOf(0), signature))
    return (CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(encoded)) as X509Certificate).apply {
        checkValidity()
        verify(keyPair.public)
    }
}

private fun certificateTime(time: Calendar): ByteArray {
    val useGeneralizedTime = time.get(Calendar.YEAR) >= 2050
    val format = SimpleDateFormat(if (useGeneralizedTime) "yyyyMMddHHmmss'Z'" else "yyMMddHHmmss'Z'", Locale.US)
    format.timeZone = time.timeZone
    return der(if (useGeneralizedTime) 0x18 else 0x17, format.format(time.time).toByteArray(Charsets.US_ASCII))
}

private fun der(tag: Int, vararg components: ByteArray): ByteArray {
    val size = components.sumOf { it.size }
    val result = ByteArrayOutputStream()
    result.write(tag)
    if (size < 128) {
        result.write(size)
    } else {
        val length = BigInteger.valueOf(size.toLong()).toByteArray().let {
            if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        result.write(0x80 or length.size)
        result.write(length)
    }
    components.forEach(result::write)
    return result.toByteArray()
}
