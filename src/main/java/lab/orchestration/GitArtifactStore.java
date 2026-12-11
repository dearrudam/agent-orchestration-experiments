package lab.orchestration;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ServerErrorException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@ApplicationScoped
class GitArtifactStore {
    private static final Duration GIT_TIMEOUT = Duration.ofSeconds(120);
    private static final String AUTHOR = "agent-orchestrator";
    private static final String EMAIL = "orchestrator@local";

    record Prepared(Map<String, RepositoryState> repositories) {}
    record RepositoryState(Plan.Repository definition, Path cache, String baseCommit) {}
    record Materialized(Path workspace, String inputCommit) {}
    record Artifact(String repository, String inputCommit, String commit, String ref) {}

    private final LabConfig config;
    private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    GitArtifactStore(LabConfig config) {
        this.config = config;
    }

    Prepared prepare(List<Plan.Repository> repositories) {
        var validated = PlanValidator.validateRepositories(repositories);
        if (validated.isEmpty()) {
            return new Prepared(Map.of());
        }
        var states = new LinkedHashMap<String, RepositoryState>();
        for (var repository : validated) {
            states.put(repository.id(), prepare(repository));
        }
        return new Prepared(Map.copyOf(states));
    }

    Materialized materialize(RepositoryState repository, Plan.Task task,
                             List<Artifact> inputs, Path root) throws IOException, InterruptedException {
        var commits = inputs.stream()
                .filter(input -> input.repository().equals(repository.definition().id()))
                .map(Artifact::commit).distinct().toList();
        String start = commits.isEmpty() ? repository.baseCommit() : commits.getFirst();
        Path workspace = root.resolve(task.id() + "-" + UUID.randomUUID());
        var lock = lock(repository.cache());
        lock.lock();
        try {
            git(repository.cache(), List.of("worktree", "add", "--detach", workspace.toString(), start));
            try {
                excludeOrchestrationMetadata(workspace);
                for (String commit : commits.stream().skip(1).toList()) {
                    git(workspace, identified(List.of("merge", "--no-edit", commit)));
                }
                String inputCommit = gitOutput(workspace, List.of("rev-parse", "HEAD"));
                return new Materialized(workspace, inputCommit);
            } catch (RuntimeException error) {
                removeWorktree(repository.cache(), workspace);
                throw error;
            }
        } finally {
            lock.unlock();
        }
    }

