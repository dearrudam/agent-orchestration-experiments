package lab.orchestration;

import java.util.List;

public record Plan(String goal, List<Task> tasks, List<Repository> repositories) {
    public Plan {
        repositories = repositories == null ? List.of() : repositories;
    }

    public Plan(String goal, List<Task> tasks) {
        this(goal, tasks, null);
    }

    public record Repository(String id, String location, String ref, String description) {
        public Repository {
            ref = ref == null || ref.isBlank() ? "main" : ref;
            description = description == null ? "" : description;
        }
    }

    public record Task(String id, String agentId, String instruction, List<String> dependsOn,
                       boolean approvalRequired, String repository, Acceptance acceptance) {
        public Task {
            dependsOn = dependsOn == null ? List.of() : dependsOn;
        }

        public Task(String id, String agentId, String instruction, List<String> dependsOn,
                    boolean approvalRequired) {
            this(id, agentId, instruction, dependsOn, approvalRequired, null);
        }

        public Task(String id, String agentId, String instruction, List<String> dependsOn,
                    boolean approvalRequired, String repository) {
            this(id, agentId, instruction, dependsOn, approvalRequired, repository, null);
        }
    }

    public record Acceptance(Integer maxAttempts, List<Check> checks) {
        public Acceptance {
            checks = checks == null ? List.of() : checks;
        }
    }

    public record Check(String type, String command, Boolean mustPass, Integer timeoutSeconds,
                        Boolean requireCleanGitStatus, List<String> requiredPaths, List<String> forbidPaths) {
        public Check {
            requiredPaths = requiredPaths == null ? List.of() : requiredPaths;
            forbidPaths = forbidPaths == null ? List.of() : forbidPaths;
        }
    }
}
