package lab.orchestration;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionCancelled;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.ServiceUnavailableException;

import java.io.IOException;
import java.nio.file.Files;

@ApplicationScoped
class AcpPlanner {
    private final LabConfig config;
    private final AgentRegistry registry;
    private final AcpExecutor executor;
    private final ObjectMapper mapper;

    AcpPlanner(LabConfig config, AgentRegistry registry, AcpExecutor executor, ObjectMapper mapper) {
        this.config = config;
        this.registry = registry;
        this.executor = executor;
        this.mapper = mapper;
    }

    Plan plan(String agentId, String request, boolean useRepositories) {
        var agent = registry.agents().get(agentId);
        if (agent == null) {
            throw new ServiceUnavailableException("Agente ACP de planejamento fora do registro.");
        }
        if (!agent.slots().tryAcquire()) {
            throw new ClientErrorException("Agente ACP de planejamento ocupado.", 429);
        }
        try {
            var root = Files.createDirectories(config.workspaceRoot()).toRealPath();
            var workspace = Files.createTempDirectory(root, "planner-");
            String repositoryRule = useRepositories
                    ? " Use repository com um dos IDs autorizados em toda tarefa."
                    : " Use repository como null quando não houver repositório associado.";
            var result = executor.execute(agent, workspace, Planning.PLAN_RULES + """
                    Apenas planeje. Não execute tarefas, não use ferramentas e não altere arquivos.
                    Responda com um único objeto JSON, sem Markdown, com esta estrutura:
                    {"goal":"objetivo","tasks":[{"id":"task-1","agentId":"id-do-agente",
                    "instruction":"instrução","dependsOn":[],"approvalRequired":false,"repository":null}]}
                    """ + repositoryRule + "\n" + request, new CancellationSignal(), event -> {},
                    permission -> new RequestPermissionResponse(new PermissionCancelled()));
            if (!"end_turn".equals(result.stopReason())) {
                throw new ServerErrorException("O agente ACP não concluiu o planejamento.", 502);
            }
            if (result.text().length() >= AcpExecutor.OUTPUT_LIMIT) {
                throw new ServerErrorException("O plano ACP atingiu o limite da resposta.", 502);
            }
            return mapper.readerFor(Plan.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(result.text());
        } catch (JsonProcessingException error) {
            throw new ServerErrorException("O agente ACP retornou um plano JSON inválido.", 502, error);
        } catch (IOException error) {
            throw new ServerErrorException("Não foi possível criar o workspace de planejamento.", 503, error);
        } catch (ServerErrorException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new ServerErrorException("Falha na sessão ACP de planejamento.", 502, error);
        } finally {
            agent.slots().release();
        }
    }
}
