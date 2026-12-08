package lab.orchestration;

import java.util.List;

public record Plan(String goal, List<Task> tasks) {
    public record Task(String id, String agentId, String instruction, List<String> dependsOn,
                       boolean approvalRequired) {
        public Task {
            dependsOn = dependsOn == null ? List.of() : dependsOn;
        }
    }
}
