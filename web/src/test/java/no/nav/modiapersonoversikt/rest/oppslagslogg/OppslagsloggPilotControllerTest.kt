package no.nav.modiapersonoversikt.rest.oppslagslogg

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.every
import io.mockk.mockk
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.DenyCauseCode
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Policies
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.Tilgangskontroll
import no.nav.modiapersonoversikt.infrastructure.tilgangskontroll.TilgangskontrollInstance
import no.nav.personoversikt.common.kabac.Decision
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OppslagsloggPilotControllerTest {
    private val tilgangskontroll = mockk<Tilgangskontroll>()
    private val beslutning = mockk<TilgangskontrollInstance>()
    private val mvc = MockMvcBuilders.standaloneSetup(OppslagsloggPilotController(tilgangskontroll)).build()
    private val logger = LoggerFactory.getLogger("OppslagsloggPilot") as Logger
    private val appender = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun setUp() {
        every { tilgangskontroll.check(Policies.tilgangTilModia) } returns beslutning
        every { beslutning.getDecision(logPolicyReport = false) } returns Decision.Permit()
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
        appender.stop()
    }

    @Test
    fun `logger bare serverens tekst for en godkjent handling`() {
        send("""{"handling":"PERSONOPPSLAG"}""").andExpect(status().isNoContent)

        assertEquals(
            listOf("Oppslagsloggpilot (uverifisert klientsignal): Søkt opp brukeren"),
            appender.list.map { it.formattedMessage },
        )
    }

    @Test
    fun `avviser fremmede felt, ukjent handling og for stor payload uten logglinje`() {
        send("""{"handling":"PERSONOPPSLAG","ekstra":"testverdi"}""").andExpect(status().isBadRequest)
        send("""{"handling":"FRITEKST"}""").andExpect(status().isBadRequest)
        send(" ".repeat(129)).andExpect(status().`is`(413))
        assertTrue(appender.list.isEmpty())
    }

    @Test
    fun `logger ikke uten tilgang til Modia`() {
        every { beslutning.getDecision(logPolicyReport = false) } returns Decision.Deny("Avvist", DenyCauseCode.AD_ROLLE)

        send("""{"handling":"PERSONOPPSLAG"}""").andExpect(status().isForbidden)
        assertTrue(appender.list.isEmpty())
    }

    @Test
    fun `mottaket krever eksplisitt aktivering og dev cluster`() {
        val context =
            ApplicationContextRunner()
                .withUserConfiguration(OppslagsloggPilotController::class.java)
                .withBean(Tilgangskontroll::class.java, { tilgangskontroll })
        val aktivert = "oppslagslogg.pilot.enabled=true"

        context.withPropertyValues("NAIS_CLUSTER_NAME=dev-gcp").run {
            assertTrue(it.getBeansOfType(OppslagsloggPilotController::class.java).isEmpty())
        }
        context.withPropertyValues(aktivert, "NAIS_CLUSTER_NAME=prod-gcp").run {
            assertTrue(it.getBeansOfType(OppslagsloggPilotController::class.java).isEmpty())
        }
        context.withPropertyValues(aktivert, "NAIS_CLUSTER_NAME=dev-gcp").run {
            assertEquals(1, it.getBeansOfType(OppslagsloggPilotController::class.java).size)
        }
    }

    private fun send(payload: String) =
        mvc.perform(
            post("/rest/oppslagslogg-kandidater")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload),
        )
}
