package io.github.shaonialife.carptocar.aap.cert

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Date

/** Runtime download only: no phone certificate or private key is bundled with the application. */
object CertificateDownload {
    const val SOURCE = "https://github.com/iscle/android-auto-certificates"
    private const val BASE = "https://raw.githubusercontent.com/iscle/android-auto-certificates/main/android-auto/latest"
    private const val GAL_CA_SHA256 = "49e52efc13ad2ed09f204c3b10698bd84bb7105f510558aa14b8119a5c4ad17f"
    private const val MAX_BYTES = 64 * 1024

    // Keep PEMs out of data-class toString/logging.
    class Candidate internal constructor(
        val certificatePem: String,
        val privateKeyPem: String,
        val certificate: X509Certificate,
        val fingerprint: String,
    )

    fun fetch(): Candidate = validate(get("certificate.pem"), get("private-key.pem"))

    fun validate(
        certificatePem: String,
        privateKeyPem: String,
        now: Date = Date(),
    ): Candidate = validateWithAnchor(certificatePem, privateKeyPem, now, GAL_CA_SHA256)

    internal fun validateWithAnchor(
        certificatePem: String,
        privateKeyPem: String,
        now: Date,
        caFingerprint: String,
    ): Candidate {
        val chain =
            CertificateFactory
                .getInstance("X.509")
                .generateCertificates(certificatePem.byteInputStream())
                .map { it as X509Certificate }
        val leaf = chain.firstOrNull() ?: error("下载内容不含证书")
        val ca =
            chain.firstOrNull { fingerprint(it) == caFingerprint }
                ?: error("证书来源校验失败：不是受信任的 Google Automotive Link CA")
        require(leaf != ca && leaf.basicConstraints < 0) { "下载内容不是手机身份叶证书" }
        leaf.verify(ca.publicKey)
        ca.checkValidity(now)
        leaf.checkValidity(now)
        val der =
            Base64.getMimeDecoder().decode(
                privateKeyPem.lineSequence().filter { !it.startsWith("-----") }.joinToString(""),
            )
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
        val probe = "CarPToCarL certificate check".toByteArray(Charsets.UTF_8)
        val signature =
            Signature
                .getInstance("SHA256withRSA")
                .apply {
                    initSign(key)
                    update(probe)
                }.sign()
        val matches =
            Signature
                .getInstance("SHA256withRSA")
                .apply {
                    initVerify(leaf.publicKey)
                    update(probe)
                }.verify(signature)
        require(matches) { "证书与私钥不匹配" }
        return Candidate(certificatePem, privateKeyPem, leaf, fingerprint(leaf))
    }

    fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

    private fun get(name: String): String {
        val connection = URL("$BASE/$name").openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "CarPToCarL")
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) { "证书下载失败（HTTP ${connection.responseCode}）" }
            val bytes =
                connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= MAX_BYTES) { "证书下载内容过大" }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            return bytes.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }
}
