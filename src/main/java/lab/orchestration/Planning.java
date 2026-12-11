package lab.orchestration;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ServiceUnavailableException;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

@ApplicationScoped
class Planning {
    static final String PLAN_RULES = """
            Transforme a intenção em um plano de desenvolvimento. Use só os IDs de agentes listados.
            Use identificadores únicos e declare dependências por ID. Produza no máximo 12 tarefas.
            AgentId é somente o identificador, nunca um comando. Cada tarefa tem seu próprio workspace.
            """;

    public interface Planner {
        @SystemMessage(PLAN_RULES)
        Plan plan(String request);
    }

    public interface ToolTrial {
        @SystemMessage("""
                Para este experimento, solicite à ferramenta delegate a execução da tarefa fornecida.
                A ferramenta recebe uma tarefa previamente autorizada e só pode executá-la uma vez.
                Resuma o resultado.
                """)
        String run(String request);
    }

    record TrialResult(String summary, Orchestrator.Execution execution) {}

    private final Instance<ChatModel> models;
    private final LabConfig config;
    private final AgentRegistry registry;
    private final Orchestrator orchestrator;
    private final AcpPlanner acpPlanner;
    private final Semaphore slots = new Semaphore(2);

    Planning(Instance<ChatModel> models, LabConfig config, AgentRegistry registry, Orchestrator orchestrator,
             AcpPlanner acpPlanner) {
        this.models = models;
        this.config = config;
        this.registry = registry;
        this.orchestrator = orchestrator;
        this.acpPlanner = acpPlanner;
    }

    Orchestrator.Run plan(String intention, List<Plan.Repository> repositories) {
        if (!PlanValidator.validText(intention, 4000)) {
            throw new IllegalArgumentException("Informe uma intenção de até 4000 caracteres.");
        }
        var authorizedRepositories = PlanValidator.validateRepositories(repositories);
        var planningAgent = config.planningAgent();
        acquire(planningAgent.isPresent() || config.llmEnabled());
        try {
            String agents = registry.summaries().stream()
                    .map(agent -> agent.id() + " — " + agent.description()).toList().toString();
            String repositoriesText = authorizedRepositories.stream()
                    .map(repository -> repository.id() + " — "
                            + (repository.description().isBlank() ? "sem descrição" : repository.description())
                            + " — ref " + repository.ref()).toList().toString();
            String request = "Agentes: " + agents + "\nRepositórios autorizados: " + repositoriesText
                    + "\nIntenção: " + intention;
            if (!authorizedRepositories.isEmpty()) {
                request += "\nUse somente os IDs de repositórios autorizados no campo repository das tarefas."
                        + " Toda tarefa precisa declarar um repositório.";
            }
            var generated = planningAgent.isPresent()
                    ? acpPlanner.plan(planningAgent.get(), request, !authorizedRepositories.isEmpty())
                    : AiServices.create(Planner.class, models.get()).plan(request);
            var plan = generated == null ? null
                    : new Plan(generated.goal(), generated.tasks(), authorizedRepositories);
            return orchestrator.submit(plan, "planned", true);
        } finally {
            slots.release();
        }
    }

    TrialResult delegate(Plan plan) {
        var validated = PlanValidator.validate(plan, registry.agents().keySet());
        acquire(config.llmEnabled());
        var tool = new DelegationTool(validated);
        try {
            var service = AiServices.builder(ToolTrial.class)
                    .chatModel(models.get())
                    .tools(tool)
                    .maxSequentialToolsInvocations(2)
                    .build();
            String summary = service.run("Objetivo da tarefa já configurada: " + validated.goal());
            return new TrialResult(summary, tool.run == null ? null : tool.run.view());
        } finally {
            slots.release();
        }
    }

    private void acquire(boolean enabled) {
        if (!enabled) {
            throw new ServiceUnavailableException("LLM do coordenador desabilitada.");
        }
        if (!slots.tryAcquire()) {
            throw new ClientErrorException("Limite de chamadas de planejamento ou delegação atingido.", 429);
        }
    }

    public final class DelegationTool {
        private final Plan plan;
        private final AtomicBoolean used = new AtomicBoolean();
        private volatile Orchestrator.Run run;

        DelegationTool(Plan plan) {
            this.plan = plan;
        }

        @Tool("Execute a tarefa ACP autorizada pelo operador e obtenha seu resultado.")
        public String delegate() {
            if (!used.compareAndSet(false, true)) {
                return "A tarefa já foi chamada neste experimento.";
            }
            run = orchestrator.submit(plan, "tool", false);
            try {
                var result = run.await().tasks().getFirst();
                return result.result() == null ? result.status().name()
                        : result.status() + "\n" + result.result().text();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                run.cancel();
                return "Delegação interrompida.";
            } catch (TimeoutException | ExecutionException error) {
                run.cancel();
                return "Delegação cancelada por falha ou timeout.";
            }
        }
    }
}
