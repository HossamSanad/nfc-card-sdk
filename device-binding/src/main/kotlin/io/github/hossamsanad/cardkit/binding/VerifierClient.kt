package io.github.hossamsanad.cardkit.binding

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import java.util.Base64

/** The verifier refused a request. */
public class VerifierException(public val status: Int, message: String) : RuntimeException(message)

/**
 * Client of the verifier's REST API: enrols a device key and proves possession of it.
 *
 * @param http a client with JSON content negotiation installed; [create] builds one.
 * @param baseUrl root of the verifier, for example `https://verifier.example.com`.
 * @param allowCleartext accept an `http:` URL. Off by default: over plain HTTP anyone on the
 * path could swap the public key during enrolment. Turn it on for a local development server
 * only.
 */
public class VerifierClient(
    private val http: HttpClient,
    baseUrl: String,
    allowCleartext: Boolean = false,
) {
    private val root: String = baseUrl.trimEnd('/')

    init {
        val protocol = Url(root).protocol
        require(protocol == URLProtocol.HTTPS || (allowCleartext && protocol == URLProtocol.HTTP)) {
            "the verifier must be reached over https"
        }
    }

    /** Registers the signer's public key, with its attestation if it has one. */
    public suspend fun enroll(signer: DeviceSigner): EnrollResponse {
        val request = EnrollRequest(
            publicKey = encoder.encodeToString(signer.publicKey),
            attestationChain = signer.attestationChain.map(encoder::encodeToString),
        )
        return http.post("$root/v1/devices") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.bodyOrThrow()
    }

    /**
     * Asks the verifier for a challenge, signs it and submits the signature.
     *
     * @return whether the verifier accepted the signature as made by the enrolled key.
     * @throws VerifierException if the device is unknown or the challenge is no longer open.
     */
    public suspend fun prove(deviceId: String, signer: DeviceSigner): Boolean {
        val challenge: ChallengeResponse =
            http.post("$root/v1/devices/${deviceId.encodeURLPathPart()}/challenges").bodyOrThrow()
        val nonce = try {
            Base64.getDecoder().decode(challenge.nonce)
        } catch (invalid: IllegalArgumentException) {
            throw VerifierException(HttpStatusCode.OK.value, "the verifier sent a malformed nonce")
        }
        val signature = signer.sign(ProofMessage.build(deviceId, nonce))
        val proof: ProofResponse =
            http.post("$root/v1/challenges/${challenge.challengeId.encodeURLPathPart()}/proof") {
                contentType(ContentType.Application.Json)
                setBody(ProofRequest(encoder.encodeToString(signature)))
            }.bodyOrThrow()
        return proof.verified
    }

    private suspend inline fun <reified T> HttpResponse.bodyOrThrow(): T {
        if (!status.isSuccess()) {
            // Error bodies are small JSON objects; cap what ends up in an exception message.
            throw VerifierException(status.value, "verifier answered $status: ${bodyAsText().take(200)}")
        }
        return body()
    }

    public companion object {
        private val encoder = Base64.getEncoder()

        /** A client over a new HTTP connection pool with timeouts suited to a phone. */
        public fun create(baseUrl: String, allowCleartext: Boolean = false): VerifierClient {
            val http = HttpClient(CIO) {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                install(HttpTimeout) {
                    connectTimeoutMillis = 5_000
                    requestTimeoutMillis = 10_000
                }
            }
            return VerifierClient(http, baseUrl, allowCleartext)
        }
    }
}
