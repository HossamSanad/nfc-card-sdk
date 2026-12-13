package io.github.hossamsanad.cardkit.verifier

import io.github.hossamsanad.cardkit.binding.ChallengeResponse
import io.github.hossamsanad.cardkit.binding.EnrollRequest
import io.github.hossamsanad.cardkit.binding.EnrollResponse
import io.github.hossamsanad.cardkit.binding.ErrorResponse
import io.github.hossamsanad.cardkit.binding.ProofRequest
import io.github.hossamsanad.cardkit.binding.ProofResponse
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.plugins.bodylimit.RequestBodyLimit
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.util.Base64

/** Largest request body accepted. An enrolment with ten certificates stays well below it. */
const val MAX_BODY_BYTES = 64L * 1024

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, port = port) { verifierModule() }.start(wait = true)
}

fun Application.verifierModule(service: VerifierService = VerifierService()) {
    install(ContentNegotiation) { json() }
    install(RequestBodyLimit) { bodyLimit { MAX_BODY_BYTES } }
    install(StatusPages) {
        exception<ApiException> { call, cause ->
            call.respond(cause.status, ErrorResponse(cause.message ?: "error"))
        }
        // A body that is not the expected JSON. The parser's message can quote the input, so
        // it is not passed on.
        exception<BadRequestException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse("malformed request body"))
        }
        exception<PayloadTooLargeException> { call, _ ->
            call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("request body too large"))
        }
        exception<Throwable> { call, cause ->
            call.application.environment.log.error("unhandled error", cause)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse("internal error"))
        }
    }

    val encoder = Base64.getEncoder()
    routing {
        get("/healthz") { call.respondText("ok") }

        post("/v1/devices") {
            val request = call.receive<EnrollRequest>()
            val device = service.enroll(request.publicKey, request.attestationChain)
            call.respond(HttpStatusCode.Created, EnrollResponse(device.id, device.attestation))
        }

        post("/v1/devices/{deviceId}/challenges") {
            val challenge = service.challenge(call.parameters["deviceId"].orEmpty())
            call.respond(
                HttpStatusCode.Created,
                ChallengeResponse(
                    challengeId = challenge.id,
                    nonce = encoder.encodeToString(challenge.nonce),
                    expiresInSeconds = service.challengeTtl.seconds,
                ),
            )
        }

        post("/v1/challenges/{challengeId}/proof") {
            val request = call.receive<ProofRequest>()
            val verified = service.verify(call.parameters["challengeId"].orEmpty(), request.signature)
            call.respond(ProofResponse(verified))
        }
    }
}
