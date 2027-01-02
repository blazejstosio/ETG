package org.etg.migration.data.adb

import android.content.Context
import android.util.Base64
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.etg.migration.data.SecretBox
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

internal class AdbIdentity(val privateKey: PrivateKey, val certificate: X509Certificate) {
    fun sslContext(): SSLContext = SSLContext.getInstance("TLSv1.3").apply {
        init(arrayOf(OnlyKey()), arrayOf(LocalAdbd), SecureRandom())
    }

    private inner class OnlyKey : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = privateKey
    }

    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object LocalAdbd : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val ALIAS = "etg"
        private const val DAY_MS = 24L * 60 * 60 * 1000

        fun create(): AdbIdentity {
            val random = SecureRandom()
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, random) }.generateKeyPair()
            val name = X500Name("CN=ETG")
            val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
            val now = System.currentTimeMillis()
            val body = V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(BigInteger(63, random).add(BigInteger.ONE)))
                setIssuer(name)
                setSubject(name)
                setStartDate(Time(Date(now - DAY_MS)))
                setEndDate(Time(Date(now + 3650 * DAY_MS)))
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
                setSignature(algorithm)
            }.generateTBSCertificate()
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(pair.private)
                update(body.getEncoded("DER"))
                sign()
            }
            val certificate = DERSequence(arrayOf(body, algorithm, DERBitString(signature))).getEncoded("DER")
            return restore(pair.private.encoded, certificate)
        }

        fun restore(privateKey: ByteArray, certificate: ByteArray) = AdbIdentity(
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privateKey)),
            CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()) as X509Certificate
        )
    }
}

internal object AdbKeys {
    private const val KEY_PRIVATE = "private_key"
    private const val KEY_CERTIFICATE = "certificate"
    private const val KEY_USED_AT = "used_at"
    private val box = SecretBox("etg_adb")

    private fun prefs(context: Context) = context.getSharedPreferences("etg_adb", Context.MODE_PRIVATE)

    fun exists(context: Context): Boolean = prefs(context).contains(KEY_PRIVATE)

    fun usedAt(context: Context): Long = prefs(context).getLong(KEY_USED_AT, 0L)

    fun markUsed(context: Context) = prefs(context).edit().putLong(KEY_USED_AT, System.currentTimeMillis()).apply()

    fun load(context: Context): AdbIdentity? = runCatching {
        val privateKey = box.open(prefs(context).getString(KEY_PRIVATE, null) ?: return null) ?: return null
        AdbIdentity.restore(privateKey, Base64.decode(prefs(context).getString(KEY_CERTIFICATE, null), Base64.NO_WRAP))
    }.getOrNull()

    fun save(context: Context, identity: AdbIdentity): Boolean {
        val sealed = box.seal(identity.privateKey.encoded) ?: return false
        prefs(context).edit()
            .putString(KEY_PRIVATE, sealed)
            .putString(KEY_CERTIFICATE, Base64.encodeToString(identity.certificate.encoded, Base64.NO_WRAP))
            .putLong(KEY_USED_AT, System.currentTimeMillis())
            .apply()
        return true
    }

    fun delete(context: Context) {
        prefs(context).edit().clear().apply()
        box.destroy()
    }
}
