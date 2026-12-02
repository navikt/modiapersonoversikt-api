package no.nav.modiapersonoversikt.consumer.syfo

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import no.nav.common.types.identer.Fnr
import no.nav.common.types.identer.NavIdent
import no.nav.modiapersonoversikt.infrastructure.http.AuthorizationInterceptor
import no.nav.modiapersonoversikt.infrastructure.http.XCorrelationIdInterceptor
import okhttp3.OkHttpClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class SyfoClientTest {
    companion object {
        @JvmField
        @RegisterExtension
        val wiremock = WireMockExtension.newInstance().build()

        private const val PATH = "/api/v2/persontildeling/personer/single"
        private val fnr = Fnr("00000000001")
    }

    private val client =
        SyfoClientImpl(
            "${wiremock.baseUrl()}/api/",
            OkHttpClient
                .Builder()
                .addInterceptor(XCorrelationIdInterceptor())
                .addInterceptor(AuthorizationInterceptor { "test-obo-token" })
                .build(),
            consumerId = "test-consumer",
        )

    @Test
    fun `henter tildelt veileder med personident-header og OBO`() {
        svar(200, """{"personident":{"value":"${fnr.get()}"},"tildeltVeilederident":"Z999999","tildeltEnhet":"9999"}""")

        assertThat(client.hentTildeltVeileder(fnr)).isEqualTo(NavIdent("Z999999"))
        wiremock.verify(
            getRequestedFor(urlEqualTo(PATH))
                .withHeader("nav-personident", equalTo(fnr.get()))
                .withHeader("Authorization", equalTo("Bearer test-obo-token"))
                .withHeader("Nav-Consumer-Id", equalTo("test-consumer")),
        )
        assertThat(
            wiremock.allServeEvents
                .single()
                .request
                .getHeader("X-Correlation-ID"),
        ).isNotBlank()
    }

    @Test
    fun `204 betyr ingen tildeling`() {
        svar(204, "")
        assertThat(client.hentTildeltVeileder(fnr)).isNull()
    }

    @Test
    fun `null veilederident betyr ingen tildeling`() {
        svar(200, """{"personident":{"value":"${fnr.get()}"},"tildeltVeilederident":null}""")
        assertThat(client.hentTildeltVeileder(fnr)).isNull()
    }

    @Test
    fun `403 betyr tilgangsavslag`() {
        svar(403, "ikke tilgang")
        assertThrows(SyfoTilgangException::class.java) { client.hentTildeltVeileder(fnr) }
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 404, 500, 503])
    fun `andre HTTP-feil er ikke manglende tildeling`(status: Int) {
        svar(status, "feil")
        val feil = assertThrows(SyfoOppslagException::class.java) { client.hentTildeltVeileder(fnr) }
        assertThat(feil.httpStatus).isEqualTo(status)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "null", "{}", "{", """{"personident":{"value":"00000000002"}}"""])
    fun `tom ugyldig eller feil persons respons gir oppslagsfeil`(body: String) {
        svar(200, body)
        val feil = assertThrows(SyfoOppslagException::class.java) { client.hentTildeltVeileder(fnr) }
        assertThat(feil.message).doesNotContain(fnr.get(), body.takeIf { it.isNotEmpty() } ?: "personident")
        assertThat(feil.cause).isNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "ugyldig", "Z1234567"])
    fun `ugyldig tildelt ident gir oppslagsfeil`(ident: String) {
        svar(200, """{"personident":{"value":"${fnr.get()}"},"tildeltVeilederident":"$ident"}""")
        assertThrows(SyfoOppslagException::class.java) { client.hentTildeltVeileder(fnr) }
    }

    private fun svar(
        status: Int,
        body: String,
    ) {
        wiremock.stubFor(
            get(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)),
        )
    }
}