    private static void excludeOrchestrationMetadata(Path workspace) throws IOException, InterruptedException {
        String gitDirText = gitOutput(workspace, List.of("rev-parse", "--git-common-dir"));
        Path gitDir = Path.of(gitDirText);
        if (!gitDir.isAbsolute()) {
            gitDir = workspace.resolve(gitDir).normalize();
        }
        Path exclude = gitDir.resolve("info").resolve("exclude");
        Files.createDirectories(exclude.getParent());
        String marker = "/.orchestration/";
        String existing = Files.exists(exclude) ? Files.readString(exclude) : "";
        if (!existing.lines().anyMatch(marker::equals)) {
            String prefix = existing.isEmpty() || existing.endsWith("\n") ? "" : "\n";
            Files.writeString(exclude, prefix + marker + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }

    Artifact capture(RepositoryState repository, UUID executionId, String taskId,
                     Materialized materialized) throws IOException, InterruptedException {
        var lock = lock(repository.cache());
        lock.lock();
        try {
            String status = gitOutput(materialized.workspace(), List.of("status", "--porcelain"));
            if (!status.isBlank()) {
                git(materialized.workspace(), List.of("add", "-A"));
                git(materialized.workspace(), identified(List.of("commit", "-m",
                        "Resultado da tarefa " + taskId)));
            }
            String commit = gitOutput(materialized.workspace(), List.of("rev-parse", "HEAD"));
            String ref = "refs/orchestration/" + executionId + "/" + repository.definition().id() + "/" + taskId;
            git(repository.cache(), List.of("update-ref", ref, commit));
            return new Artifact(repository.definition().id(), materialized.inputCommit(), commit, ref);
        } finally {
            lock.unlock();
        }
    }

    private RepositoryState prepare(Plan.Repository repository) {
        try {
            var root = Files.createDirectories(config.repositoryCacheRoot()).toRealPath();
            String location = normalizeLocation(repository.location().trim());
            Path cache = root.resolve(sha256(location) + ".git");
            var lock = lock(cache);
            lock.lock();
            try {
                if (!Files.isDirectory(cache)) {
                    git(null, List.of("init", "--bare", cache.toString()));
                }
                git(cache, List.of("fetch", "--no-tags", "--prune", location,
                        "+refs/heads/*:refs/upstream/heads/*"));
                String base = resolve(repository.ref(), cache);
                return new RepositoryState(repository, cache, base);
            } finally {
                lock.unlock();
            }
        } catch (IOException error) {
            throw new ServerErrorException("Não foi possível preparar o cache Git.", 503, error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ServerErrorException("Preparação Git interrompida.", 503, error);
        }
    }

    private static String normalizeLocation(String location) {
        if (isRemote(location)) {
            return location;
        }
        try {
            Path source = Path.of(location).toRealPath();
            if (!Files.isDirectory(source)) {
                throw new IllegalArgumentException("Localização Git não é um diretório: " + location);
            }
            return source.toString();
        } catch (InvalidPathException | IOException error) {
            throw new IllegalArgumentException("Localização Git inválida: " + location, error);
        }
    }

    private static boolean isRemote(String location) {
        return location.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*") || location.matches("^\\S+@\\S+:.+");
    }

    private static String resolve(String requested, Path cache) throws IOException, InterruptedException {
        String normalized = requested.trim();
        if (normalized.startsWith("refs/heads/")) {
            normalized = normalized.substring("refs/heads/".length());
        } else if (normalized.startsWith("origin/")) {
            normalized = normalized.substring("origin/".length());
        }
        if (normalized.matches("(?i)[0-9a-f]{40,64}")) {
            String commit = tryGitOutput(cache, List.of("rev-parse", "--verify", normalized + "^{commit}"));
            if (commit != null) {
                return commit;
            }
        }
        String candidate = "refs/upstream/heads/" + normalized;
        String commit = tryGitOutput(cache, List.of("rev-parse", "--verify", candidate + "^{commit}"));
        if (commit == null) {
            throw new IllegalArgumentException("Referência Git não encontrada no cache: " + requested);
        }
        return commit;
    }

    private void removeWorktree(Path cache, Path workspace) {
        try {
            git(cache, List.of("worktree", "remove", "--force", workspace.toString()));
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | IOException ignored) {
        }
    }

    private ReentrantLock lock(Path cache) {
        return locks.computeIfAbsent(cache.toString(), key -> new ReentrantLock(true));
    }

    private static List<String> identified(List<String> arguments) {
        var command = new ArrayList<String>();
        command.add("-c");
        command.add("user.name=" + AUTHOR);
        command.add("-c");
        command.add("user.email=" + EMAIL);
        command.addAll(arguments);
        return command;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String gitOutput(Path directory, List<String> arguments) throws IOException, InterruptedException {
        var result = runGit(directory, arguments);
        if (result.status() != 0) {
            throw failure(arguments, result);
        }
        return result.output().trim();
    }

    private static String tryGitOutput(Path directory, List<String> arguments) throws IOException, InterruptedException {
        var result = runGit(directory, arguments);
        return result.status() == 0 ? result.output().trim() : null;
    }

    private static void git(Path directory, List<String> arguments) throws IOException, InterruptedException {
        var result = runGit(directory, arguments);
        if (result.status() != 0) {
            throw failure(arguments, result);
        }
    }

    private static IllegalStateException failure(List<String> arguments, Result result) {
        String output = result.output().replace('\n', ' ')
                .replaceAll("(?i)([a-z][a-z0-9+.-]*://)[^\\s/@]+@", "$1***@");
        int length = Math.min(output.length(), 500);
        return new IllegalStateException("git " + arguments.getFirst() + " falhou: " + output.substring(0, length));
    }

    private static Result runGit(Path directory, List<String> arguments) throws IOException, InterruptedException {
        var command = new ArrayList<String>();
        command.add("git");
        if (directory != null) {
            command.add("-C");
            command.add(directory.toString());
        }
        command.addAll(arguments);
        Path outputFile = Files.createTempFile("orchestration-git-", ".log");
        try {
            var builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.redirectOutput(outputFile.toFile());
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            var process = builder.start();
            boolean finished = process.waitFor(GIT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor();
                return new Result(-1, "timeout");
            }
            String output = Files.exists(outputFile) ? Files.readString(outputFile) : "";
            return new Result(process.exitValue(), output);
        } finally {
            Files.deleteIfExists(outputFile);
        }
    }

    private record Result(int status, String output) {}
}
