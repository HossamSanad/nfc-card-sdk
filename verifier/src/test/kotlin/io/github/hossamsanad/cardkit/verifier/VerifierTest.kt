package io.github.hossamsanad.cardkit.verifier

import io.github.hossamsanad.cardkit.binding.AttestationLevel
import io.github.hossamsanad.cardkit.binding.ChallengeResponse
import io.github.hossamsanad.cardkit.binding.DeviceSigner
import io.github.hossamsanad.cardkit.binding.EnrollRequest
import io.github.hossamsanad.cardkit.binding.EnrollResponse
import io.github.hossamsanad.cardkit.binding.ProofMessage
import io.github.hossamsanad.cardkit.binding.ProofRequest
import io.github.hossamsanad.cardkit.binding.ProofResponse
import io.github.hossamsanad.cardkit.binding.SoftwareSigner
import io.github.hossamsanad.cardkit.binding.VerifierClient
import io.github.hossamsanad.cardkit.binding.VerifierException
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private class MutableClock(var now: Instant = Instant.parse("2026-12-07T10:00:00Z")) : Clock() {
    override fun instant(): Instant = now
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?): Clock = this
}

private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

/** Issues a certificate for [subjectKey], signed by [issuer], valid around the test clock. */
private fun certificate(
    subject: String,
    subjectKey: PublicKey,
    issuerName: String,
    issuer: KeyPair,
    notAfter: Instant = Instant.parse("2027-12-07T10:00:00Z"),
): X509Certificate {
    val builder = JcaX509v3CertificateBuilder(
        X500Name("CN=$issuerName"),
        BigInteger.valueOf(System.nanoTime()),
        Date.from(Instant.parse("2026-01-01T00:00:00Z")),
        Date.from(notAfter),
        X500Name("CN=$subject"),
        subjectKey,
    )
    val signer = JcaContentSignerBuilder("SHA256withECDSA").build(issuer.private)
    return JcaX509CertificateConverter().getCertificate(builder.build(signer))
}

class VerifierTest {
    private val clock = MutableClock()
    private val rootKey = SoftwareSigner.generateKeyPair()
    private val rootCertificate = certificate("Test Root", rootKey.public, "Test Root", rootKey)

    private fun verifierTest(
        service: VerifierService = VerifierService(clock = clock),
        block: suspend ApplicationTestBuilder.(HttpClient) -> Unit,
    ) = testApplication {
        application { verifierModule(service) }
        val http = createClient { install(ContentNegotiation) { json() } }
        block(http)
    }

    private fun client(http: HttpClient) = VerifierClient(http, "http://localhost", allowCleartext = true)

    private suspend fun HttpClient.postJson(path: String, body: Any): HttpResponse = post(path) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    @Test
    fun `an enrolled device proves possession of its key`() = verifierTest { http ->
        val signer = SoftwareSigner()
        val enrolment = client(http).enroll(signer)

        assertEquals(AttestationLevel.NONE, enrolment.attestation)
        assertTrue(client(http).prove(enrolment.deviceId, signer))
        // Every round uses a fresh challenge, so it works again.
        assertTrue(client(http).prove(enrolment.deviceId, signer))
    }

    @Test
    fun `a signature from another key is not accepted`() = verifierTest { http ->
        val enrolment = client(http).enroll(SoftwareSigner())
        assertFalse(client(http).prove(enrolment.deviceId, SoftwareSigner()))
    }

    @Test
    fun `a signature is bound to the device it was made for`() = verifierTest { http ->
        // Two enrolments of the same key get different identifiers; a proof made for one
        // must not pass for the other.
        val signer = SoftwareSigner()
        val first = client(http).enroll(signer)
        val second = client(http).enroll(signer)
        assertNotEquals(first.deviceId, second.deviceId)

        val challenge: ChallengeResponse = http.post("/v1/devices/${second.deviceId}/challenges").body()
        val nonce = Base64.getDecoder().decode(challenge.nonce)
        val forFirst = signer.sign(ProofMessage.build(first.deviceId, nonce))
        val proof: ProofResponse = http.postJson("/v1/challenges/${challenge.challengeId}/proof", ProofRequest(b64(forFirst))).body()
        assertFalse(proof.verified)
    }

