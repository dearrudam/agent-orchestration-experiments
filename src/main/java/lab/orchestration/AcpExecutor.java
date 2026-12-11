package lab.orchestration;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.client.transport.AgentParameters;
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

@ApplicationScoped
class AcpExecutor {
    static final int OUTPUT_LIMIT = 32000;
    record Result(String sessionId, int protocolVersion, String capabilities, String stopReason, String text) {}

    private final ObjectMapper mapper;
    private final LabConfig config;

    AcpExecutor(ObjectMapper mapper, LabConfig config) {
        this.mapper = mapper;
        this.config = config;
    }

    Result execute(AgentRegistry.Agent agent, Path workspace, String instruction, CancellationSignal cancel,
                   Consumer<AcpEvent> event, Function<RequestPermissionRequest, RequestPermissionResponse> permission) {
        var settings = agent.settings();
        var parameters = AgentParameters.builder(settings.command()).args(settings.arguments().orElseGet(List::of))
                .inheritEnvironment(false);
        for (String key : settings.passEnv().orElseGet(List::of)) {
            String value = System.getenv(key);
            if (value != null) {
                parameters.addEnvVar(key, value);
            }
        }
        var transport = new StdioAcpClientTransport(parameters.build()) {
            @Override
            protected ProcessBuilder getProcessBuilder() {
                return super.getProcessBuilder().directory(workspace.toFile());
            }
        };
        transport.setStdErrorHandler(line -> {});
        var output = new StringBuilder();
        try (var eventLog = AcpEventLog.open(workspace, mapper);
             var client = AcpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(25))
                .promptTimeout(config.acpPromptTimeout())
                .sessionUpdateHandler(notification -> {
                    var update = notification.update();
                    if (update instanceof AgentMessageChunk chunk && chunk.content() instanceof TextContent text) {
                        int length = Math.min(OUTPUT_LIMIT - output.length(), text.text().length());
                        output.append(text.text(), 0, length);
                    }
                    eventLog.session(notification);
                    event.accept(AcpEventFactory.session(notification.sessionId(), update));
                })
                .requestPermissionHandler(permission)
                .build()) {
            if (eventLog.failure() != null) {
                emit(eventLog, event, AcpEventFactory.lifecycle("event_log_unavailable", null,
                        java.util.Map.of("error", eventLog.failure())));
            }
            var handshake = client.initialize();
            var caps = client.getAgentCapabilities();
            emit(eventLog, event, AcpEventFactory.lifecycle("initialized", null, java.util.Map.of(
                    "protocolVersion", handshake.protocolVersion(),
                    "capabilities", caps.toString())));
            if (cancel.isCancelled()) {
                return new Result(null, handshake.protocolVersion(), caps.toString(), "cancelled", "");
            }
            String session = client.newSession(new NewSessionRequest(workspace.toString())).sessionId();
            emit(eventLog, event, AcpEventFactory.lifecycle("session_created", session, java.util.Map.of(
                    "workspace", workspace.toString())));
            try {
                var response = client.prompt(new PromptRequest(session, List.of(new TextContent(instruction))), cancel);
                emit(eventLog, event, AcpEventFactory.lifecycle("prompt_completed", session, java.util.Map.of(
                        "stopReason", response.stopReason().value())));
                return new Result(session, handshake.protocolVersion(), caps.toString(),
                        response.stopReason().value(), output.toString());
            } finally {
                if (caps.supportsCloseSession()) {
                    client.closeSession(new CloseSessionRequest(session));
                }
            }
        }
    }

    private static void emit(AcpEventLog log, Consumer<AcpEvent> event, AcpEvent item) {
        log.lifecycle(item);
        event.accept(item);
    }
}
