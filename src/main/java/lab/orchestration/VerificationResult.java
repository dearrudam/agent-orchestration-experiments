package lab.orchestration;

import java.util.List;

public record VerificationResult(Status status, int attempt, List<CheckResult> checks, List<Blocker> blockers) {
    public VerificationResult {
        checks = checks == null ? List.of() : checks;
        blockers = blockers == null ? List.of() : blockers;
    }

    public enum Status {
        PASSED, NOT_CONVERGED, FAILED, BLOCKED
    }

    public record CheckResult(String type, String status, String detail, Integer exitCode, String output) {}

    public record Blocker(String code, String message) {}
}
