package lab.orchestration;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionCancelled;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.ServiceUnavailableException;

@ApplicationScoped
class AcpPlanner {
    private final AgentRegistry registry;
    private final AcpExecutor executor;
    private final ObjectMapper mapper;

    AcpPlanner(AgentRegistry registry, AcpExecutor executor, ObjectMapper mapper) {
        this.registry = registry;
        this.executor = executor;
        this.mapper = mapper;
    }

    Plan plan(String agentId, String request, boolean useRepositories, Path workspace) {
        var agent = registry.agents().get(agentId);
        if (agent == null) {
            throw new ServiceUnavailableException("Agente ACP de planejamento fora do registro.");
        }
        if (!agent.slots().tryAcquire()) {
            throw new ClientErrorException("Agente ACP de planejamento ocupado.", 429);
        }
        try {
            String repositoryRule = useRepositories
                    ? " Use repository com um dos IDs autorizados em toda tarefa."
                    : " Use repository como null quando não houver repositório associado.";
            var result = executor.execute(agent, workspace, Planning.PLAN_RULES + """
                    Apenas planeje. Você pode usar ferramentas somente para inspeção e leitura do workspace.
                    Não execute a implementação, não altere arquivos e não crie commits.
                    Responda com um único objeto JSON, sem Markdown, com esta estrutura:
                    {"goal":"objetivo","tasks":[{"id":"task-1","agentId":"id-do-agente",
                    "instruction":"instrução","dependsOn":[],"approvalRequired":false,"repository":null,
                    "acceptance":{"maxAttempts":2,"checks":[{"type":"command","command":"./mvnw test",
                    "mustPass":true,"timeoutSeconds":600}]}}]}
                    acceptance é opcional; use command ou artifact-policy somente quando houver critério
                    objetivo apropriado à tarefa. Para tarefas somente de inspeção ou sem verificação clara,
                    omita acceptance em vez de inventar verificações.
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
        } catch (ServerErrorException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new ServerErrorException("Falha na sessão ACP de planejamento.", 502, error);
        } finally {
            agent.slots().release();
        }
    }
}
