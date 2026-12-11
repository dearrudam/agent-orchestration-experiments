package lab.orchestration;

import com.agentclientprotocol.sdk.spec.AcpSchema.SessionNotification;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

final class AcpEventLog implements AutoCloseable {
    static final Path RELATIVE_PATH = Path.of(".orchestration", "events.jsonl");

    private final BufferedWriter writer;
    private final ObjectMapper mapper;
    private final String failure;
    private final AtomicBoolean failed = new AtomicBoolean();

    private AcpEventLog(BufferedWriter writer, ObjectMapper mapper, String failure) {
        this.writer = writer;
        this.mapper = mapper;
        this.failure = failure;
    }

    static AcpEventLog open(Path workspace, ObjectMapper mapper) {
        try {
            Path file = workspace.resolve(RELATIVE_PATH);
            Files.createDirectories(file.getParent());
            return new AcpEventLog(Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND), mapper, null);
        } catch (IOException error) {
            return new AcpEventLog(null, mapper, error.getClass().getSimpleName());
        }
    }

    String failure() {
        return failure;
    }

    synchronized void session(SessionNotification notification) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("type", "acp_session_update");
        entry.put("timestamp", Instant.now().toString());
        entry.put("sessionId", notification.sessionId());
        write(entry, "update", notification.update());
    }

    synchronized void lifecycle(AcpEvent event) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("type", "orchestrator_lifecycle");
        entry.put("timestamp", Instant.now().toString());
        entry.put("sessionId", event.sessionId());
        entry.put("lifecycle", event.type());
        write(entry, "details", event.details());
    }

    private void write(Map<String, Object> entry, String payloadName, Object payload) {
        if (writer == null || failed.get()) {
            return;
        }
        entry.put(payloadName, payload);
        try {
            writeLine(entry);
        } catch (Exception error) {
            entry.put(payloadName, payload == null ? null : String.valueOf(payload));
            try {
                writeLine(entry);
            } catch (Exception nested) {
                failed.set(true);
            }
        }
    }

    private void writeLine(Map<String, Object> entry) throws IOException {
        writer.write(mapper.writeValueAsString(entry));
        writer.newLine();
        writer.flush();
    }

    @Override
    public synchronized void close() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
            }
        }
    }
}
