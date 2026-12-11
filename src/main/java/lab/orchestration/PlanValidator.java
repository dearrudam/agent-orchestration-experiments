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
        var repositories = validateRepositories(plan.repositories());
        var tasks = new LinkedHashMap<String, Plan.Task>();
        for (var task : plan.tasks()) {
            if (task == null || task.id() == null || !task.id().matches("[a-zA-Z0-9_-]{1,40}")
                    || !validText(task.instruction(), 4000) || task.agentId() == null
                    || !agents.contains(task.agentId()) || tasks.containsKey(task.id())) {
                throw new IllegalArgumentException("Tarefa com ID, agente ou instrução inválidos ou ID repetido.");
            }
            String selectedRepository = task.repository();
            if (selectedRepository == null && repositories.size() == 1) {
                selectedRepository = repositories.getFirst().id();
            }
            if (selectedRepository == null && !repositories.isEmpty()) {
                throw new IllegalArgumentException("Tarefa " + task.id() + " não declarou repositório.");
            }
            final String repository = selectedRepository;
            if (repository != null && repositories.stream().noneMatch(candidate -> candidate.id().equals(repository))) {
                throw new IllegalArgumentException("Repositório desconhecido na tarefa " + task.id());
            }
            var deps = new HashSet<>(task.dependsOn());
            if (deps.contains(null) || deps.size() != task.dependsOn().size()) {
                throw new IllegalArgumentException("Dependências ausentes ou repetidas em " + task.id());
            }
            tasks.put(task.id(), new Plan.Task(task.id(), task.agentId(), task.instruction(),
                    List.copyOf(task.dependsOn()), task.approvalRequired(), repository,
                    validateAcceptance(task.id(), task.acceptance())));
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
        return new Plan(plan.goal(), List.copyOf(tasks.values()), repositories);
    }

    static List<Plan.Repository> validateRepositories(List<Plan.Repository> repositories) {
        if (repositories == null || repositories.isEmpty()) {
            return List.of();
        }
        if (repositories.size() > 8) {
            throw new IllegalArgumentException("Informe no máximo 8 repositórios.");
        }
        var validated = new LinkedHashMap<String, Plan.Repository>();
        for (var repository : repositories) {
            if (repository == null || repository.id() == null
                    || !repository.id().matches("[a-zA-Z0-9_-]{1,40}")
                    || !validText(repository.location(), 1000)
                    || repository.description().length() > 500
                    || repository.ref() == null || repository.ref().isBlank()
                    || repository.ref().length() > 200 || repository.ref().chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("Repositório com ID, localização ou referência inválidos.");
            }
            if (validated.put(repository.id(), repository) != null) {
                throw new IllegalArgumentException("ID de repositório repetido: " + repository.id());
            }
        }
        return List.copyOf(validated.values());
    }

    private static Plan.Acceptance validateAcceptance(String taskId, Plan.Acceptance acceptance) {
        if (acceptance == null) {
            return null;
        }
        int attempts = acceptance.maxAttempts() == null ? 1 : acceptance.maxAttempts();
        if (attempts < 1 || attempts > 5) {
            throw new IllegalArgumentException("acceptance.maxAttempts inválido em " + taskId);
        }
        if (acceptance.checks().isEmpty() || acceptance.checks().size() > 8) {
            throw new IllegalArgumentException("acceptance.checks deve ter de 1 a 8 verificações em " + taskId);
        }
        var checks = new java.util.ArrayList<Plan.Check>();
        for (var check : acceptance.checks()) {
            if (check == null || check.type() == null) {
                throw new IllegalArgumentException("Verificação inválida em " + taskId);
            }
            switch (check.type()) {
                case "command" -> {
                    if (!validText(check.command(), 1000)
                            || check.timeoutSeconds() != null && (check.timeoutSeconds() < 1 || check.timeoutSeconds() > 1800)) {
                        throw new IllegalArgumentException("Verificação command inválida em " + taskId);
                    }
                }
                case "artifact-policy" -> {
                    boolean gitPolicy = Boolean.TRUE.equals(check.requireCleanGitStatus());
                    if (check.command() != null || !gitPolicy
                            && check.requiredPaths().isEmpty() && check.forbidPaths().isEmpty()) {
                        throw new IllegalArgumentException("Verificação artifact-policy inválida em " + taskId);
                    }
                    validatePaths(taskId, check.requiredPaths());
                    validatePaths(taskId, check.forbidPaths());
                }
                default -> throw new IllegalArgumentException("Tipo de verificação desconhecido em " + taskId);
            }
            checks.add(new Plan.Check(check.type(), check.command(), check.mustPass(), check.timeoutSeconds(),
                    check.requireCleanGitStatus(), List.copyOf(check.requiredPaths()), List.copyOf(check.forbidPaths())));
        }
        return new Plan.Acceptance(attempts, List.copyOf(checks));
    }

    private static void validatePaths(String taskId, List<String> paths) {
        if (paths.size() > 32) {
            throw new IllegalArgumentException("acceptance com paths demais em " + taskId);
        }
        for (String path : paths) {
            if (path == null || path.isBlank() || path.length() > 200 || path.startsWith("/")
                    || path.matches("^[A-Za-z]:.*") || List.of(path.split("[/\\\\]")).contains("..")) {
                throw new IllegalArgumentException("Path de acceptance inválido em " + taskId);
            }
        }
    }

    static boolean validText(String text, int limit) {
        return text != null && !text.isBlank() && text.length() <= limit;
    }
}
