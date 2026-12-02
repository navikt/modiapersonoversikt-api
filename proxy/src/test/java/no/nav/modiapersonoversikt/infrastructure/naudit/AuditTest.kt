package no.nav.modiapersonoversikt.infrastructure.naudit

import org.junit.jupiter.api.Test
import kotlin.test.assertNull

class AuditTest {
    @Test
    fun `proxy lookups do not duplicate the access event emitted by web`() {
        listOf(AuditResources.Person.Personalia, AuditResources.Person.Sykepenger).forEach { resource ->
            assertNull(
                cefLogger.create(
                    CEFEvent(
                        Audit.Action.READ,
                        resource,
                        "Z999999",
                        arrayOf(AuditIdentifier.FNR to "test-person"),
                    ),
                ),
            )
        }
    }
}
