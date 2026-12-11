package net.prototux.aare.aap

import net.prototux.aare.aap.cert.SelfSignedCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptorFailureTest {
    @Test
    fun corruptRecordFailsClosedWithMetadataOnly() {
        val identity = SelfSignedCertificate.generate("loopback")
        val phone = Cryptor(identity.certificate, identity.keyPair.private)
        val car = Cryptor(identity.certificate, identity.keyPair.private, client = true)
        phone.beginHandshake()
        car.beginHandshake()
        var toPhone = car.handshake(ByteArray(0))
        repeat(20) {
            if (!phone.handshakeDone || !car.handshakeDone) {
                val toCar = phone.handshake(toPhone)
                toPhone = car.handshake(toCar)
            }
        }
        assertTrue(phone.handshakeDone && car.handshakeDone)
        val plain = "private-payload".toByteArray()
        val good = car.encrypt(plain, 0, plain.size)
        assertArrayEquals(plain, phone.decrypt(good, 0, good.size))
        val bad = car.encrypt(plain, 0, plain.size)
        bad[bad.lastIndex] = (bad.last().toInt() xor 1).toByte()
        val error = runCatching { phone.decrypt(bad, 0, bad.size) }.exceptionOrNull()
        assertTrue(error is AapException)
        assertTrue(error!!.message!!.contains("acceptedRecords=1"))
        assertFalse(error.message!!.contains("private-payload"))
    }
}
