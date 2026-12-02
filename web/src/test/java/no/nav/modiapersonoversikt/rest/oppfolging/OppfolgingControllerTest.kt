package no.nav.modiapersonoversikt.rest.oppfolging

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.swagger.v3.core.converter.ModelConverters
import no.nav.common.types.identer.Fnr
import no.nav.modiapersonoversikt.arena.oppfolgingskontrakt.OppfolgingskontraktResponse
import no.nav.modiapersonoversikt.arena.oppfolgingskontrakt.SYFOPunkt
import no.nav.modiapersonoversikt.consumer.arenainfotrygdproxy.ArenaInfotrygdApi
import no.nav.modiapersonoversikt.consumer.syfo.SyfoService
import no.nav.modiapersonoversikt.consumer.syfo.SyfoVeileder
import no.nav.modiapersonoversikt.consumer.syfo.SyfoVeilederStatus
import no.nav.modiapersonoversikt.infrastructure.http.OkHttpUtils
import no.nav.modiapersonoversikt.infrastructure.naudit.Audit
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Policies
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.PolicyWithAttributes
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.TilgangskontrollInstance
import no.nav.modiapersonoversikt.rest.common.FnrRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.server.ResponseStatusException

internal class OppfolgingControllerTest {
    private val fnr = Fnr("00000000001")
    private val request = FnrRequest(fnr.get())
    private val arena = mockk<ArenaInfotrygdApi>()
    private val syfo = mockk<SyfoService>()
    private val tilgang = mockk<TilgangskontrollInstance>()
    private val controller = OppfolgingController(arena, mockk(), mockk(), tilgang, mockk(), syfo)
    private val mockMvc =
        MockMvcBuilders
            .standaloneSetup(controller)
            .setMessageConverters(MappingJackson2HttpMessageConverter(OkHttpUtils.objectMapper))
            .build()

    @Test
    fun `veileder returneres selv om Arena-listen er tom`() {
        tillatOppslag()
        every { arena.hentOppfolgingskontrakter(fnr.get(), null, null) } returns OppfolgingskontraktResponse()
        every { syfo.hentVeileder(fnr) } returns SyfoVeileder("Test Veileder", SyfoVeilederStatus.FUNNET)

        val response = controller.hentSykefravaerOppfolging(request, null, null)

        assertThat(response.sykefravaersoppfolging).isEmpty()
        assertThat(response.syfoVeileder.navn).isEqualTo("Test Veileder")
    }

    @ParameterizedTest
    @EnumSource(value = SyfoVeilederStatus::class, names = ["FEIL", "MANGLER_TILGANG", "IKKE_TILDELT"])
    fun `Arena-data og datointervall beholdes ved manglende veileder`(veilederStatus: SyfoVeilederStatus) {
        tillatOppslag()
        val punkt = SYFOPunkt().apply { syfoHendelse = "Testhendelse" }
        every { arena.hentOppfolgingskontrakter(fnr.get(), "2026-01-01", "2026-02-01") } returns
            OppfolgingskontraktResponse().apply { syfoPunkter = listOf(punkt) }
        every { syfo.hentVeileder(fnr) } returns SyfoVeileder(null, veilederStatus)

        val response = controller.hentSykefravaerOppfolging(request, "2026-01-01", "2026-02-01")

        assertThat(response.sykefravaersoppfolging?.single()?.syfoHendelse).isEqualTo("Testhendelse")
        assertThat(response.syfoVeileder.status).isEqualTo(veilederStatus)
        verify(exactly = 1) { arena.hentOppfolgingskontrakter(fnr.get(), "2026-01-01", "2026-02-01") }
        verify(exactly = 1) { syfo.hentVeileder(fnr) }
    }

    @Test
    fun `Arena-feil endrer ikke eksisterende feiloppførsel`() {
        tillatOppslag()
        every { arena.hentOppfolgingskontrakter(any(), any(), any()) } throws IllegalStateException("Arena-feil")

        assertThrows(IllegalStateException::class.java) { controller.hentSykefravaerOppfolging(request, null, null) }
        verify(exactly = 0) { syfo.hentVeileder(any()) }
    }