    @Test
    fun `a challenge can be answered only once, even after a wrong answer`() = verifierTest { http ->
        val signer = SoftwareSigner()
        val enrolment = client(http).enroll(signer)
        val challenge: ChallengeResponse = http.post("/v1/devices/${enrolment.deviceId}/challenges").body()
        val nonce = Base64.getDecoder().decode(challenge.nonce)
        val good = ProofRequest(b64(signer.sign(ProofMessage.build(enrolment.deviceId, nonce))))
        val path = "/v1/challenges/${challenge.challengeId}/proof"

        val wrong: ProofResponse = http.postJson(path, ProofRequest(b64(ByteArray(70)))).body()
        assertFalse(wrong.verified)
        assertEquals(HttpStatusCode.NotFound, http.postJson(path, good).status)
    }

    @Test
    fun `a correct signature cannot be replayed`() = verifierTest { http ->
        val signer = SoftwareSigner()
        val enrolment = client(http).enroll(signer)
        val challenge: ChallengeResponse = http.post("/v1/devices/${enrolment.deviceId}/challenges").body()
        val nonce = Base64.getDecoder().decode(challenge.nonce)
        val good = ProofRequest(b64(signer.sign(ProofMessage.build(enrolment.deviceId, nonce))))
        val path = "/v1/challenges/${challenge.challengeId}/proof"

        assertTrue(http.postJson(path, good).body<ProofResponse>().verified)
        assertEquals(HttpStatusCode.NotFound, http.postJson(path, good).status)
    }

    @Test
    fun `an expired challenge is gone`() = verifierTest { http ->
        val signer = SoftwareSigner()
        val enrolment = client(http).enroll(signer)
        val challenge: ChallengeResponse = http.post("/v1/devices/${enrolment.deviceId}/challenges").body()
        assertEquals(120, challenge.expiresInSeconds)
        val nonce = Base64.getDecoder().decode(challenge.nonce)
        val good = ProofRequest(b64(signer.sign(ProofMessage.build(enrolment.deviceId, nonce))))

        clock.now += Duration.ofSeconds(120)
        assertEquals(HttpStatusCode.Gone, http.postJson("/v1/challenges/${challenge.challengeId}/proof", good).status)
    }

    @Test
    fun `open challenges per device are limited and free up when they expire`() = verifierTest { http ->
        val enrolment = client(http).enroll(SoftwareSigner())
        val path = "/v1/devices/${enrolment.deviceId}/challenges"
        repeat(VerifierService.MAX_OPEN_CHALLENGES_PER_DEVICE) {
            assertEquals(HttpStatusCode.Created, http.post(path).status)
        }
        assertEquals(HttpStatusCode.TooManyRequests, http.post(path).status)

        clock.now += Duration.ofMinutes(3)
        assertEquals(HttpStatusCode.Created, http.post(path).status)
    }

    @Test
    fun `nonces are 32 bytes and never repeat`() = verifierTest { http ->
        val enrolment = client(http).enroll(SoftwareSigner())
        val nonces = List(3) {
            http.post("/v1/devices/${enrolment.deviceId}/challenges").body<ChallengeResponse>().nonce
        }
        assertEquals(3, nonces.toSet().size)
        assertEquals(32, Base64.getDecoder().decode(nonces[0]).size)
    }

    @Test
    fun `unknown devices and challenges are 404`() = verifierTest { http ->
        assertEquals(HttpStatusCode.NotFound, http.post("/v1/devices/nobody/challenges").status)
        assertEquals(HttpStatusCode.NotFound, http.postJson("/v1/challenges/nothing/proof", ProofRequest(b64(ByteArray(8)))).status)
        val failure = assertFailsWith<VerifierException> { client(http).prove("nobody", SoftwareSigner()) }
        assertEquals(404, failure.status)
    }

