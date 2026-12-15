package no.nav.modiapersonoversikt.infrastructure;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.AsyncAppenderBase;
import ch.qos.logback.core.encoder.Encoder;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.spi.AppenderAttachable;
import ch.qos.logback.core.status.Status;
import no.nav.common.log.MaskingAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Marker;
import org.slf4j.helpers.BasicMarkerFactory;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogbackConfigurationTest {
    private LoggerContext context;

    @AfterEach
    void stopContext() {
        if (context != null) {
            context.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void auditLoggerIsIsolatedFromStdoutAndTeamLogs(boolean withTeamLogsMarker) throws Exception {
        configureProductionLogback();

        log(context.getLogger("no.nav.modiapersonoversikt.infrastructure.RegularLogger"),
                Level.INFO, null, "regularCanary");
        log(context.getLogger("TeamLog"), Level.INFO, null, "teamCanary");

        Logger auditLogger = context.getLogger("AuditLogger");
        assertFalse(auditLogger.isAdditive());
        Marker marker = withTeamLogsMarker ? new BasicMarkerFactory().getMarker("TEAM_LOGS") : null;
        log(auditLogger, Level.INFO, marker, "auditInfoCanary");
        log(auditLogger, Level.WARN, marker, "auditWarnCanary");
        log(auditLogger, Level.ERROR, marker, "auditErrorCanary");

        assertEquals(List.of("auditInfoCanary", "auditWarnCanary", "auditErrorCanary"),
                messages(listAppender("AuditLogger")));
        assertEquals(List.of("teamCanary"), messages(listAppender("team-logs")));
        ListAppender<ILoggingEvent> stdoutSink = listAppender("consoleAppender");
        stdoutAppender().stop();
        assertEquals(List.of("regularCanary"), messages(stdoutSink));
    }

    @Test
    void productionMarkerFilterAndLoggerHierarchySeparateStdoutFromTeamLogs() throws Exception {
        configureProductionLogback();

        Logger regularLogger = context.getLogger("no.nav.modiapersonoversikt.infrastructure.RegularLogger");
        // Prebuilt events keep the isolated LoggerContext independent of SLF4J's global MDC adapter.
        log(regularLogger, Level.INFO, null, "regularCanary");
        log(regularLogger, Level.INFO, new BasicMarkerFactory().getMarker("TEAM_LOGS"), "markerCanary");
        log(regularLogger, Level.INFO, null, "afterMarkerCanary");

        log(context.getLogger("TeamLog"), Level.INFO, null, "teamCanary");

        ListAppender<ILoggingEvent> stdoutSink = listAppender("consoleAppender");
        ListAppender<ILoggingEvent> teamSink = listAppender("team-logs");
        List<String> teamMessages = messages(teamSink);

        assertTrue(teamMessages.contains("teamCanary"));
        assertFalse(teamMessages.contains("regularCanary"));
        assertFalse(teamMessages.contains("markerCanary"));
        assertTrue(messages(listAppender("AuditLogger")).isEmpty());

        assertTrue(stdoutAppender().getCopyOfAttachedFiltersList().stream().allMatch(Filter::isStarted));
        assertFalse(context.getStatusManager().getCopyOfStatusList().stream()
                .anyMatch(status -> status.getLevel() == Status.ERROR));

        stdoutAppender().stop();
        List<String> stdoutMessages = messages(stdoutSink);
        assertTrue(stdoutMessages.contains("regularCanary"));
        assertTrue(stdoutMessages.contains("afterMarkerCanary"));
        assertFalse(stdoutMessages.contains("markerCanary"));
        assertFalse(stdoutMessages.contains("teamCanary"));
    }

    @Test
    void pilotIsOffByDefault() throws Exception {
        configureProductionLogback(false);
        assertFalse(context.getLogger("OppslagsloggPilot").isInfoEnabled());
    }

    @Test
    void pilotHasAnIsolatedTeamLogsSink() throws Exception {
        configureProductionLogback(true);

        Logger pilot = context.getLogger("OppslagsloggPilot");
        assertFalse(pilot.isAdditive());
        log(pilot, Level.INFO, null, "pilotCanary", Map.of("trace_id", "traceCanary", "callId", "callCanary"));

        PilotTestAppender pilotSink = assertInstanceOf(
                PilotTestAppender.class, listAppender("oppslagslogg-pilot-team-logs"));
        assertEquals(List.of("pilotCanary"), messages(pilotSink));
        String encoded = pilotSink.encodedFirstEvent();
        assertTrue(encoded.contains("\"logtype\":\"oppslagslogg-pilot\""));
        assertFalse(encoded.contains("traceCanary"));
        assertFalse(encoded.contains("callCanary"));
        assertTrue(messages(listAppender("team-logs")).isEmpty());
        assertTrue(messages(listAppender("AuditLogger")).isEmpty());
        ListAppender<ILoggingEvent> stdoutSink = listAppender("consoleAppender");
        stdoutAppender().stop();
        assertTrue(messages(stdoutSink).isEmpty());
    }

    private void configureProductionLogback() throws Exception {
        configureProductionLogback(false);
    }

    private void configureProductionLogback(boolean pilotEnabled) throws Exception {
        String entryPoint = Files.readString(Path.of("src/main/resources/logback.xml"));
        assertTrue(entryPoint.contains("<include resource=\"logback-stdout-fixed.xml\"/>"));

        String productionConfig;
        try (InputStream input =
                getClass().getClassLoader().getResourceAsStream("logback-stdout-fixed.xml")) {
            assertNotNull(input);
            productionConfig = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Remove only the production status listener to keep isolated test configuration quiet on stdout.
        productionConfig = replaceOnce(
                productionConfig,
                "<statusListener class=\"ch.qos.logback.core.status.OnConsoleStatusListener\"/>",
                "");
        productionConfig = replaceSink(productionConfig, "consoleAppender");
        productionConfig = replaceSink(productionConfig, "team-logs");
        productionConfig = replaceSink(productionConfig, "AuditLogger");
        productionConfig = replaceOnce(
                productionConfig,
                "<appender name=\"oppslagslogg-pilot-team-logs\" class=\"net.logstash.logback.appender.LogstashTcpSocketAppender\">\n"
                        + "                <destination>team-logs.nais-system:5170</destination>",
                "<appender name=\"oppslagslogg-pilot-team-logs\" class=\"" + PilotTestAppender.class.getName() + "\">");
        productionConfig = replaceOnce(productionConfig, "<included>", "<configuration>");
        productionConfig = replaceOnce(productionConfig, "</included>", "</configuration>");

        context = new LoggerContext();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        context.reset();
        context.putProperty("OPPSLAGSLOGG_PILOT_ENABLED", Boolean.toString(pilotEnabled));
        try (InputStream input = new ByteArrayInputStream(productionConfig.getBytes(StandardCharsets.UTF_8))) {
            configurator.doConfigure(input);
        }

        assertInstanceOf(ListAppender.class, listAppender("consoleAppender"));
        assertInstanceOf(ListAppender.class, listAppender("team-logs"));
        assertInstanceOf(ListAppender.class, listAppender("AuditLogger"));
        assertInstanceOf(MaskingAppender.class, stdoutAppender());
        assertTrue(stdoutAppender().isStarted());
        assertTrue(listAppender("consoleAppender").isStarted());
        assertTrue(listAppender("team-logs").isStarted());
        assertTrue(listAppender("AuditLogger").isStarted());
    }

    private AsyncAppenderBase<ILoggingEvent> stdoutAppender() {
        return (AsyncAppenderBase<ILoggingEvent>) context.getLogger(Logger.ROOT_LOGGER_NAME)
                .getAppender("stdout_json_masked");
    }

    @SuppressWarnings("unchecked")
    private ListAppender<ILoggingEvent> listAppender(String name) {
        Appender<ILoggingEvent> appender = switch (name) {
            case "consoleAppender" -> ((AppenderAttachable<ILoggingEvent>) stdoutAppender()).getAppender(name);
            case "AuditLogger" -> context.getLogger("AuditLogger").getAppender(name);
            case "oppslagslogg-pilot-team-logs" -> context.getLogger("OppslagsloggPilot").getAppender(name);
            default -> context.getLogger("TeamLog").getAppender(name);
        };
        return (ListAppender<ILoggingEvent>) appender;
    }

    private List<String> messages(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private void log(Logger logger, Level level, Marker marker, String message) {
        log(logger, level, marker, message, Map.of());
    }

    private void log(Logger logger, Level level, Marker marker, String message, Map<String, String> mdc) {
        assertTrue(logger.isEnabledFor(level));
        LoggingEvent event = new LoggingEvent();
        event.setLoggerName(logger.getName());
        event.setLevel(level);
        event.setMessage(message);
        event.setInstant(Instant.EPOCH);
        event.setMDCPropertyMap(mdc);
        event.setLoggerContext(context);
        if (marker != null) {
            event.addMarker(marker);
        }
        logger.callAppenders(event);
    }

    public static class PilotTestAppender extends ListAppender<ILoggingEvent> {
        private Encoder<ILoggingEvent> encoder;

        public void setEncoder(Encoder<ILoggingEvent> encoder) {
            this.encoder = encoder;
        }

        String encodedFirstEvent() {
            return new String(encoder.encode(list.getFirst()), StandardCharsets.UTF_8);
        }
    }

    private static String replaceSink(String xml, String name) {
        Pattern pattern = Pattern.compile("(?s)<appender name=\"" + Pattern.quote(name) + "\"[^>]*>.*?</appender>");
        Matcher matcher = pattern.matcher(xml);
        assertEquals(
                1, matcher.results().count(), "Expected exactly one production sink appender named " + name);
        return matcher.replaceFirst(Matcher.quoteReplacement(
                "<appender name=\"" + name + "\" class=\"ch.qos.logback.core.read.ListAppender\"/>"));
    }

    private static String replaceOnce(String text, String oldValue, String newValue) {
        assertEquals(
                1,
                text.split(Pattern.quote(oldValue), -1).length - 1,
                "Expected exactly one XML fragment: " + oldValue);
        return text.replace(oldValue, newValue);
    }
}
