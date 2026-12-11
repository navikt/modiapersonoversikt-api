package no.nav.modiapersonoversikt.consumer.syfo

import com.nimbusds.jose.JOSEException
import com.nimbusds.oauth2.sdk.ParseException
import io.swagger.v3.oas.annotations.media.Schema
import no.nav.common.client.nom.NomClient
import no.nav.common.client.utils.graphql.GraphqlNoDataException
import no.nav.common.types.identer.Fnr
import no.nav.common.types.identer.NavIdent
import no.nav.modiapersonoversikt.infrastructure.http.getCallId
import no.nav.personoversikt.common.logging.TjenestekallLogger
import java.io.IOException

interface SyfoService {
    fun hentVeileder(fnr: Fnr): SyfoVeileder
}

@Schema(enumAsRef = true)
enum class SyfoVeilederStatus {
    FUNNET,
    IKKE_TILDELT,
    MANGLER_TILGANG,
    FEIL,
}

data class SyfoVeileder(
    val navn: String?,
    val status: SyfoVeilederStatus,
)

class SyfoServiceImpl(
    private val syfoClient: SyfoClient,
    private val nomClient: NomClient,
    private val tjenestekallLogger: TjenestekallLogger,
) : SyfoService {
    override fun hentVeileder(fnr: Fnr): SyfoVeileder =
        try {
            val ident = syfoClient.hentTildeltVeileder(fnr)
            if (ident == null) {
                SyfoVeileder(null, SyfoVeilederStatus.IKKE_TILDELT)
            } else {
                SyfoVeileder(hentNavn(ident), SyfoVeilederStatus.FUNNET)
            }
        } catch (e: SyfoTilgangException) {
            tjenestekallLogger.warn(
                "Ikke tilgang til syfo-veileder: ${getCallId()}",
                fields = mapOf("system" to "Syfo", "httpStatus" to 403),
            )
            SyfoVeileder(null, SyfoVeilederStatus.MANGLER_TILGANG)
        } catch (e: SyfoOppslagException) {
            tjenestekallLogger.error(
                "Kunne ikke hente syfo-veileder: ${getCallId()}",
                fields = mapOf("system" to e.system, "httpStatus" to e.httpStatus),
            )
            SyfoVeileder(null, SyfoVeilederStatus.FEIL)
        }

    private fun hentNavn(ident: NavIdent): String {
        val veileder =
            try {
                nomClient.finnNavn(ident)
            } catch (e: IOException) {
                throw SyfoOppslagException("Nom")
            } catch (e: ParseException) {
                throw SyfoOppslagException("Nom")
            } catch (e: JOSEException) {
                throw SyfoOppslagException("Nom")
            } catch (e: GraphqlNoDataException) {
                throw SyfoOppslagException("Nom")
            } catch (e: IllegalStateException) {
                throw SyfoOppslagException("Nom")
            } catch (e: RuntimeException) {
                // nav-common bruker vanlig RuntimeException for HTTP- og tokenfeil.
                if (e.javaClass != RuntimeException::class.java) throw e
                throw SyfoOppslagException("Nom")
            }
        val fornavn = veileder?.fornavn?.trim()
        val etternavn = veileder?.etternavn?.trim()
        if (veileder?.navIdent != ident || fornavn.isNullOrBlank() || etternavn.isNullOrBlank()) {
            throw SyfoOppslagException("Nom")
        }
        return "$fornavn $etternavn"
    }
}
