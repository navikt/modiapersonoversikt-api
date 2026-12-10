package no.nav.modiapersonoversikt.rest.persondata

import no.nav.common.types.identer.Fnr
import no.nav.modiapersonoversikt.consumer.pdl.generated.hentidenter.Identliste
import no.nav.modiapersonoversikt.infrastructure.naudit.Audit
import no.nav.modiapersonoversikt.infrastructure.naudit.AuditIdentifier
import no.nav.modiapersonoversikt.infrastructure.naudit.AuditResources
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Policies
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Tilgangskontroll
import no.nav.modiapersonoversikt.rest.common.FnrRequest
import no.nav.modiapersonoversikt.service.pdl.PdlOppslagService
import no.nav.modiapersonoversikt.service.persondata.Persondata
import no.nav.modiapersonoversikt.service.persondata.PersondataService
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/rest/person")
class PersondataController(
    private val persondataService: PersondataService,
    private val tilgangskontroll: Tilgangskontroll,
    private val pdlOppslagService: PdlOppslagService,
) {
    @PostMapping
    fun hentPersondata(
        @RequestBody fnrRequest: FnrRequest,
    ): Persondata.Data =
        tilgangskontroll
            .check(Policies.tilgangTilBruker(Fnr(fnrRequest.fnr)))
            .get(
                Audit.describe(
                    Audit.Action.READ,
                    AuditResources.Person.Personalia,
                    AuditIdentifier.FNR to fnrRequest.fnr,
                ),
            ) {
                persondataService.hentPerson(fnrRequest.fnr)
            }

    @PostMapping("/identer")
    fun hentIdenter(
        @RequestBody fnrRequest: FnrRequest,
    ): Identliste? = medTilgangTilIdentoppslag(fnrRequest.fnr, pdlOppslagService::hentIdenter)

    @PostMapping("/aktorid")
    fun hentAktorId(
        @RequestBody fnrRequest: FnrRequest,
    ): String? = medTilgangTilIdentoppslag(fnrRequest.fnr, pdlOppslagService::hentAktorId)

    private fun <T> medTilgangTilIdentoppslag(
        fnr: String,
        oppslag: (String) -> T,
    ): T =
        tilgangskontroll
            .check(Policies.tilgangTilBruker(Fnr(fnr)))
            .get(
                Audit.describe(
                    Audit.Action.READ,
                    AuditResources.Person.Personalia,
                    AuditIdentifier.FNR to fnr,
                ),
            ) {
                oppslag(fnr)
            }
}
