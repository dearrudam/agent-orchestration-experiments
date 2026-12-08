package lab.orchestration;

import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;

@Startup
@ApplicationScoped
class AgentRegistry {
    record Agent(String id, LabConfig.Agent settings, Semaphore slots) {}
    record Summary(String id, String description, int parallelism) {}

    private final Map<String, Agent> agents;

    AgentRegistry(LabConfig config) {
        var registered = new LinkedHashMap<String, Agent>();
        config.agents().forEach((id, settings) -> {
            int max = settings.parallelism();
            if (!id.matches("[a-zA-Z0-9_-]{1,40}") || settings.command().isBlank() || max < 1 || max > 4) {
                throw new IllegalArgumentException("Configuração de agente inválida: " + id);
            }
            registered.put(id, new Agent(id, settings, new Semaphore(max, true)));
        });
        agents = Map.copyOf(registered);
    }

    Map<String, Agent> agents() {
        return agents;
    }

    java.util.List<Summary> summaries() {
        return agents.values().stream().map(agent -> new Summary(agent.id(),
                agent.settings().description(), agent.settings().parallelism())).toList();
    }
}
