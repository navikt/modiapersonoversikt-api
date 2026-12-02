package no.nav.modiapersonoversikt.consumer.syfo

import com.nimbusds.jose.JOSEException
import com.nimbusds.oauth2.sdk.ParseException
import no.nav.common.client.nom.NomClient
import no.nav.common.rest.client.RestClient
import no.nav.common.token_client.client.OnBehalfOfTokenClient
import no.nav.common.utils.EnvironmentUtils.getRequiredProperty
import no.nav.modiapersonoversikt.config.interceptor.TjenestekallLoggingInterceptorFactory
import no.nav.modiapersonoversikt.infrastructure.AuthContextUtils
import no.nav.modiapersonoversikt.infrastructure.http.AuthorizationInterceptor
import no.nav.modiapersonoversikt.infrastructure.http.XCorrelationIdInterceptor
import no.nav.modiapersonoversikt.utils.BoundedOnBehalfOfTokenClient
import no.nav.modiapersonoversikt.utils.DownstreamApi
import no.nav.modiapersonoversikt.utils.bindTo
import no.nav.personoversikt.common.logging.TjenestekallLogger
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import java.io.IOException

@Configuration
@Profile("!local")
open class SyfoConfig {
    private val scope = DownstreamApi.parse(getRequiredProperty("SYFO_SCOPE"))
    private val url = getRequiredProperty("SYFO_URL")

    @Bean
    open fun syfoService(
        tokenProvider: OnBehalfOfTokenClient,
        nomClient: NomClient,
        tjenestekallLoggingInterceptorFactory: TjenestekallLoggingInterceptorFactory,
        tjenestekallLogger: TjenestekallLogger,
    ): SyfoService {
        require(url.startsWith("https://")) { "SYFO_URL må bruke HTTPS" }
        val oboTokenProvider = tokenProvider.bindTo(scope)
        val client =
            RestClient
                .baseClient()
                .newBuilder()
                .followRedirects(false)
                .addInterceptor(XCorrelationIdInterceptor())
                .addInterceptor(
                    tjenestekallLoggingInterceptorFactory("Syfo") { request ->
                        requireNotNull(request.header("X-Correlation-ID"))
                    },
                ).addInterceptor(AuthorizationInterceptor { hentOboToken(oboTokenProvider) })
                .build()
        return SyfoServiceImpl(SyfoClientImpl(url, client), nomClient, tjenestekallLogger)
    }

    private fun hentOboToken(oboTokenProvider: BoundedOnBehalfOfTokenClient): String {
        val token = AuthContextUtils.requireToken()
        return try {
            oboTokenProvider.exchangeOnBehalfOfToken(token)
        } catch (e: IOException) {
            throw SyfoOppslagException("Entra ID")
        } catch (e: ParseException) {
            throw SyfoOppslagException("Entra ID")
        } catch (e: JOSEException) {
            throw SyfoOppslagException("Entra ID")
        } catch (e: java.text.ParseException) {
            throw SyfoOppslagException("Entra ID")
        } catch (e: RuntimeException) {
            // Behold programmerings- og autentiseringsfeil fra andre exception-typer.
            if (e.javaClass != RuntimeException::class.java) throw e
            throw SyfoOppslagException("Entra ID")
        }
    }
}