    @Test
    fun `enrolment rejects anything that is not a P-256 public key`() = verifierTest { http ->
        val p384 = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp384r1"))
            generateKeyPair()
        }
        val rsa = KeyPairGenerator.getInstance("RSA").run {
            initialize(2048)
            generateKeyPair()
        }
        val rejected = mapOf(
            "not Base64" to "***",
            "not a key" to b64(ByteArray(40)),
            "P-384" to b64(p384.public.encoded),
            "RSA" to b64(rsa.public.encoded),
        )
        for ((name, key) in rejected) {
            assertEquals(HttpStatusCode.BadRequest, http.postJson("/v1/devices", EnrollRequest(key)).status, name)
        }
    }

    @Test
    fun `malformed and oversized bodies are refused without echoing the input`() = verifierTest { http ->
        val malformed = http.post("/v1/devices") {
            contentType(ContentType.Application.Json)
            setBody("""{"publicKey": 12, "secret": "do-not-echo"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        assertFalse("do-not-echo" in malformed.bodyAsText())

        val oversized = http.postJson("/v1/devices", EnrollRequest("A".repeat(MAX_BODY_BYTES.toInt())))
        assertEquals(HttpStatusCode.PayloadTooLarge, oversized.status)
    }

    @Test
    fun `health endpoint answers`() = verifierTest { http ->
        assertEquals("ok", http.get("/healthz").bodyAsText())
    }

    // Attestation

    private fun attested(vararg chain: X509Certificate, key: KeyPair) = object : DeviceSigner {
        private val software = SoftwareSigner(key)
        override val publicKey get() = software.publicKey
        override val attestationChain get() = chain.map { it.encoded }
        override suspend fun sign(message: ByteArray) = software.sign(message)
    }

    @Test
    fun `a chain to a configured root is trusted`() {
        val service = VerifierService(clock = clock, trustAnchors = listOf(rootCertificate))
        verifierTest(service) { http ->
            val device = SoftwareSigner.generateKeyPair()
            val leaf = certificate("Device Key", device.public, "Test Root", rootKey)
            val signer = attested(leaf, rootCertificate, key = device)

            val enrolment = client(http).enroll(signer)
            assertEquals(AttestationLevel.CHAIN_TRUSTED, enrolment.attestation)
            assertTrue(client(http).prove(enrolment.deviceId, signer))
        }
    }

    @Test
    fun `a valid chain to an unknown root is reported as such`() = verifierTest { http ->
        val device = SoftwareSigner.generateKeyPair()
        val leaf = certificate("Device Key", device.public, "Test Root", rootKey)
        val enrolment = client(http).enroll(attested(leaf, rootCertificate, key = device))
        assertEquals(AttestationLevel.CHAIN_VALID, enrolment.attestation)
    }

    private suspend fun enrolStatus(http: HttpClient, key: PublicKey, vararg chain: X509Certificate): HttpStatusCode =
        http.postJson("/v1/devices", EnrollRequest(b64(key.encoded), chain.map { b64(it.encoded) })).status

    @Test
    fun `an attestation for another key is refused`() = verifierTest { http ->
        val device = SoftwareSigner.generateKeyPair()
        val other = SoftwareSigner.generateKeyPair()
        val leafForOther = certificate("Device Key", other.public, "Test Root", rootKey)
        assertEquals(HttpStatusCode.UnprocessableEntity, enrolStatus(http, device.public, leafForOther, rootCertificate))
    }

    @Test
    fun `a chain with a broken signature is refused`() = verifierTest { http ->
        val device = SoftwareSigner.generateKeyPair()
        val impostor = SoftwareSigner.generateKeyPair()
        // Claims to be issued by the root but is signed with a different key.
        val forged = certificate("Device Key", device.public, "Test Root", impostor)
        assertEquals(HttpStatusCode.UnprocessableEntity, enrolStatus(http, device.public, forged, rootCertificate))
    }

    @Test
    fun `a chain whose last certificate is not self-signed is refused`() = verifierTest { http ->
        val device = SoftwareSigner.generateKeyPair()
        val leaf = certificate("Device Key", device.public, "Test Root", rootKey)
        assertEquals(HttpStatusCode.UnprocessableEntity, enrolStatus(http, device.public, leaf))
    }

    @Test
    fun `an expired certificate is refused`() = verifierTest { http ->
        val device = SoftwareSigner.generateKeyPair()
        val expired = certificate("Device Key", device.public, "Test Root", rootKey, notAfter = Instant.parse("2026-06-01T00:00:00Z"))
        assertEquals(HttpStatusCode.UnprocessableEntity, enrolStatus(http, device.public, expired, rootCertificate))
    }

    @Test
    fun `garbage and overlong chains are refused`() = verifierTest { http ->
        val device = SoftwareSigner.generateKeyPair()
        val garbage = http.postJson("/v1/devices", EnrollRequest(b64(device.public.encoded), listOf(b64(ByteArray(64)))))
        assertEquals(HttpStatusCode.UnprocessableEntity, garbage.status)

        val leaf = certificate("Device Key", device.public, "Test Root", rootKey)
        val overlong = List(VerifierService.MAX_CHAIN_LENGTH + 1) { leaf }.toTypedArray()
        assertEquals(HttpStatusCode.BadRequest, enrolStatus(http, device.public, *overlong))
    }
}
