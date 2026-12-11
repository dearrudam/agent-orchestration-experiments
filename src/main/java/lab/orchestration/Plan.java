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
                       boolean approvalRequired, String repository) {
        public Task {
            dependsOn = dependsOn == null ? List.of() : dependsOn;
        }

        public Task(String id, String agentId, String instruction, List<String> dependsOn,
                    boolean approvalRequired) {
            this(id, agentId, instruction, dependsOn, approvalRequired, null);
        }
    }
}
