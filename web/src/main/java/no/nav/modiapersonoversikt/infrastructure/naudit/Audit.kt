package no.nav.modiapersonoversikt.infrastructure.naudit

import net.logstash.logback.marker.Markers
import no.nav.modiapersonoversikt.infrastructure.AuthContextUtils
import no.nav.modiapersonoversikt.infrastructure.naudit.AuditIdentifier.DENY_REASON
import no.nav.modiapersonoversikt.infrastructure.naudit.AuditIdentifier.FAIL_REASON
import no.nav.personoversikt.common.logging.Logging
import org.slf4j.Marker
import org.springframework.http.ResponseEntity

private val accessLogResources =
    setOf(
        AuditResources.Person.Personalia,
        AuditResources.Person.Henvendelse.Les,
        AuditResources.Person.Saker,
        AuditResources.Person.Dokumenter,
        AuditResources.Person.arbeidsOppfolging,
        AuditResources.Person.oppfolging14aVedtak,
        AuditResources.Person.sykefravaerOppfolging,
        AuditResources.Person.oppslagArbeidssoekerregisteret,
        AuditResources.Person.Sykepenger,
        AuditResources.Person.SpokelseSykepenger,
        AuditResources.Person.Tiltakspenger,
        AuditResources.Person.Pensjon,
        AuditResources.Person.Foreldrepenger,
        AuditResources.Person.ArbeidsavklaringsPenger,
        AuditResources.Person.Dagpenger,
        AuditResources.Person.Utbetalinger,
        AuditResources.Person.Varsler,
        AuditResources.Person.YtelserOgKontrakter,
        AuditResources.Person.GsakSaker,
        AuditResources.Person.Oppfolging,
    )

val cefLogger =
    ArchSightCEFLogger(
        CEFLoggerConfig(
            applicationName = "modia",
            logName = "personoversikt",
            filter = { it.action == Audit.Action.READ && it.resource in accessLogResources },
        ),
    )

class Audit {
    open class AuditResource(
        val resource: String,
    )

    enum class Action {
        CREATE,
        READ,
        UPDATE,
        DELETE,
    }

    interface AuditDescriptor<T> {
        fun log(resource: T)

        fun denied(reason: String)

        fun failed(exception: Throwable)

        fun Throwable.getFailureReason(): String = this.message ?: this.toString()
    }

    internal class WithDataDescriptor<T>(
        private val action: Action,
        private val resourceType: AuditResource,
        private val extractIdentifiers: (T?) -> List<Pair<AuditIdentifier, String?>>,
    ) : AuditDescriptor<T> {
        override fun log(resource: T) {
            val identifiers = extractIdentifiers(resource).toTypedArray()
            logInternal(action, resourceType, identifiers, hasResponseData(resource))
        }

        override fun denied(reason: String) {
            val identifiers = extractIdentifiers(null).toTypedArray().plus(DENY_REASON to reason)
            logInternal(action, resourceType, identifiers, false)
        }

        override fun failed(exception: Throwable) {
            val identifiers = extractIdentifiers(null).toTypedArray().plus(FAIL_REASON to exception.getFailureReason())
            logInternal(action, resourceType, identifiers, false)
        }
    }

    internal class NoopDescriptor<T> : AuditDescriptor<T> {
        override fun log(resource: T) {}

        override fun denied(reason: String) {}

        override fun failed(exception: Throwable) {}
    }

    internal class NothingDescriptor(
        private val action: Action,
        private val resourceType: AuditResource,
        private val identifiers: Array<Pair<AuditIdentifier, String?>>,
    ) : AuditDescriptor<Any?> {
        override fun log(resource: Any?) {
            logInternal(action, resourceType, identifiers, hasResponseData(resource))
        }

        override fun denied(reason: String) {
            logInternal(action, resourceType, identifiers.plus(DENY_REASON to reason), false)
        }

        override fun failed(exception: Throwable) {
            logInternal(action, resourceType, identifiers.plus(FAIL_REASON to exception.getFailureReason()), false)
        }
    }

    companion object {
        val skipAuditLog: AuditDescriptor<Any> = NoopDescriptor()

        @JvmStatic
        fun <T> skipAuditLog(): AuditDescriptor<T> = NoopDescriptor()

        @JvmStatic
        fun describe(
            action: Action,
            resourceType: AuditResource,
            vararg identifiers: Pair<AuditIdentifier, String?>,
        ): AuditDescriptor<Any?> = NothingDescriptor(action, resourceType, identifiers as Array<Pair<AuditIdentifier, String?>>)

        @JvmStatic
        fun <T> describe(
            action: Action,
            resourceType: AuditResource,
            extractIdentifiers: (T?) -> List<Pair<AuditIdentifier, String?>>,
        ): AuditDescriptor<T> = WithDataDescriptor(action, resourceType, extractIdentifiers)

        val markers: Marker = Markers.aggregate(Logging.TEAM_LOGS_MARKER, Markers.appendEntries(mapOf(Logging.LOGTYPE_KEY to "audit")))

        private fun hasResponseData(result: Any?): Boolean =
            when (result) {
                null, Unit -> false
                is ResponseEntity<*> -> result.statusCode.is2xxSuccessful && hasResponseData(result.body)
                is Collection<*> -> result.isNotEmpty()
                is ByteArray -> result.isNotEmpty()
                else -> true
            }

        private fun logInternal(
            action: Action,
            resourceType: AuditResource,
            identifiers: Array<Pair<AuditIdentifier, String?>>,
            includeInAccessLog: Boolean,
        ) {
            val subject = AuthContextUtils.getIdent()
            val logline =
                listOfNotNull(
                    "action='$action'",
                    subject
                        .map { "subject='$it'" }
                        .orElse(null),
                    "resource='${resourceType.resource}'",
                    *identifiers
                        .map { "${it.first}='${it.second ?: "-"}'" }
                        .toTypedArray(),
                ).joinToString(" ")

            Logging.teamLog.info(markers, logline)
            if (includeInAccessLog) {
                cefLogger.log(CEFEvent(action, resourceType, subject.orElse("-"), identifiers))
            }
        }
    }
}
