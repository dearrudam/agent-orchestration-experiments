package lab.orchestration;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

final class PlanValidator {
    private PlanValidator() {}

    static Plan validate(Plan plan, Set<String> agents) {
        if (plan == null || !validText(plan.goal(), 2000) || plan.tasks() == null
                || plan.tasks().isEmpty() || plan.tasks().size() > 12) {
            throw new IllegalArgumentException("Informe um objetivo e de 1 a 12 tarefas.");
        }
        var tasks = new LinkedHashMap<String, Plan.Task>();
        for (var task : plan.tasks()) {
            if (task == null || task.id() == null || !task.id().matches("[a-zA-Z0-9_-]{1,40}")
                    || !validText(task.instruction(), 4000) || task.agentId() == null
                    || !agents.contains(task.agentId()) || tasks.containsKey(task.id())) {
                throw new IllegalArgumentException("Tarefa com ID, agente ou instrução inválidos ou ID repetido.");
            }
            var deps = new HashSet<>(task.dependsOn());
            if (deps.contains(null) || deps.size() != task.dependsOn().size()) {
                throw new IllegalArgumentException("Dependências ausentes ou repetidas em " + task.id());
            }
            tasks.put(task.id(), new Plan.Task(task.id(), task.agentId(), task.instruction(),
                    List.copyOf(task.dependsOn()), task.approvalRequired()));
        }
        var visited = new HashSet<String>();
        while (visited.size() < tasks.size()) {
            int before = visited.size();
            for (var task : tasks.values()) {
                if (visited.containsAll(task.dependsOn())) {
                    visited.add(task.id());
                }
            }
            if (visited.size() == before) {
                throw new IllegalArgumentException("O plano contém um ciclo ou dependência inexistente.");
            }
        }
        return new Plan(plan.goal(), List.copyOf(tasks.values()));
    }

    static boolean validText(String text, int limit) {
        return text != null && !text.isBlank() && text.length() <= limit;
    }
}
