package no.nav.modiapersonoversikt.consumer.tilgangsmaskinen

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import no.nav.common.types.identer.Fnr
import no.nav.common.types.identer.NavIdent
import no.nav.personoversikt.common.logging.TjenestekallLogg
import okhttp3.OkHttpClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.LocalDate

class EnkelttilgangClientTest {
    companion object {
        @JvmField
        @RegisterExtension
        val wiremock = WireMockExtension.newInstance().build()
    }

    private val mapper = jacksonObjectMapper()
    private val httpClient =
        OkHttpClient
            .Builder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()
    private val client = EnkelttilgangClient(wiremock.baseUrl(), httpClient, mapper)
    private val brukerId = "00000000001"
    private val avslag =
        """
        {
          "type": "about:blank",
          "title": "AVVIST_GEOGRAFISK",
          "status": 403,
          "instance": "/api/v1/ccf/komplett/Z999999",
          "brukerIdent": "$brukerId",
          "navIdent": "Z999999",
          "begrunnelse": "Syntetisk tilgangsavslag",
          "traceId": "test",
          "kanOverstyres": true
        }
        """.trimIndent()

    private fun opprett() = client.opprett(brukerId, "Syntetisk begrunnelse", LocalDate.of(2026, 12, 1))

    @Test
    fun `kun 204 bekrefter opprettelse og request følger upstreamkontrakten`() {
        wiremock.stubFor(post(urlEqualTo("/api/v1/overstyr")).willReturn(aResponse().withStatus(204)))
        assertThat(opprett().status).isEqualTo("opprettet")
        wiremock.verify(
            1,
            postRequestedFor(urlEqualTo("/api/v1/overstyr"))
                .withRequestBody(
                    equalToJson("""{"brukerId":"$brukerId","begrunnelse":"Syntetisk begrunnelse","gyldigtil":"2026-12-01"}"""),
                ),
        )
    }

    @Test
    fun `proxyfeil og uventede suksesskoder er ukjent uten retry`() {
        for (status in listOf(200, 202, 302, 500, 502, 504)) {
            wiremock.stubFor(post(urlEqualTo("/api/v1/overstyr")).willReturn(aResponse().withStatus(status)))
            assertThat(opprett().status).describedAs("HTTP $status").isEqualTo("ukjent")
        }
        wiremock.verify(6, postRequestedFor(urlEqualTo("/api/v1/overstyr")))
    }

    @Test
    fun `503 med umiddelbar retry sender opprettelse bare en gang`() {
        wiremock.stubFor(
            post(urlEqualTo("/api/v1/overstyr")).willReturn(
                aResponse().withStatus(503).withHeader("Retry-After", "0"),
            ),
        )

        assertThat(opprett().status).isEqualTo("ukjent")
        wiremock.verify(1, postRequestedFor(urlEqualTo("/api/v1/overstyr")))
    }

    @Test
    fun `feltfeil og bekreftet avvisning skilles fra ukjent resultat`() {
        wiremock.stubFor(
            post(urlEqualTo("/api/v1/overstyr")).willReturn(
                aResponse().withStatus(400).withBody("""{"feil":[{"felt":"begrunnelse"},{"felt":"gyldigtil"}]}"""),
            ),
        )
        assertThat(opprett()).isEqualTo(EnkelttilgangResultat("valideringsfeil", listOf("begrunnelse", "dato")))
        wiremock.stubFor(post(urlEqualTo("/api/v1/overstyr")).willReturn(aResponse().withStatus(400).withBody("{}")))
        assertThat(opprett().status).isEqualTo("ukjent")
        wiremock.stubFor(post(urlEqualTo("/api/v1/overstyr")).willReturn(aResponse().withStatus(403)))
        assertThat(opprett().status).isEqualTo("teknisk-feil")
    }

    @Test
    fun `bare eksplisitt boolsk kanOverstyres ved 403 tillater overstyring`() {
        for ((body, expected) in listOf(
            """{"kanOverstyres":true}""" to Overstyrbarhet.OVERSTYRBAR,
            """{"kanOverstyres":false}""" to Overstyrbarhet.IKKE_OVERSTYRBAR,
            """{"kanOverstyres":"true"}""" to Overstyrbarhet.UAVKLART,
            "{}" to Overstyrbarhet.UAVKLART,
        )) {
            wiremock.stubFor(post(urlEqualTo("/api/v1/komplett")).willReturn(aResponse().withStatus(403).withBody(body)))
            assertThat(client.overstyrbarhet(brukerId)).isEqualTo(expected)
        }
    }

    @Test
    fun `tilgangsavslag caches ikke etter at enkelttilgang kan være opprettet på en annen pod`() {
        val sjekk = TilgangsmaskinenImpl(wiremock.baseUrl(), httpClient, TjenestekallLogg, mapper)
        val path = "/api/v1/ccf/komplett/Z999999"
        for (status in listOf(403, 500)) {
            wiremock.stubFor(post(urlEqualTo(path)).willReturn(aResponse().withStatus(status).withBody(avslag)))
            assertThat(sjekk.sjekkTilgang(NavIdent("Z999999"), Fnr(brukerId))?.harTilgang).isFalse()
            wiremock.stubFor(post(urlEqualTo(path)).willReturn(aResponse().withStatus(204)))
            assertThat(sjekk.sjekkTilgang(NavIdent("Z999999"), Fnr(brukerId))?.harTilgang).isTrue()
        }
        wiremock.verify(4, postRequestedFor(urlEqualTo(path)))
    }

    @Test
    fun `tidligere innvilget tilgang vurderes på nytt når enkelttilgangen utløper`() {
        val sjekk = TilgangsmaskinenImpl(wiremock.baseUrl(), httpClient, TjenestekallLogg, mapper)
        val path = "/api/v1/ccf/komplett/Z999999"
        wiremock.stubFor(post(urlEqualTo(path)).willReturn(aResponse().withStatus(204)))
        assertThat(sjekk.sjekkTilgang(NavIdent("Z999999"), Fnr(brukerId))?.harTilgang).isTrue()
        wiremock.stubFor(post(urlEqualTo(path)).willReturn(aResponse().withStatus(403).withBody(avslag)))
        assertThat(sjekk.sjekkTilgang(NavIdent("Z999999"), Fnr(brukerId))?.harTilgang).isFalse()
        wiremock.verify(2, postRequestedFor(urlEqualTo(path)))
    }

    @Test
    fun `feil etter tidligere innvilget tilgang bruker ikke gammel beslutning`() {
        val sjekk = TilgangsmaskinenImpl(wiremock.baseUrl(), httpClient, TjenestekallLogg, mapper)
        val path = "/api/v1/ccf/komplett/Z999999"
        wiremock.stubFor(post(urlEqualTo(path)).willReturn(aResponse().withStatus(204)))
        assertThat(sjekk.sjekkTilgang(NavIdent("Z999999"), Fnr(brukerId))?.harTilgang).isTrue()
        wiremock.stubFor(post(urlEqualTo(path)).willReturn(aResponse().withStatus(500)))
        assertThat(sjekk.sjekkTilgang(NavIdent("Z999999"), Fnr(brukerId))?.harTilgang).isFalse()
        wiremock.verify(2, postRequestedFor(urlEqualTo(path)))
    }
}
