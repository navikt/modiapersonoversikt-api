package no.nav.modiapersonoversikt.rest.oppslagslogg

import jakarta.servlet.http.HttpServletRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Policies
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Tilgangskontroll
import no.nav.personoversikt.common.kabac.Decision
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.CharacterCodingException

private const val MAKS_PAYLOAD_BYTE = 128

@RestController
@ConditionalOnProperty(name = ["NAIS_CLUSTER_NAME"], havingValue = "dev-gcp")
@ConditionalOnBooleanProperty(name = ["oppslagslogg.pilot.enabled"])
class OppslagsloggPilotController(
    private val tilgangskontroll: Tilgangskontroll,
) {
    private val log = LoggerFactory.getLogger("OppslagsloggPilot")

    @PostMapping("/rest/oppslagslogg-kandidater", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun registrer(request: HttpServletRequest): ResponseEntity<*> {
        if (tilgangskontroll.check(Policies.tilgangTilModia).getDecision(logPolicyReport = false) !is Decision.Permit) {
            return problem(HttpStatus.FORBIDDEN, "Ingen tilgang til Modia")
        }

        val payload = request.inputStream.readNBytes(MAKS_PAYLOAD_BYTE + 1)
        if (payload.size > MAKS_PAYLOAD_BYTE) {
            return problem(HttpStatus.CONTENT_TOO_LARGE, "For stor forespørsel")
        }
        val kandidat =
            try {
                Json.decodeFromString<Kandidat>(payload.decodeToString(throwOnInvalidSequence = true))
            } catch (_: SerializationException) {
                return problem(HttpStatus.BAD_REQUEST, "Ugyldig handling")
            } catch (_: CharacterCodingException) {
                return problem(HttpStatus.BAD_REQUEST, "Ugyldig tegnkoding")
            }

        log
            .atInfo()
            .addKeyValue("act", "READ")
            .addKeyValue("handling", kandidat.handling.name)
            .log("Oppslagsloggpilot (uverifisert klientsignal): {}", kandidat.handling.tekst)
        return ResponseEntity.noContent().build<Void>()
    }

    private fun problem(
        status: HttpStatus,
        tekst: String,
    ): ResponseEntity<ProblemDetail> = ResponseEntity.of(ProblemDetail.forStatusAndDetail(status, tekst)).build()

    @Serializable
    private data class Kandidat(
        val handling: Handling,
    )

    @Serializable
    private enum class Handling(
        val tekst: String,
    ) {
        PERSONOPPSLAG("Søkt opp brukeren"),
        HJEM("Åpnet hjemsiden for brukeren"),
        OVERSIKT("Åpnet oversikt"),
        MELDINGER("Vist meldinger"),
        DIALOG("Åpnet en dialog"),
        OPPFOLGING("Vist oppfølging"),
        UTBETALINGER("Vist utbetalinger"),
        UTBETALING("Åpnet en utbetaling"),
        YTELSER("Vist ytelser"),
        YTELSE("Åpnet en ytelse"),
        DOKUMENTER("Vist dokumentlisten"),
        DOKUMENT("Åpnet et dokument"),
        VARSLER("Vist varsler"),
        VARSEL("Åpnet et varsel"),
    }
}
