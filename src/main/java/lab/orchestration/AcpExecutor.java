package lab.orchestration;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.client.transport.AgentParameters;
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import jakarta.enterprise.context.ApplicationScoped;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

@ApplicationScoped
class AcpExecutor {
    static final int OUTPUT_LIMIT = 8000;
    record Result(String sessionId, int protocolVersion, String capabilities, String stopReason, String text) {}

    Result execute(AgentRegistry.Agent agent, Path workspace, String instruction, CancellationSignal cancel,
                   Consumer<String> event, Function<RequestPermissionRequest, RequestPermissionResponse> permission) {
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
        try (var client = AcpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(25))
                .promptTimeout(Duration.ofSeconds(90))
                .sessionUpdateHandler(notification -> {
                    var update = notification.update();
                    if (update instanceof AgentMessageChunk chunk && chunk.content() instanceof TextContent text) {
                        int length = Math.min(OUTPUT_LIMIT - output.length(), text.text().length());
                        output.append(text.text(), 0, length);
                    }
                    event.accept(update.getClass().getSimpleName());
                })
                .requestPermissionHandler(permission)
                .build()) {
            var handshake = client.initialize();
            event.accept("Initialized ACP " + handshake.protocolVersion());
            var caps = client.getAgentCapabilities();
            if (cancel.isCancelled()) {
                return new Result(null, handshake.protocolVersion(), caps.toString(), "cancelled", "");
            }
            String session = client.newSession(new NewSessionRequest(workspace.toString())).sessionId();
            try {
                var response = client.prompt(new PromptRequest(session, List.of(new TextContent(instruction))), cancel);
                return new Result(session, handshake.protocolVersion(), caps.toString(),
                        response.stopReason().value(), output.toString());
            } finally {
                if (caps.supportsCloseSession()) {
                    client.closeSession(new CloseSessionRequest(session));
                }
            }
        }
    }
}
