package no.nav.modiapersonoversikt.service

import no.nav.modiapersonoversikt.consumer.tilgangsmaskinen.EnkelttilgangClient
import no.nav.modiapersonoversikt.consumer.tilgangsmaskinen.EnkelttilgangResultat
import no.nav.modiapersonoversikt.consumer.tilgangsmaskinen.Overstyrbarhet
import no.nav.modiapersonoversikt.infrastructure.AuthContextUtils
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Policies
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Tilgangskontroll
import no.nav.modiapersonoversikt.service.azure.AdGruppeConfig
import no.nav.modiapersonoversikt.service.azure.AzureADService
import no.nav.personoversikt.common.kabac.Decision
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus.BAD_REQUEST
import org.springframework.http.HttpStatus.FORBIDDEN
import org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

data class EnkelttilgangRequest(
    val brukerId: String = "",
    val begrunnelse: String = "",
    val varighet: EnkelttilgangVarighet? = null,
)

data class EnkelttilgangVarighet(
    val type: String = "",
    val tilDato: String? = null,
)

@Service
class EnkelttilgangService(
    private val client: EnkelttilgangClient,
    private val tilgangskontroll: Tilgangskontroll,
    private val azureADService: AzureADService,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    internal var clock: Clock = Clock.system(ZoneId.of("Europe/Oslo"))

    fun kanOpprette(brukerId: String): Boolean {
        krevModiaTilgang()
        validerBrukerId(brukerId)
        return harPilotrettighet() && overstyrbar(brukerId)
    }

    fun opprett(request: EnkelttilgangRequest): EnkelttilgangResultat {
        krevModiaTilgang()
        if (!harPilotrettighet()) throw ResponseStatusException(FORBIDDEN, "Mangler rettighet til enkelttilgang")
        validerBrukerId(request.brukerId)
        val (gyldigtil, felter) = valider(request)
        if (felter.isNotEmpty()) return EnkelttilgangResultat("valideringsfeil", felter)
        when (client.overstyrbarhet(request.brukerId)) {
            Overstyrbarhet.OVERSTYRBAR -> Unit
            Overstyrbarhet.IKKE_OVERSTYRBAR -> throw ResponseStatusException(FORBIDDEN, "Avslaget kan ikke overstyres")
            Overstyrbarhet.UAVKLART -> {
                log.warn("Uavklart overstyrbarhet, opprettelse av enkelttilgang er ikke forsøkt")
                return EnkelttilgangResultat("teknisk-feil")
            }
        }
        return client.opprett(request.brukerId, request.begrunnelse.trim(), requireNotNull(gyldigtil))
    }

    private fun krevModiaTilgang() {
        if (tilgangskontroll.check(Policies.tilgangTilModia).getDecision() !is Decision.Permit) {
            throw ResponseStatusException(FORBIDDEN, "Mangler tilgang til Modia")
        }
    }

    private fun harPilotrettighet(): Boolean {
        val gruppe = AdGruppeConfig.enkelttilgang
        return gruppe.isNotBlank() && gruppe in azureADService.hentRollerForVeileder(AuthContextUtils.requireNavIdent())
    }

    private fun overstyrbar(brukerId: String): Boolean =
        when (client.overstyrbarhet(brukerId)) {
            Overstyrbarhet.OVERSTYRBAR -> true
            Overstyrbarhet.IKKE_OVERSTYRBAR -> false
            Overstyrbarhet.UAVKLART -> throw ResponseStatusException(SERVICE_UNAVAILABLE, "Kunne ikke kontrollere overstyrbarhet")
        }

    private fun validerBrukerId(brukerId: String) {
        if (!brukerId.matches(Regex("[0-9]{11}"))) throw ResponseStatusException(BAD_REQUEST, "Ugyldig personidentifikator")
    }

    internal fun valider(request: EnkelttilgangRequest): Pair<LocalDate?, List<String>> {
        val felter = mutableListOf<String>()
        if (request.begrunnelse.trim().length !in 10..255) felter.add("begrunnelse")
        val today = LocalDate.now(clock)
        val dato =
            when (request.varighet?.type) {
                "ut-dagen" -> today
                "tre-dager" -> today.plusDays(3)
                "egendefinert" -> {
                    val tilDato =
                        try {
                            request.varighet.tilDato
                                ?.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }
                                ?.let(LocalDate::parse)
                        } catch (_: DateTimeParseException) {
                            null
                        }
                    if (tilDato == null || tilDato <= today || tilDato > today.plusMonths(3)) felter.add("dato")
                    tilDato
                }
                else -> {
                    felter.add("varighet")
                    null
                }
            }
        return dato to felter
    }
}
