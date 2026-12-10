package no.nav.modiapersonoversikt.consumer.tilgangsmaskinen

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.slf4j.LoggerFactory
import java.io.IOException
import java.time.LocalDate

enum class Overstyrbarhet {
    OVERSTYRBAR,
    IKKE_OVERSTYRBAR,
    UAVKLART,
}

data class EnkelttilgangResultat(
    val status: String,
    val felter: List<String> = emptyList(),
)

class EnkelttilgangClient(
    private val url: String,
    private val client: OkHttpClient,
    private val mapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun overstyrbarhet(brukerId: String): Overstyrbarhet {
        val request =
            Request
                .Builder()
                .url("$url/api/v1/komplett")
                .post(mapper.writeValueAsString(brukerId).toRequestBody(JSON))
                .build()
        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    204 -> Overstyrbarhet.IKKE_OVERSTYRBAR
                    403 -> {
                        val body = response.body?.string()?.let(mapper::readTree)
                        when {
                            body?.get("kanOverstyres")?.isBoolean != true -> Overstyrbarhet.UAVKLART
                            body["kanOverstyres"].booleanValue() -> Overstyrbarhet.OVERSTYRBAR
                            else -> Overstyrbarhet.IKKE_OVERSTYRBAR
                        }
                    }
                    else -> {
                        log.warn("Uventet status ved kontroll av overstyrbarhet: {}", response.code)
                        Overstyrbarhet.UAVKLART
                    }
                }
            }
        } catch (_: IOException) {
            log.warn("Kunne ikke kontrollere overstyrbarhet")
            Overstyrbarhet.UAVKLART
        }
    }

    fun opprett(
        brukerId: String,
        begrunnelse: String,
        gyldigtil: LocalDate,
    ): EnkelttilgangResultat {
        val payload = mapOf("brukerId" to brukerId, "begrunnelse" to begrunnelse, "gyldigtil" to gyldigtil.toString())
        val jsonBody = mapper.writeValueAsString(payload).toRequestBody(JSON)
        val body =
            object : RequestBody() {
                override fun contentType() = jsonBody.contentType()

                override fun contentLength() = jsonBody.contentLength()

                override fun isOneShot() = true

                override fun writeTo(sink: BufferedSink) = jsonBody.writeTo(sink)
            }
        val request =
            Request
                .Builder()
                .url("$url/api/v1/overstyr")
                .post(body)
                .build()
        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    204 -> EnkelttilgangResultat("opprettet")
                    400 -> valideringsfeil(response.body?.string())
                    401, 403 -> EnkelttilgangResultat("teknisk-feil")
                    else -> {
                        log.warn("Uavklart resultat ved opprettelse av enkelttilgang, HTTP {}", response.code)
                        EnkelttilgangResultat("ukjent")
                    }
                }
            }
        } catch (_: IOException) {
            log.warn("Uavklart resultat ved opprettelse av enkelttilgang")
            EnkelttilgangResultat("ukjent")
        }
    }

    private fun valideringsfeil(body: String?): EnkelttilgangResultat {
        val json =
            try {
                body?.let(mapper::readTree)
            } catch (_: JsonProcessingException) {
                log.warn("Ugyldig valideringssvar fra Tilgangsmaskinen")
                null
            }
        val felter =
            json
                ?.get("feil")
                ?.takeIf { it.isArray }
                ?.mapNotNull {
                    when (it.get("felt")?.textValue()) {
                        "begrunnelse" -> "begrunnelse"
                        "gyldigtil" -> "dato"
                        else -> null
                    }
                }?.distinct()
                .orEmpty()
        return if (felter.isNotEmpty()) {
            EnkelttilgangResultat("valideringsfeil", felter)
        } else {
            log.warn("Valideringssvar uten kjente felt fra Tilgangsmaskinen")
            EnkelttilgangResultat("ukjent")
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
