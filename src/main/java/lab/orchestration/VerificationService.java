package lab.orchestration;

import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@ApplicationScoped
class VerificationService {
    private static final Duration DEFAULT_COMMAND_TIMEOUT = Duration.ofSeconds(120);
    private static final int OUTPUT_LIMIT = 1000;

    VerificationResult verify(Path workspace, Plan.Acceptance acceptance, int attempt) {
        var checks = new ArrayList<VerificationResult.CheckResult>();
        var blockers = new ArrayList<VerificationResult.Blocker>();
        for (var check : acceptance.checks()) {
            var result = switch (check.type()) {
                case "command" -> command(workspace, check);
                case "artifact-policy" -> artifactPolicy(workspace, check);
                default -> new VerificationResult.CheckResult(check.type(), "FAILED", "tipo de verificação desconhecido", null, "");
            };
            checks.add(result);
            blockerFor(result).ifPresent(blockers::add);
        }
        VerificationResult.Status status = status(checks);
        return new VerificationResult(status, attempt, List.copyOf(checks), List.copyOf(blockers));
    }

    private static VerificationResult.Status status(List<VerificationResult.CheckResult> checks) {
        if (checks.stream().anyMatch(check -> "FAILED".equals(check.status()))) {
            return VerificationResult.Status.FAILED;
        }
        if (checks.stream().anyMatch(check -> "BLOCKED".equals(check.status()))) {
            return VerificationResult.Status.BLOCKED;
        }
        if (checks.stream().anyMatch(check -> "NOT_CONVERGED".equals(check.status()))) {
            return VerificationResult.Status.NOT_CONVERGED;
        }
        return VerificationResult.Status.PASSED;
    }

    private static java.util.Optional<VerificationResult.Blocker> blockerFor(VerificationResult.CheckResult check) {
        return switch (check.status()) {
            case "PASSED" -> java.util.Optional.empty();
            case "NOT_CONVERGED" -> java.util.Optional.of(new VerificationResult.Blocker(
                    "command".equals(check.type()) ? "COMMAND_FAILED" : "ARTIFACT_POLICY_VIOLATION", check.detail()));
            case "BLOCKED" -> java.util.Optional.of(new VerificationResult.Blocker("COMMAND_TIMEOUT", check.detail()));
            default -> java.util.Optional.of(new VerificationResult.Blocker("VERIFIER_ERROR", check.detail()));
        };
    }

    private static VerificationResult.CheckResult command(Path workspace, Plan.Check check) {
        int timeout = check.timeoutSeconds() == null ? (int) DEFAULT_COMMAND_TIMEOUT.getSeconds() : check.timeoutSeconds();
        boolean mustPass = check.mustPass() == null || check.mustPass();
        var result = run(workspace, List.of("/bin/sh", "-c", check.command()), Duration.ofSeconds(timeout));
        if (result.timedOut()) {
            return new VerificationResult.CheckResult("command", "BLOCKED",
                    "timeout ao executar: " + check.command(), null, tail(result.output()));
        }
        if (result.error() != null) {
            return new VerificationResult.CheckResult("command", "FAILED",
                    "falha ao executar: " + check.command() + " — " + result.error(), null, tail(result.output()));
        }
        boolean passed = mustPass ? result.exitCode() == 0 : result.exitCode() != 0;
        return new VerificationResult.CheckResult("command", passed ? "PASSED" : "NOT_CONVERGED",
                (passed ? "comando aceito" : "comando não atendeu o critério") + ": " + check.command(),
                result.exitCode(), tail(result.output()));
    }

    private static VerificationResult.CheckResult artifactPolicy(Path workspace, Plan.Check check) {
        var violations = new ArrayList<String>();
        for (String required : check.requiredPaths()) {
            if (!Files.exists(workspace.resolve(required))) {
                violations.add("requiredPath ausente: " + required);
            }
        }
        for (String forbidden : check.forbidPaths()) {
            violations.addAll(forbiddenMatches(workspace, forbidden));
        }
        if (Boolean.TRUE.equals(check.requireCleanGitStatus())) {
            if (!Files.exists(workspace.resolve(".git"))) {
                violations.add("requireCleanGitStatus exigido fora de um worktree Git");
            } else {
                var git = run(workspace, List.of("git", "status", "--porcelain"), Duration.ofSeconds(30));
                if (git.timedOut() || git.error() != null || git.exitCode() != 0) {
                    return new VerificationResult.CheckResult("artifact-policy", "FAILED",
                            "não foi possível consultar git status", git.exitCode(), tail(git.output()));
                }
                if (!git.output().isBlank()) {
                    violations.add("git status não está limpo");
                }
            }
        }
        if (!violations.isEmpty()) {
            return new VerificationResult.CheckResult("artifact-policy", "NOT_CONVERGED",
                    String.join("; ", violations), null, "");
        }
        return new VerificationResult.CheckResult("artifact-policy", "PASSED", "política de artefato atendida", null, "");
    }

    private static List<String> forbiddenMatches(Path workspace, String pattern) {
        if (!pattern.contains("*") && !pattern.contains("?") && !pattern.contains("[") && !pattern.contains("{")) {
            return Files.exists(workspace.resolve(pattern)) ? List.of("forbidPath presente: " + pattern) : List.of();
        }
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        var matches = new ArrayList<String>();
        try (var paths = Files.walk(workspace)) {
            paths.forEach(path -> {
                if (path.equals(workspace) || matches.size() >= 20) {
                    return;
                }
                Path relative = workspace.relativize(path);
                if (!relative.toString().isBlank() && relative.getName(0).toString().equals(".git")) {
                    return;
                }
                if (matcher.matches(relative)) {
                    matches.add("forbidPath presente: " + relative);
                }
            });
        } catch (IOException | RuntimeException error) {
            matches.add("falha ao avaliar forbidPath " + pattern + ": " + error.getClass().getSimpleName());
        }
        return matches;
    }

    private static ProcessResult run(Path workspace, List<String> command, Duration timeout) {
        Path outputFile = null;
        try {
            outputFile = Files.createTempFile("verification-command-", ".log");
            var process = new ProcessBuilder(command)
                    .directory(workspace.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile())
                    .start();
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor();
                return new ProcessResult(-1, read(outputFile), true, "timeout");
            }
            return new ProcessResult(process.exitValue(), read(outputFile), false, null);
        } catch (IOException error) {
            return new ProcessResult(-1, "", false, error.getClass().getSimpleName() + ": " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return new ProcessResult(-1, "", false, "interrompido");
        } finally {
            if (outputFile != null) {
                try {
                    Files.deleteIfExists(outputFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String read(Path outputFile) {
        try {
            return Files.exists(outputFile) ? Files.readString(outputFile) : "";
        } catch (IOException error) {
            return "";
        }
    }

    private static String tail(String output) {
        if (output == null || output.length() <= OUTPUT_LIMIT) {
            return output == null ? "" : output;
        }
        return output.substring(output.length() - OUTPUT_LIMIT);
    }

    private record ProcessResult(int exitCode, String output, boolean timedOut, String error) {}
}
