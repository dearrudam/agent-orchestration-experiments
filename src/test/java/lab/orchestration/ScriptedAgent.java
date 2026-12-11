package lab.orchestration;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpAsyncAgent;
import com.agentclientprotocol.sdk.agent.transport.StdioAcpAgentTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public final class ScriptedAgent {
    private ScriptedAgent() {}

    public static void main(String[] args) {
        var transport = new StdioAcpAgentTransport();
        var reference = new AtomicReference<AcpAsyncAgent>();
        var agent = AcpAgent.async(transport)
                .initializeHandler(request -> Mono.just(new InitializeResponse(1, new AgentCapabilities(), List.of())))
                .newSessionHandler(request -> Mono.just(new NewSessionResponse(
                        java.util.UUID.randomUUID().toString(), null, null)))
                .promptHandler((request, context) -> {
                    String text = ((TextContent) request.prompt().getFirst()).text();
                    if (text.contains("Apenas planeje.")) {
                        if (text.contains("PLANNER_EXPECT_REPO_FILE") && !Files.isRegularFile(Path.of("seed.txt"))) {
                            return Mono.just(new PromptResponse(StopReason.REFUSAL));
                        }
                        String plan = """
                                {"goal":"Demo ACP","tasks":[
                                {"id":"write","agentId":"codex","instruction":"WRITE_FIXTURE","dependsOn":[]}]}
                                """;
                        if (text.contains("INVALID_AGENT")) {
                            plan = plan.replace("codex", "unknown");
                        }
                        if (text.contains("INVALID_JSON")) {
                            plan += "texto fora do JSON";
                        }
                        return context.sendMessage(plan).thenReturn(new PromptResponse(StopReason.END_TURN));
                    }
                    if (text.contains("ASK_PERMISSION")) {
                        var call = new ToolCallUpdate("demo", "Write fixture", ToolKind.EDIT, ToolCallStatus.PENDING);
                        var options = List.of(new PermissionOption("once", "Allow once", PermissionOptionKind.ALLOW_ONCE),
                                new PermissionOption("reject", "Reject", PermissionOptionKind.REJECT_ONCE));
                        return reference.get().requestPermission(
                                        new RequestPermissionRequest(request.sessionId(), call, options))
                                .flatMap(reply -> context.sendMessage(reply.outcome().getClass().getSimpleName()))
                                .thenReturn(new PromptResponse(StopReason.END_TURN));
                    }
                    if (text.contains("FAIL_TASK")) {
                        return Mono.just(new PromptResponse(StopReason.REFUSAL));
                    }
                    String instruction = text.lines().filter(line -> line.startsWith("Tarefa: "))
                            .findFirst().orElse("");
                    if (instruction.equals("Tarefa: IMPLEMENT_WITH_ACCEPTANCE")) {
                        try {
                            Files.writeString(Path.of("implementation.txt"), "implementation\n");
                            if (text.contains("REMEDIATION_ATTEMPT")) {
                                Files.writeString(Path.of("ready.txt"), "ready\n");
                            }
                        } catch (IOException error) {
                            throw new UncheckedIOException(error);
                        }
                        return context.sendMessage((text.contains("REMEDIATION_ATTEMPT") ? "remediado" : "implementado")
                                + "\n" + text).thenReturn(new PromptResponse(StopReason.END_TURN));
                    }
                    boolean commit = instruction.equals("Tarefa: WRITE_AND_COMMIT_REPO_FILE");
                    if (commit || instruction.equals("Tarefa: WRITE_REPO_FILE")) {
                        try {
                            Files.writeString(Path.of("git-artifact.txt"), "artifact-42\n");
                            if (commit) {
                                git("add", "git-artifact.txt");
                                git("-c", "user.name=Fixture", "-c", "user.email=fixture@local",
                                        "commit", "-m", "Commit do agente");
                            }
                        } catch (IOException error) {
                            throw new UncheckedIOException(error);
                        }
                        return context.sendMessage("WRITE_REPO_FILE concluído\n" + text)
                                .thenReturn(new PromptResponse(StopReason.END_TURN));
                    }
                    if (instruction.equals("Tarefa: VERIFY_REPO_FILE")) {
                        boolean present = Files.isRegularFile(Path.of("git-artifact.txt"));
                        var message = context.sendMessage((present ? "ARTIFACT_PRESENT" : "ARTIFACT_MISSING")
                                + "\n" + text);
                        return message.thenReturn(new PromptResponse(present ? StopReason.END_TURN : StopReason.REFUSAL));
                    }
                    if (text.contains("WRITE_FIXTURE")) {
                        try {
                            Files.writeString(Path.of("demo.txt"), "ACP-42\n");
                        } catch (IOException error) {
                            throw new UncheckedIOException(error);
                        }
                    }
                    return context.sendMessage("ACP-42\n" + text).thenReturn(new PromptResponse(StopReason.END_TURN));
                })
                .build();
        reference.set(agent);
        agent.start().subscribe();
        transport.awaitTermination().block();
    }

    private static void git(String... arguments) throws IOException {
        var command = new ArrayList<String>();
        command.add("git");
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            String output = new String(process.getInputStream().readAllBytes());
            if (process.waitFor() != 0) {
                throw new IOException("Git do agente falhou: " + output);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Git do agente interrompido.", error);
        }
    }
}