    @Test
    fun `ny rute sjekker personens tilgang og auditerer sykefraværsoppslag uten Arena`() {
        val policy = slot<PolicyWithAttributes>()
        val audit = slot<Audit.AuditDescriptor<in SyfoVeileder>>()
        every { tilgang.check(capture(policy)) } returns tilgang
        every { tilgang.get(capture(audit), any<() -> SyfoVeileder>()) } answers { secondArg<() -> SyfoVeileder>()() }
        every { syfo.hentVeileder(fnr) } returns SyfoVeileder("Test Veileder", SyfoVeilederStatus.FUNNET)

        controller.hentSyfoVeileder(request)

        val forventetPolicy = Policies.tilgangTilBruker(fnr)
        assertThat(policy.captured.policy).isEqualTo(forventetPolicy.policy)
        assertThat(
            policy.captured.attributes
                .single()
                .provide(mockk())
                .toString(),
        ).isEqualTo(fnr.get())
        assertThat(audit.isCaptured).isTrue()
        verify(exactly = 0) { arena.hentOppfolgingskontrakter(any(), any(), any()) }
    }

    @Test
    fun `lokalt avslag starter ingen Syfo- eller Arena-oppslag`() {
        every { tilgang.check(any()) } returns tilgang
        every { tilgang.get(any<Audit.AuditDescriptor<Any>>(), any<() -> Any>()) } throws ResponseStatusException(HttpStatus.FORBIDDEN)

        assertThrows(ResponseStatusException::class.java) { controller.hentSyfoVeileder(request) }
        assertThrows(ResponseStatusException::class.java) { controller.hentSykefravaerOppfolging(request, null, null) }

        verify(exactly = 0) { syfo.hentVeileder(any()) }
        verify(exactly = 0) { arena.hentOppfolgingskontrakter(any(), any(), any()) }
    }

    @ParameterizedTest
    @EnumSource(value = SyfoVeilederStatus::class, names = ["FUNNET", "IKKE_TILDELT"])
    fun `ny rute gir 200 med navn og status uten ident eller enhet`(veilederStatus: SyfoVeilederStatus) {
        tillatOppslag()
        every { syfo.hentVeileder(fnr) } returns
            SyfoVeileder(if (veilederStatus == SyfoVeilederStatus.FUNNET) "Test Veileder" else null, veilederStatus)

        mockMvc
            .perform(
                post("/rest/oppfolging/sykefravaeroppfolging/veileder")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(OkHttpUtils.objectMapper.writeValueAsString(request)),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value(veilederStatus.name))
            .andExpect(jsonPath("$.ident").doesNotExist())
            .andExpect(jsonPath("$.enhet").doesNotExist())
    }

    @ParameterizedTest
    @EnumSource(value = SyfoVeilederStatus::class, names = ["FEIL", "MANGLER_TILGANG"])
    fun `ny rute gir personopplysningsfri ProblemDetail ved feil og avslag`(veilederStatus: SyfoVeilederStatus) {
        tillatOppslag()
        every { syfo.hentVeileder(fnr) } returns SyfoVeileder(null, veilederStatus)
        val forventetStatus = if (veilederStatus == SyfoVeilederStatus.MANGLER_TILGANG) 403 else 502

        val result =
            mockMvc
                .perform(
                    post("/rest/oppfolging/sykefravaeroppfolging/veileder")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(OkHttpUtils.objectMapper.writeValueAsString(request)),
                ).andExpect(status().`is`(forventetStatus))
                .andExpect(jsonPath("$.status").value(forventetStatus))
                .andExpect(jsonPath("$.detail").isNotEmpty)
                .andReturn()

        assertThat(result.response.contentType).startsWith("application/problem+json")
        assertThat(result.response.contentAsString).doesNotContain(fnr.get(), "Test Veileder")
    }

    @Test
    fun `OpenAPI inkluderer veileder og delstatuser uten å eksponere ident`() {
        val schemas = ModelConverters.getInstance().readAll(SykefravaerOppfolgingDTO::class.java)

        assertThat(schemas.getValue("SykefravaerOppfolgingDTO").properties).containsKey("syfoVeileder")
        assertThat(schemas.getValue("SyfoVeileder").properties.keys).containsExactlyInAnyOrder("navn", "status")
        assertThat(
            schemas.getValue("SyfoVeilederStatus").enum,
        ).containsExactlyInAnyOrder("FUNNET", "IKKE_TILDELT", "MANGLER_TILGANG", "FEIL")
    }

    private fun tillatOppslag() {
        every { tilgang.check(any()) } returns tilgang
        every { tilgang.get(any<Audit.AuditDescriptor<Any>>(), any<() -> Any>()) } answers { secondArg<() -> Any>()() }
    }
}
