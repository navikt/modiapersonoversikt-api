package no.nav.modiapersonoversikt.consumer.syfo

import com.nimbusds.jose.JOSEException
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.oauth2.sdk.ParseException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.nav.common.auth.context.AuthContext
import no.nav.common.auth.context.UserRole
import no.nav.common.client.nom.NomClient
import no.nav.common.client.nom.VeilederNavn
import no.nav.common.client.utils.graphql.GraphqlNoDataException
import no.nav.common.token_client.client.OnBehalfOfTokenClient
import no.nav.common.types.identer.Fnr
import no.nav.common.types.identer.NavIdent
import no.nav.modiapersonoversikt.config.interceptor.InterceptorConfig
import no.nav.modiapersonoversikt.infrastructure.AuthContextUtils
import no.nav.modiapersonoversikt.service.unleash.Feature
import no.nav.personoversikt.common.logging.TjenestekallLogger
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

internal class SyfoServiceTest {
    private val fnr = Fnr("00000000001")
    private val ident = NavIdent("Z999999")
    private val client = mockk<SyfoClient>()
    private val nom = mockk<NomClient>()
    private val logger = mockk<TjenestekallLogger>(relaxed = true)
    private val service = SyfoServiceImpl(client, nom, logger)

    @Test
    fun `returnerer bare navn fra Nom`() {
        every { client.hentTildeltVeileder(fnr) } returns ident
        every { nom.finnNavn(ident) } returns navn()

        assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder("Test Veileder", SyfoVeilederStatus.FUNNET))
    }

    @Test
    fun `ingen tildeling starter ikke navneoppslag`() {
        every { client.hentTildeltVeileder(fnr) } returns null

        assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.IKKE_TILDELT))
        verify(exactly = 0) { nom.finnNavn(any<NavIdent>()) }
    }

    @Test
    fun `Syfo-avslag starter ikke navneoppslag`() {
        every { client.hentTildeltVeileder(fnr) } throws SyfoTilgangException()

        assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.MANGLER_TILGANG))
        verify(exactly = 0) { nom.finnNavn(any<NavIdent>()) }
        verify { logger.warn(any(), match { it["httpStatus"] == 403 }, any(), null) }
    }

    @Test
    fun `Syfo-feil blir eksplisitt status uten navneoppslag`() {
        every { client.hentTildeltVeileder(fnr) } throws SyfoOppslagException("Syfo", 503)

        assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.FEIL))
        verify { logger.error(any(), match { it["system"] == "Syfo" && it["httpStatus"] == 503 }, any(), null) }
    }

    @Test
    fun `kjente Nom-feil gir FEIL uten å logge exception-innhold`() {
        every { client.hentTildeltVeileder(fnr) } returns ident
        val sensitive = "Test Veileder ${fnr.get()}"
        listOf(
            IOException(sensitive),
            IllegalStateException(sensitive),
            RuntimeException(sensitive),
            GraphqlNoDataException(sensitive),
            ParseException(sensitive),
            JOSEException(sensitive),
        ).forEach { exception ->
            every { nom.finnNavn(ident) } throws exception
            assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.FEIL))
        }
        verify(exactly = 6) {
            logger.error(
                match { !it.contains(sensitive) },
                match { it["system"] == "Nom" && !it.toString().contains(sensitive) },
                any(),
                null,
            )
        }
    }

    @Test
    fun `tildelt ident uten navn er feil og ikke manglende tildeling`() {
        every { client.hentTildeltVeileder(fnr) } returns ident
        every { nom.finnNavn(ident) } returns navn().setFornavn(" ")

        assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.FEIL))
    }

    @Test
    fun `navn for feil ident skal ikke returneres`() {
        every { client.hentTildeltVeileder(fnr) } returns ident
        every { nom.finnNavn(ident) } returns navn().setNavIdent(NavIdent("Z999998"))

        assertThat(service.hentVeileder(fnr)).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.FEIL))
    }

    @Test
    fun `programmeringsfeil fra Nom blir ikke skjult som downstream-feil`() {
        every { client.hentTildeltVeileder(fnr) } returns ident
        every { nom.finnNavn(ident) } throws NullPointerException("programmeringsfeil")

        assertThrows(NullPointerException::class.java) { service.hentVeileder(fnr) }
    }

    @Test
    fun `konfigurert OBO bruker Syfo-scope og gir FEIL ved tokenutvekslingsfeil`() {
        val subject = AuthContext(UserRole.INTERN, PlainJWT(JWTClaimsSet.Builder().subject(ident.get()).build()))
        val tokenProvider = mockk<OnBehalfOfTokenClient>()
        every { tokenProvider.exchangeOnBehalfOfToken(any(), any()) } throws RuntimeException("test-token")

        withConfiguredService(tokenProvider) { configuredService ->
            val result = AuthContextUtils.withContext(subject) { configuredService.hentVeileder(fnr) }
            assertThat(result).isEqualTo(SyfoVeileder(null, SyfoVeilederStatus.FEIL))
        }

        verify(exactly = 1) {
            tokenProvider.exchangeOnBehalfOfToken("api://dev-gcp.teamsykefravr.syfooversiktsrv/.default", subject.idToken.serialize())
        }
        verify(exactly = 0) { nom.finnNavn(any<NavIdent>()) }
        verify { logger.error(any(), match { it["system"] == "Entra ID" }, any(), null) }
    }

    @Test
    fun `konfigurert OBO skjuler ikke manglende autentiseringskontekst`() {
        val tokenProvider = mockk<OnBehalfOfTokenClient>()
        withConfiguredService(tokenProvider) { configuredService ->
            assertThrows(IllegalStateException::class.java) {
                AuthContextUtils.withContext(null) { configuredService.hentVeileder(fnr) }
            }
        }
        verify(exactly = 0) { tokenProvider.exchangeOnBehalfOfToken(any(), any()) }
    }

    private fun withConfiguredService(
        tokenProvider: OnBehalfOfTokenClient,
        block: (SyfoService) -> Unit,
    ) {
        val properties =
            mapOf(
                "SYFO_SCOPE" to "dev-gcp:teamsykefravr:syfooversiktsrv",
                "SYFO_URL" to "https://example.invalid/api",
                "NAIS_APP_NAME" to "modiapersonoversikt-api",
            )
        val original = properties.keys.associateWith(System::getProperty)
        try {
            properties.forEach(System::setProperty)
            block(
                SyfoConfig().syfoService(
                    tokenProvider,
                    nom,
                    InterceptorConfig().tjenestekallLoggingInterceptorFactory(
                        mockk { every { isEnabled(Feature.LOG_REQUEST_BODY) } returns false },
                        logger,
                    ),
                    logger,
                ),
            )
        } finally {
            original.forEach { (name, value) ->
                if (value == null) System.clearProperty(name) else System.setProperty(name, value)
            }
        }
    }

    private fun navn(): VeilederNavn =
        VeilederNavn()
            .setNavIdent(ident)
            .setFornavn("Test")
            .setEtternavn("Veileder")
            .setVisningsNavn("Test Veileder")
}
