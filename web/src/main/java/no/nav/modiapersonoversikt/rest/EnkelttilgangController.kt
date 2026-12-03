package no.nav.modiapersonoversikt.rest

import no.nav.modiapersonoversikt.rest.common.FnrRequest
import no.nav.modiapersonoversikt.service.EnkelttilgangRequest
import no.nav.modiapersonoversikt.service.EnkelttilgangService
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/rest/tilgang/enkelttilgang", consumes = ["application/json"])
class EnkelttilgangController(
    private val service: EnkelttilgangService,
) {
    @PostMapping("/status", headers = ["X-Modia-Enkelttilgang=1"])
    fun status(
        @RequestBody request: FnrRequest,
    ) = ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mapOf("kanOpprette" to service.kanOpprette(request.fnr)))

    @PostMapping(headers = ["X-Modia-Enkelttilgang=1"])
    fun opprett(
        @RequestBody request: EnkelttilgangRequest,
    ) = ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.opprett(request))
}
