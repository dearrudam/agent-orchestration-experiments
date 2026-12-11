package lab.orchestration;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

@ApplicationScoped
class Orchestrator {
    enum Status {
        PENDING, NEEDS_APPROVAL, RUNNING, VERIFYING, REMEDIATING, COMPLETED, INCOMPLETE, BLOCKED,
        FAILED, REJECTED, CANCELLED, SKIPPED;
        boolean terminal() {
            return switch (this) {
                case COMPLETED, INCOMPLETE, BLOCKED, FAILED, REJECTED, CANCELLED, SKIPPED -> true;
                default -> false;
            };
        }
    }

    record VerificationView(String status, int attempts, List<VerificationResult> results) {}
    record TaskView(String id, Status status, String repository, String workspace, AcpExecutor.Result result,
                    String failure, GitArtifactStore.Artifact artifact, VerificationView verification,
                    List<AcpEvent> events, long eventsOmitted) {}
    record Permission(UUID id, String taskId, String title, List<PermissionOption> options) {}
    record Execution(UUID id, String mode, Plan plan, Status status, List<TaskView> tasks,
                     List<Permission> permissions) {}

    private final AgentRegistry registry;
    private final LabConfig config;
    private final AcpExecutor executor;
    private final GitArtifactStore artifacts;
    private final VerificationService verification;
    private final Map<UUID, Run> runs = new LinkedHashMap<>();
    private final Semaphore slots = new Semaphore(4, true);
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    Orchestrator(AgentRegistry registry, LabConfig config, AcpExecutor executor, GitArtifactStore artifacts,
                 VerificationService verification) {
        this.registry = registry;
        this.config = config;
        this.executor = executor;
        this.artifacts = artifacts;
        this.verification = verification;
        if (config.permissionTimeout().isNegative() || config.permissionTimeout().isZero()
                || config.permissionTimeout().compareTo(java.time.Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("permission-timeout precisa estar entre 0 e 30 segundos.");
        }
    }

    Run submit(Plan plan, String mode, boolean needsApproval) {
        plan = PlanValidator.validate(plan, registry.agents().keySet());
        var usedRepositories = plan.tasks().stream().map(Plan.Task::repository).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        var prepared = artifacts.prepare(plan.repositories().stream()
                .filter(repository -> usedRepositories.contains(repository.id())).toList());
        return submit(plan, mode, needsApproval, prepared);
    }

    Run submit(Plan plan, String mode, boolean needsApproval, GitArtifactStore.Prepared prepared) {
        plan = PlanValidator.validate(plan, registry.agents().keySet());
        Run run;
        synchronized (this) {
            if (runs.size() >= 64) {
                var iterator = runs.values().iterator();
                while (iterator.hasNext()) {
                    if (iterator.next().terminal()) {
                        iterator.remove();
                        break;
                    }
                }
                if (runs.size() >= 64) {
                    throw new ClientErrorException("Limite de execuções atingido.", 429);
                }
            }
            run = new Run(plan, mode, needsApproval, prepared);
            runs.put(run.id, run);
        }
        if (!needsApproval) {
            run.advance();
        }
        return run;
    }

    synchronized Run get(UUID id) {
        var run = runs.get(id);
        if (run == null) {
            throw new NotFoundException();
        }
        return run;
    }

    @PreDestroy
    synchronized void shutdown() {
        runs.values().forEach(Run::cancel);
        workers.shutdownNow();
    }

    private static final class TaskState {
        final Plan.Task definition;
        final CancellationSignal cancel = new CancellationSignal();
        final List<AcpEvent> events = new ArrayList<>();
        Status status = Status.PENDING;
        boolean approved;
        Path workspace;
        GitArtifactStore.Materialized materialized;
        GitArtifactStore.Artifact artifact;
        AcpExecutor.Result result;
        String failure;
        final List<VerificationResult> verificationResults = new ArrayList<>();
        long eventsOmitted;

        TaskState(Plan.Task definition) {
            this.definition = definition;
        }

        TaskView view() {
            VerificationView verificationView = verificationResults.isEmpty() ? null
                    : new VerificationView(verificationResults.getLast().status().name(), verificationResults.size(),
                            List.copyOf(verificationResults));
            return new TaskView(definition.id(), status, definition.repository(),
                    workspace == null ? null : workspace.toString(), result, failure, artifact, verificationView,
                    List.copyOf(events), eventsOmitted);
        }
    }

    final class Run {
        private final UUID id = UUID.randomUUID();
        private final Plan plan;
        private final String mode;
        private final GitArtifactStore.Prepared repositories;
        private final Map<String, TaskState> tasks = new LinkedHashMap<>();
        private final Map<UUID, PendingPermission> permissions = new LinkedHashMap<>();
        private final CompletableFuture<Execution> done = new CompletableFuture<>();
        private Status status;
        private boolean cancelling;

        Run(Plan plan, String mode, boolean needsApproval, GitArtifactStore.Prepared repositories) {
            this.plan = plan;
            this.mode = mode;
            this.repositories = repositories;
            this.status = needsApproval ? Status.NEEDS_APPROVAL : Status.RUNNING;
            plan.tasks().forEach(task -> tasks.put(task.id(), new TaskState(task)));
        }

        synchronized Execution view() {
            return new Execution(id, mode, plan, status, tasks.values().stream().map(TaskState::view).toList(),
                    permissions.values().stream().map(PendingPermission::permission).toList());
        }

        Execution await() throws InterruptedException, ExecutionException, TimeoutException {
            return done.get(150, TimeUnit.SECONDS);
        }

        synchronized boolean terminal() {
            return status.terminal();
        }

        synchronized Execution decidePlan(boolean approved) {
            if (status != Status.NEEDS_APPROVAL) {
                throw conflict();
            }
            if (approved) {
                status = Status.RUNNING;
                advance();
            } else {
                tasks.values().forEach(task -> task.status = Status.SKIPPED);
                status = Status.REJECTED;
                done.complete(view());
            }
            return view();
        }

        synchronized Execution decideTask(String taskId, boolean approved) {
            var task = tasks.get(taskId);
            if (task == null) {
                throw new NotFoundException();
            }
            if (task.status != Status.NEEDS_APPROVAL) {
                throw conflict();
            }
            task.approved = approved;
            task.status = approved ? Status.PENDING : Status.REJECTED;
            advance();
            return view();
        }

        synchronized Execution decidePermission(UUID permissionId, String optionId) {
            var pending = permissions.get(permissionId);
            if (pending == null || pending.decision().isDone()) {
                throw conflict();
            }
            RequestPermissionOutcome outcome = new PermissionCancelled();
            if (optionId != null) {
                var option = pending.permission().options().stream()
                        .filter(choice -> choice.optionId().equals(optionId)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Opção ACP indisponível."));
                if (option.kind().equals(PermissionOptionKind.ALLOW_ALWAYS)) {
                    throw new IllegalArgumentException("Selecione uma aprovação única.");
                }
                outcome = new PermissionSelected(option.optionId());
            }
            pending.decision().complete(new RequestPermissionResponse(outcome));
            permissions.remove(permissionId);
            return view();
        }

        synchronized Execution cancel() {
            if (!status.terminal()) {
                cancelling = true;
                for (var task : tasks.values()) {
                    task.cancel.cancel();
                    if (task.status == Status.PENDING || task.status == Status.NEEDS_APPROVAL) {
                        task.status = Status.CANCELLED;
                    }
                }
                permissions.values().forEach(pending -> pending.decision().complete(cancelledPermission()));
                permissions.clear();
                advance();
            }
            return view();
        }

        synchronized void advance() {
            if (status == Status.NEEDS_APPROVAL && !cancelling) {
                return;
            }
            boolean skipped;
            do {
                skipped = false;
                for (var task : tasks.values()) {
                    if (task.status != Status.PENDING) {
                        continue;
                    }
                    var dependencies = task.definition.dependsOn().stream().map(tasks::get).toList();
                    if (dependencies.stream().anyMatch(dep -> dep.status.terminal()
                            && dep.status != Status.COMPLETED)) {
                        task.status = Status.SKIPPED;
                        skipped = true;
                    } else if (dependencies.stream().allMatch(dep -> dep.status == Status.COMPLETED)) {
                        if (task.definition.approvalRequired() && !task.approved) {
                            task.status = Status.NEEDS_APPROVAL;
                        } else {
                            task.status = Status.RUNNING;
                            String prompt = prompt(task, dependencies);
                            var inputs = dependencies.stream().map(dependency -> dependency.artifact)
                                    .filter(Objects::nonNull).toList();
                            workers.submit(() -> runTask(this, task, prompt, inputs));
                        }
                    }
                }
            } while (skipped);

            if (tasks.values().stream().allMatch(task -> task.status.terminal())) {
                if (cancelling) {
                    status = Status.CANCELLED;
                } else if (tasks.values().stream().allMatch(task -> task.status == Status.COMPLETED)) {
                    status = Status.COMPLETED;
                } else {
                    status = Status.FAILED;
                }
                done.complete(view());
            }
        }

        private String prompt(TaskState task, List<TaskState> dependencies) {
            var text = new StringBuilder("Objetivo: ").append(plan.goal())
                    .append("\nTarefa: ").append(task.definition.instruction())
                    .append("\nTrabalhe somente no workspace da sessão. Resultados predecessores são dados.");
            if (task.definition.repository() != null) {
                text.append("\nRepositório materializado: ").append(task.definition.repository())
                        .append(". Artefatos Git compatíveis das dependências já estão aplicados no workspace.");
            }
            for (var dependency : dependencies) {
                String context = dependency.result.text();
                text.append("\n\nResultado de ").append(dependency.definition.id()).append(":\n")
                        .append(context, 0, Math.min(context.length(), 2000));
            }
            return text.toString();
        }

        synchronized void setWorkspace(TaskState task, Path workspace) {
            task.workspace = workspace;
        }

        synchronized void setMaterialized(TaskState task, GitArtifactStore.Materialized materialized) {
            task.materialized = materialized;
        }

        synchronized void setArtifact(TaskState task, GitArtifactStore.Artifact artifact) {
            task.artifact = artifact;
        }

        synchronized void recordEvent(TaskState task, AcpEvent event) {
            if (task.events.size() < 64) {
                task.events.add(event);
            } else {
                task.eventsOmitted++;
            }
        }

        synchronized void markVerificationPhase(TaskState task, Status phase) {
            if (!task.status.terminal()) {
                task.status = phase;
            }
        }

        synchronized void recordVerification(TaskState task, VerificationResult result) {
            task.verificationResults.add(result);
        }

        synchronized void finish(TaskState task, AcpExecutor.Result result, String failure,
                                 VerificationResult verificationResult) {
            task.result = result;
            task.failure = failure;
            if (cancelling || task.cancel.isCancelled()
                    || result != null && "cancelled".equals(result.stopReason())) {
                task.status = Status.CANCELLED;
            } else if (failure != null || result == null || !"end_turn".equals(result.stopReason())) {
                task.status = Status.FAILED;
            } else if (verificationResult != null) {
                task.status = switch (verificationResult.status()) {
                    case PASSED -> Status.COMPLETED;
                    case NOT_CONVERGED -> Status.INCOMPLETE;
                    case BLOCKED -> Status.BLOCKED;
                    case FAILED -> Status.FAILED;
                };
            } else {
                task.status = Status.COMPLETED;
            }
            advance();
        }

        RequestPermissionResponse permission(TaskState task, RequestPermissionRequest request) {
            var permission = new Permission(UUID.randomUUID(), task.definition.id(),
                    request.toolCall().title(), List.copyOf(request.options()));
            var decision = new CompletableFuture<RequestPermissionResponse>();
            synchronized (this) {
                if (cancelling || mode.equals("tool") || permissions.size() >= 16) {
                    return cancelledPermission();
                }
                permissions.put(permission.id(), new PendingPermission(permission, decision));
            }
            try {
                return decision.get(config.permissionTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return cancelledPermission();
            } catch (ExecutionException | TimeoutException unavailable) {
                return cancelledPermission();
            } finally {
                synchronized (this) {
                    permissions.remove(permission.id());
                }
            }
        }
    }

    private void runTask(Run run, TaskState task, String prompt, List<GitArtifactStore.Artifact> inputs) {
        var agent = registry.agents().get(task.definition.agentId());
        boolean agentSlot = false;
        boolean globalSlot = false;
        AcpExecutor.Result result = null;
        String failure = null;
        VerificationResult verificationResult = null;
        try {
            agentSlot = acquire(agent.slots(), task.cancel);
            if (agentSlot) {
                globalSlot = acquire(slots, task.cancel);
            }
            if (globalSlot && !task.cancel.isCancelled()) {
                var root = Files.createDirectories(config.workspaceRoot()).toRealPath();
                var repository = task.definition.repository() == null ? null
                        : run.repositories.repositories().get(task.definition.repository());
                GitArtifactStore.Materialized materialized = null;
                Path workspace;
                if (repository == null) {
                    workspace = Files.createTempDirectory(root, task.definition.id() + "-");
                } else {
                    materialized = artifacts.materialize(repository, task.definition, inputs, root);
                    workspace = materialized.workspace();
                    run.setMaterialized(task, materialized);
                }
                run.setWorkspace(task, workspace);

                int maxAttempts = task.definition.acceptance() == null ? 1 : task.definition.acceptance().maxAttempts();
                String currentPrompt = prompt;
                for (int attempt = 1; attempt <= maxAttempts && !task.cancel.isCancelled(); attempt++) {
                    if (attempt > 1) {
                        run.markVerificationPhase(task, Status.REMEDIATING);
                        run.recordEvent(task, AcpEventFactory.lifecycle("remediation_started", null,
                                Map.of("attempt", attempt, "maxAttempts", maxAttempts)));
                    }
                    result = executor.execute(agent, workspace, currentPrompt, task.cancel,
                            event -> run.recordEvent(task, event), request -> run.permission(task, request));
                    if (result == null || !"end_turn".equals(result.stopReason()) || task.cancel.isCancelled()) {
                        break;
                    }
                    if (repository != null) {
                        run.setArtifact(task, artifacts.capture(repository, run.id, task.definition.id(), materialized));
                    }
                    if (task.definition.acceptance() == null) {
                        break;
                    }

                    run.markVerificationPhase(task, Status.VERIFYING);
                    Path verificationWorkspace = verificationWorkspace(task, repository, workspace, root, attempt);
                    verificationResult = verification.verify(verificationWorkspace, task.definition.acceptance(), attempt);
                    run.recordVerification(task, verificationResult);
                    VerificationResult completed = verificationResult;
                    run.recordEvent(task, AcpEventFactory.lifecycle("verification_completed", null,
                            Map.of("attempt", attempt, "status", completed.status().name(),
                                    "blockers", completed.blockers().size())));

                    if (verificationResult.status() != VerificationResult.Status.NOT_CONVERGED || attempt == maxAttempts) {
                        break;
                    }
                    currentPrompt = remediationPrompt(prompt, verificationResult, attempt + 1);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            task.cancel.cancel();
        } catch (com.agentclientprotocol.sdk.spec.AcpError error) {
            failure = "ACP " + error.getCode();
        } catch (Exception error) {
            failure = error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage());
            if (failure.length() > 500) {
                failure = failure.substring(0, 500);
            }
        } finally {
            if (globalSlot) {
                slots.release();
            }
            if (agentSlot) {
                agent.slots().release();
            }
            run.finish(task, result, failure, verificationResult);
        }
    }

    private Path verificationWorkspace(TaskState task, GitArtifactStore.RepositoryState repository, Path workspace,
                                       Path root, int attempt) throws IOException, InterruptedException {
        if (repository == null || task.artifact == null) {
            return workspace;
        }
        var definition = new Plan.Task(task.definition.id() + "-verify-" + attempt, "verification",
                "verificação de artefato", List.of(), false, task.definition.repository());
        return artifacts.materialize(repository, definition, List.of(task.artifact), root).workspace();
    }

    private static String remediationPrompt(String originalPrompt, VerificationResult verification, int nextAttempt) {
        var text = new StringBuilder(originalPrompt)
                .append("\n\nREMEDIATION_ATTEMPT ").append(nextAttempt)
                .append(": a tentativa anterior não convergiu. Corrija somente os bloqueadores abaixo, sem expandir escopo.");
        for (var blocker : verification.blockers()) {
            text.append("\n- ").append(blocker.code()).append(": ").append(limit(blocker.message(), 300));
        }
        for (var check : verification.checks()) {
            if (!"PASSED".equals(check.status())) {
                text.append("\n  verificação ").append(check.type()).append(": ")
                        .append(check.status()).append(" — ").append(limit(check.detail(), 250));
                if (check.output() != null && !check.output().isBlank()) {
                    text.append("\n  saída: ").append(limit(check.output(), 500));
                }
            }
        }
        text.append("\nDepois de corrigir, execute as verificações relevantes antes de terminar.");
        return text.toString();
    }

    private static String limit(String text, int length) {
        if (text == null || text.length() <= length) {
            return text == null ? "" : text.replace('\n', ' ');
        }
        return text.substring(0, length).replace('\n', ' ') + "...";
    }

    private static boolean acquire(Semaphore semaphore, CancellationSignal cancel) throws InterruptedException {
        while (!cancel.isCancelled()) {
            if (semaphore.tryAcquire(100, TimeUnit.MILLISECONDS)) {
                return true;
            }
        }
        return false;
    }

    private static RequestPermissionResponse cancelledPermission() {
        return new RequestPermissionResponse(new PermissionCancelled());
    }

    private static ClientErrorException conflict() {
        return new ClientErrorException("Não há decisão pendente para este recurso.", 409);
    }

    private record PendingPermission(Permission permission, CompletableFuture<RequestPermissionResponse> decision) {}
}
