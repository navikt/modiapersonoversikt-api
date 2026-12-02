package no.nav.modiapersonoversikt.infrastructure.naudit

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import no.nav.common.utils.fn.UnsafeRunnable
import no.nav.modiapersonoversikt.testutils.AuthContextTestUtils
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AuditTest {
    private val logger = LoggerFactory.getLogger("AuditLogger") as Logger
    private val appender = ListAppender<ILoggingEvent>()
    private var additive = true

    @BeforeEach
    fun captureAudit() {
        additive = logger.isAdditive
        logger.isAdditive = false
        appender.context = logger.loggerContext
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun restoreLogger() {
        logger.detachAppender(appender)
        appender.stop()
        logger.isAdditive = additive
    }

    @Test
    fun `logs returned personal data and documents once per descriptor`() =
        withEmployee {
            listOf(
                AuditResources.Person.Personalia,
                AuditResources.Person.Dokumenter,
                AuditResources.Person.Henvendelse.Les,
                AuditResources.Person.Utbetalinger,
            ).forEach { resource ->
                descriptor(resource).log(ResponseEntity.ok("test-data"))
            }
            assertEquals(4, appender.list.size)
            assertTrue(appender.list.all { it.formattedMessage.contains("suid=Z999999") })
            assertTrue(appender.list.all { it.formattedMessage.contains("duid=test-person") })
        }

    @Test
    fun `denied and failed lookups do not become access events`() =
        withEmployee {
            val fixed = descriptor(AuditResources.Person.Personalia)
            val extracted =
                Audit.describe<String>(Audit.Action.READ, AuditResources.Person.Personalia) {
                    listOf(AuditIdentifier.FNR to "test-person")
                }
            fixed.denied("denied")
            fixed.failed(IllegalStateException("failed"))
            extracted.denied("denied")
            extracted.failed(IllegalStateException("failed"))
            assertTrue(appender.list.isEmpty())
        }

    @Test
    fun `access checks search results internal lookups and writes are excluded`() =
        withEmployee {
            listOf(
                AuditResources.Person.Tilgang,
                AuditResources.Person.EnhetTrace,
                AuditResources.Personsok.Resultat,
                AuditResources.Saksbehandler.Enheter,
                AuditResources.Person.Oppfolging,
            ).forEach { descriptor(it).log("test-data") }
            Audit
                .describe(
                    Audit.Action.CREATE,
                    AuditResources.Person.Henvendelse.Opprettet,
                    AuditIdentifier.FNR to "test-person",
                ).log("test-data")
            assertTrue(appender.list.isEmpty())
        }

    @Test
    fun `error responses and responses without data are not logged as access`() =
        withEmployee {
            val audit = descriptor(AuditResources.Person.Dokumenter)
            audit.log(ResponseEntity.status(403).body("error"))
            audit.log(ResponseEntity.status(500).body("error"))
            audit.log(ResponseEntity.noContent().build<String>())
            audit.log(ResponseEntity.ok(byteArrayOf()))
            audit.log(null)
            audit.log(Unit)
            audit.log(emptyList<String>())
            assertTrue(appender.list.isEmpty())
        }

    private fun descriptor(resource: Audit.AuditResource): Audit.AuditDescriptor<Any?> =
        Audit.describe(Audit.Action.READ, resource, AuditIdentifier.FNR to "test-person")

    private fun withEmployee(block: () -> Unit) = AuthContextTestUtils.withIdent("Z999999", UnsafeRunnable(block))
}
