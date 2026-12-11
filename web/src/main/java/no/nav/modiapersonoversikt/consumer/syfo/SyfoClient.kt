package no.nav.modiapersonoversikt.consumer.syfo

import com.fasterxml.jackson.module.kotlin.readValue
import no.nav.common.types.identer.Fnr
import no.nav.common.types.identer.NavIdent
import no.nav.modiapersonoversikt.config.AppConstants
import no.nav.modiapersonoversikt.infrastructure.http.OkHttpUtils
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

interface SyfoClient {
    fun hentTildeltVeileder(fnr: Fnr): NavIdent?
}

class SyfoClientImpl(
    private val url: String,
    private val client: OkHttpClient,
    private val consumerId: String = AppConstants.APP_NAME,
) : SyfoClient {
    override fun hentTildeltVeileder(fnr: Fnr): NavIdent? {
        val request =
            Request
                .Builder()
                .url("${url.trimEnd('/')}/v2/persontildeling/personer/single")
                .header("nav-personident", fnr.get())
                .header("Nav-Consumer-Id", consumerId)
                .build()

        try {
            return client.newCall(request).execute().use { response ->
                when (response.code) {
                    204 -> null
                    403 -> throw SyfoTilgangException()
                    200 -> {
                        val body = response.body.string().takeIf { it.isNotBlank() } ?: throw SyfoOppslagException("Syfo")
                        val tildeling = OkHttpUtils.objectMapper.readValue<SyfoTildeling?>(body) ?: throw SyfoOppslagException("Syfo")
                        if (tildeling.personident.value != fnr.get()) {
                            throw SyfoOppslagException("Syfo")
                        }
                        tildeling.tildeltVeilederident?.let { ident ->
                            if (!ident.matches(Regex("[A-Z][0-9]{6}"))) {
                                throw SyfoOppslagException("Syfo")
                            }
                            NavIdent(ident)
                        }
                    }

                    else -> throw SyfoOppslagException("Syfo", response.code)
                }
            }
        } catch (e: IOException) {
            throw SyfoOppslagException("Syfo")
        }
    }

    private data class PersonIdentValue(
        val value: String,
    )

    private data class SyfoTildeling(
        val personident: PersonIdentValue,
        val tildeltVeilederident: String? = null,
    )
}

class SyfoTilgangException : RuntimeException("Ikke tilgang til syfo-veileder")

class SyfoOppslagException(
    val system: String,
    val httpStatus: Int? = null,
) : RuntimeException("Kunne ikke hente syfo-veileder")
