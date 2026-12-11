package io.github.shaonialife.carptocar.aap.cert

import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.Extensions
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date

class CertificateDownloadTest {
    private val now = Date(1_800_000_000_000L)
    private val caKeys = keys()
    private val phoneKeys = keys()
    private val ca = certificate(caKeys, caKeys, "CN=Test CA", "CN=Test CA", true)
    private val leaf = certificate(phoneKeys, caKeys, "CN=Test phone", "CN=Test CA", false)

    @Test
    fun acceptsValidSignedLeafAndMatchingKey() {
        val candidate = validate(leaf, phoneKeys)
        assertEquals(leaf.notAfter, candidate.certificate.notAfter)
        assertEquals(CertificateDownload.fingerprint(leaf), candidate.fingerprint)
    }

    @Test
    fun productionAnchorRejectsAnUnrelatedCa() {
        assertThrows(IllegalStateException::class.java) {
            CertificateDownload.validate(chain(leaf), pem(phoneKeys.private.encoded, "PRIVATE KEY"), now)
        }
    }

    @Test
    fun rejectsMismatchedPrivateKey() {
        assertThrows(IllegalArgumentException::class.java) { validate(leaf, caKeys) }
    }

    @Test
    fun rejectsExpiredAndNotYetValidLeaves() {
        val expired = certificate(phoneKeys, caKeys, "CN=Test phone", "CN=Test CA", false, -20_000, -10_000)
        val future = certificate(phoneKeys, caKeys, "CN=Test phone", "CN=Test CA", false, 10_000, 20_000)
        assertThrows(CertificateExpiredException::class.java) { validate(expired, phoneKeys) }
        assertThrows(CertificateNotYetValidException::class.java) { validate(future, phoneKeys) }
    }

    @Test
    fun rejectsForgedSignatureAndRootAsPhoneIdentity() {
        val forged = certificate(phoneKeys, phoneKeys, "CN=Test phone", "CN=Test CA", false)
        assertThrows(java.security.SignatureException::class.java) { validate(forged, phoneKeys) }
        assertThrows(IllegalArgumentException::class.java) { validate(ca, caKeys) }
    }

    @Test
    fun rejectsMalformedDownload() {
        assertThrows(CertificateException::class.java) {
            CertificateDownload.validate("not a certificate", "not a key", now)
        }
    }

    private fun validate(
        leaf: X509Certificate,
        key: KeyPair,
    ) = CertificateDownload.validateWithAnchor(
        chain(leaf),
        pem(key.private.encoded, "PRIVATE KEY"),
        now,
        CertificateDownload.fingerprint(ca),
    )

    private fun chain(leaf: X509Certificate) = pem(leaf.encoded, "CERTIFICATE") + pem(ca.encoded, "CERTIFICATE")

    private fun keys(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    // Synthetic identities only; no vendor certificate or private-key fixture enters the repository.
    private fun certificate(
        subjectKeys: KeyPair,
        issuerKeys: KeyPair,
        subject: String,
        issuer: String,
        isCa: Boolean,
        starts: Long = -60_000,
        ends: Long = 60_000,
    ): X509Certificate {
        val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption)
        val generator =
            V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(1))
                setSignature(algorithm)
                setIssuer(X500Name(issuer))
                setSubject(X500Name(subject))
                setStartDate(Time(Date(now.time + starts)))
                setEndDate(Time(Date(now.time + ends)))
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(subjectKeys.public.encoded))
                setExtensions(Extensions(Extension(Extension.basicConstraints, true, BasicConstraints(isCa).encoded)))
            }
        val tbs = generator.generateTBSCertificate()
        val signature =
            Signature
                .getInstance("SHA256withRSA")
                .apply {
                    initSign(issuerKeys.private)
                    update(tbs.encoded)
                }.sign()
        val der = DERSequence(arrayOf<ASN1Encodable>(tbs, algorithm, DERBitString(signature))).encoded
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    private fun pem(
        bytes: ByteArray,
        label: String,
    ): String = "-----BEGIN $label-----\n${Base64.getEncoder().encodeToString(bytes)}\n-----END $label-----\n"
}
