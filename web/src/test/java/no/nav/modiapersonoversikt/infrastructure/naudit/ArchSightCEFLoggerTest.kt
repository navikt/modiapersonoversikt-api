package no.nav.modiapersonoversikt.infrastructure.naudit

import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class ArchSightCEFLoggerTest {
    private val cefHeader: String = "CEF:0|modia|personoversikt|1.0|audit:access|SporingsLogger|INFO|end=%s"
    private val logger = ArchSightCEFLogger(CEFLoggerConfig(applicationName = "modia", logName = "personoversikt"))

    @Test
    fun `standard CEF-format`() {
        val time = Instant.now().toEpochMilli()
        val expected =
            String.format(
                "$cefHeader act=READ suid=Z999999 requestContext=person.personalia sproc=test-call " +
                    "msg=Oppslag i Modia personoversikt duid=test-person",
                time.toString(),
            )
        val message =
            logger.create(
                CEFEvent(
                    action = Audit.Action.READ,
                    resource = AuditResources.Person.Personalia,
                    subject = "Z999999",
                    time = time,
                    callId = "test-call",
                    identifiers = arrayOf(AuditIdentifier.FNR to "test-person"),
                ),
            )

        assertEquals(expected, message)
    }

    @Test
    fun `CEF-format med ekstra ider`() {
        val time = Instant.now().toEpochMilli()
        val expected =
            String.format(
                """
                $cefHeader act=READ suid=Z999999 requestContext=person.dokumenter sproc=test-call msg=Oppslag i Modia personoversikt duid=test-person flexString1=DOK1231 flexString1Label=DOKUMENT_REFERERANSE flexString2=JO9876 flexString2Label=JOURNALPOST_ID cs3=BI4567 cs3Label=BEHANDLING_ID cs5=OP123 cs5Label=OPPGAVE_ID
                """.trim(),
                time.toString(),
            )
        val message =
            logger.create(
                CEFEvent(
                    action = Audit.Action.READ,
                    resource = AuditResources.Person.Dokumenter,
                    subject = "Z999999",
                    time = time,
                    callId = "test-call",
                    identifiers =
                        arrayOf(
                            AuditIdentifier.FNR to "test-person",
                            AuditIdentifier.DOKUMENT_REFERERANSE to "DOK1231",
                            AuditIdentifier.JOURNALPOST_ID to "JO9876",
                            AuditIdentifier.BEHANDLING_ID to "BI4567",
                            AuditIdentifier.OPPGAVE_ID to "OP123",
                        ),
                ),
            )

        assertEquals(expected, message)
    }

    @Test
    fun `escapes CEF separators and line breaks without creating new log lines`() {
        assertEquals("a\\\\b\\|c\\r\\nd", escapeHeader("a\\b|c\r\nd"))
        assertEquals("a\\\\b\\=c\\r\\nd", escapeAttribute("a\\b=c\r\nd"))
        val message =
            assertNotNull(
                logger.create(
                    CEFEvent(
                        Audit.Action.READ,
                        AuditResources.Person.Dokumenter,
                        "Z999999",
                        arrayOf(
                            AuditIdentifier.FNR to "test-person",
                            AuditIdentifier.DOKUMENT_REFERERANSE to "document\nwith=separator",
                        ),
                        callId = "test-call\r\nnext",
                    ),
                ),
            )
        assertFalse(message.contains('\n'))
        assertFalse(message.contains('\r'))
        assertTrue(message.contains("document\\nwith\\=separator"))
    }

    @Test
    fun `does not produce unidentifiable access events`() {
        assertNull(
            logger.create(
                CEFEvent(Audit.Action.READ, AuditResources.Person.Personalia, "Z999999", emptyArray()),
            ),
        )
        assertNull(
            logger.create(
                CEFEvent(
                    Audit.Action.READ,
                    AuditResources.Person.Personalia,
                    "-",
                    arrayOf(AuditIdentifier.FNR to "test-person"),
                ),
            ),
        )
    }
}
