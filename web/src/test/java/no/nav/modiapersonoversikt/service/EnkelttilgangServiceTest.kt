package no.nav.modiapersonoversikt.service

import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.nav.common.auth.context.AuthContext
import no.nav.common.auth.context.UserRole
import no.nav.common.types.identer.NavIdent
import no.nav.modiapersonoversikt.consumer.tilgangsmaskinen.EnkelttilgangClient
import no.nav.modiapersonoversikt.consumer.tilgangsmaskinen.EnkelttilgangResultat
import no.nav.modiapersonoversikt.consumer.tilgangsmaskinen.Overstyrbarhet
import no.nav.modiapersonoversikt.infrastructure.AuthContextUtils
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.DenyCauseCode
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Tilgangskontroll
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.TilgangskontrollInstance
import no.nav.modiapersonoversikt.rest.EnkelttilgangController
import no.nav.modiapersonoversikt.service.azure.AzureADService
import no.nav.modiapersonoversikt.utils.TestUtils
import no.nav.personoversikt.common.kabac.Decision
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType.APPLICATION_JSON
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class EnkelttilgangServiceTest {
    private val client = mockk<EnkelttilgangClient>()
    private val tilgang = mockk<Tilgangskontroll>()
    private val instance = mockk<TilgangskontrollInstance>()
    private val azure = mockk<AzureADService>()
    private val service = EnkelttilgangService(client, tilgang, azure)
    private val mvc = MockMvcBuilders.standaloneSetup(EnkelttilgangController(service)).build()
    private val brukerId = "00000000001"
    private val ident = NavIdent("Z999999")
    private val auth = AuthContext(UserRole.INTERN, PlainJWT(JWTClaimsSet.Builder().subject(ident.get()).build()))
    private val request = EnkelttilgangRequest(brukerId, "  Syntetisk begrunnelse  ", EnkelttilgangVarighet("tre-dager"))

    @BeforeEach
    fun setup() {
        service.clock = Clock.fixed(Instant.parse("2026-10-31T23:30:00Z"), ZoneId.of("Europe/Oslo"))
        every { tilgang.check(any()) } returns instance
        every { instance.getDecision() } returns Decision.Permit()
        every { azure.hentRollerForVeileder(ident) } returns listOf("pilot")
        every { client.overstyrbarhet(brukerId) } returns Overstyrbarhet.OVERSTYRBAR
        every { client.opprett(any(), any(), any()) } returns EnkelttilgangResultat("opprettet")
    }

    private fun authenticated(block: () -> Unit) {
        TestUtils.withEnv("ENKELTTILGANG_GRUPPE_ID", "pilot") {
            AuthContextUtils.withContext(auth, block)
        }
    }

    @Test
    fun `direkte kall uten pilotrettighet avvises før opprettelse`() =
        authenticated {
            every { azure.hentRollerForVeileder(ident) } returns emptyList()
            assertThat(
                mvc
                    .perform(postRequest())
                    .andReturn()
                    .response.status,
            ).isEqualTo(403)
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    @Test
    fun `direkte kall uten tilgang til Modia avvises`() =
        authenticated {
            every { instance.getDecision() } returns Decision.Deny("Avvist", DenyCauseCode.AD_ROLLE)
            assertThat(
                mvc
                    .perform(postRequest())
                    .andReturn()
                    .response.status,
            ).isEqualTo(403)
            verify(exactly = 0) { client.overstyrbarhet(any()) }
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    @Test
    fun `ikke overstyrbart avslag avviser opprettelse`() =
        authenticated {
            every { client.overstyrbarhet(brukerId) } returns Overstyrbarhet.IKKE_OVERSTYRBAR
            assertThat(
                mvc
                    .perform(postRequest())
                    .andReturn()
                    .response.status,
            ).isEqualTo(403)
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    @Test
    fun `uavklart sjekk før innsending gir teknisk feil uten opprettelsesforsøk`() =
        authenticated {
            every { client.overstyrbarhet(brukerId) } returns Overstyrbarhet.UAVKLART
            mvc
                .perform(postRequest())
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("teknisk-feil"))
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    @Test
    fun `uavklart sjekk ved henting av søkerettighet gir tjenestefeil`() =
        authenticated {
            every { client.overstyrbarhet(brukerId) } returns Overstyrbarhet.UAVKLART
            mvc
                .perform(
                    post("/rest/tilgang/enkelttilgang/status")
                        .contentType(APPLICATION_JSON)
                        .header("X-Modia-Enkelttilgang", "1")
                        .content("""{"fnr":"$brukerId"}"""),
                ).andExpect(status().isServiceUnavailable)
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    @Test
    fun `krever egendefinert header og JSON på direkte kall`() =
        authenticated {
            assertThat(
                mvc
                    .perform(post("/rest/tilgang/enkelttilgang").contentType(APPLICATION_JSON).content("{}"))
                    .andReturn()
                    .response.status,
            ).isEqualTo(404)
            assertThat(
                mvc
                    .perform(post("/rest/tilgang/enkelttilgang").header("X-Modia-Enkelttilgang", "1").content("{}"))
                    .andReturn()
                    .response.status,
            ).isEqualTo(415)
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    @Test
    fun `opprettelse bruker trimmet begrunnelse og Oslo dato pluss tre dager`() =
        authenticated {
            assertThat(service.opprett(request).status).isEqualTo("opprettet")
            verify(exactly = 1) { client.opprett(brukerId, "Syntetisk begrunnelse", LocalDate.of(2026, 11, 4)) }
        }

    @Test
    fun `validerer dato inklusive tre kalendermåneder og avviser dato i dag`() {
        for ((dato, gyldig) in listOf(
            "2026-11-01" to false,
            "2026-11-02" to true,
            "2027-02-01" to true,
            "2027-02-02" to false,
            "2026-11-31" to false,
            "2026-11-02T00:00:00Z" to false,
        )) {
            val feil = service.valider(request.copy(varighet = EnkelttilgangVarighet("egendefinert", dato))).second
            assertThat("dato" !in feil).describedAs(dato).isEqualTo(gyldig)
        }
        assertThat(service.valider(request.copy(varighet = EnkelttilgangVarighet("ut-dagen"))).first).isEqualTo(LocalDate.of(2026, 11, 1))
    }

    @Test
    fun `ugyldig begrunnelse og varighet gir feltfeil uten opprettelse`() =
        authenticated {
            assertThat(service.opprett(request.copy(begrunnelse = " \t ", varighet = null)))
                .isEqualTo(EnkelttilgangResultat("valideringsfeil", listOf("begrunnelse", "varighet")))
            for (lengde in listOf(9, 10, 255, 256)) {
                val feil = service.valider(request.copy(begrunnelse = "  " + "x".repeat(lengde) + " ")).second
                assertThat("begrunnelse" !in feil).isEqualTo(lengde in 10..255)
            }
            verify(exactly = 0) { client.opprett(any(), any(), any()) }
        }

    private fun postRequest() =
        post("/rest/tilgang/enkelttilgang")
            .contentType(APPLICATION_JSON)
            .header("X-Modia-Enkelttilgang", "1")
            .content("""{"brukerId":"$brukerId","begrunnelse":"Syntetisk begrunnelse","varighet":{"type":"ut-dagen"}}""")
}
