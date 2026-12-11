package lab.orchestration;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestProfile(LabTest.Profile.class)
class LabTest {
    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            var cfg = new HashMap<String, String>();
            cfg.put("orchestration.llm-enabled", "true");
            cfg.put("orchestration.planning-agent", "");
            cfg.put("orchestration.workspace-root", "target/test-workspaces");
            cfg.put("orchestration.permission-timeout", "3s");
            cfg.put("orchestration.repository-cache-root", "target/test-repository-cache");
            for (String agent : List.of("devin", "codex")) {
                String prefix = "orchestration.agents." + agent + ".";
                cfg.put(prefix + "command", Path.of(System.getProperty("java.home"), "bin", "java").toString());
                cfg.put(prefix + "arguments", "-cp," + System.getProperty("surefire.test.class.path")
                        + "," + ScriptedAgent.class.getName());
            }
            return cfg;
        }
    }

    @Test
    void directDelegationProducesFileAndAcpEvidence() throws Exception {
        String id = direct("WRITE_FIXTURE");
        var result = waitFor(id, r -> hasStatus(r, "COMPLETED"));
        result.then().body("tasks[0].result.protocolVersion", is(1))
                .body("tasks[0].events", hasItem("AgentMessageChunk"));
        assertEquals("ACP-42\n", Files.readString(Path.of(result.path("tasks[0].workspace"), "demo.txt")));
    }

    @Test
    void deterministicPlanRespectsTaskApprovalAndTransfersResult() throws Exception {
        String id = post("/plans", """
                {"goal":"Demo","tasks":[
                  {"id":"second","agentId":"codex","instruction":"Verifique","dependsOn":["first"],"approvalRequired":true},
                  {"id":"first","agentId":"devin","instruction":"WRITE_FIXTURE"}]}""")
                .then().statusCode(202).extract().path("id");
        waitFor(id, r -> "NEEDS_APPROVAL".equals(r.path("tasks[0].status")));
        post("/executions/" + id + "/tasks/second/decision", "{\"approved\":true}").then().statusCode(200);
        var result = waitFor(id, r -> hasStatus(r, "COMPLETED"));
        result.then().body("tasks[0].result.text", containsString("Resultado de first:\nACP-42"))
                .body("tasks[0].result.sessionId", not(equalTo(result.path("tasks[1].result.sessionId"))));
        assertNotEquals(result.jsonPath().getString("tasks[0].workspace"), result.jsonPath().getString("tasks[1].workspace"));
    }

    @Test
    void gitRepositoriesMaterializeDependencyArtifactsInDependentWorktree() throws Exception {
        assertGitHandoff("WRITE_REPO_FILE");
    }

    @Test
    void gitRepositoriesPreserveCommitCreatedByAgent() throws Exception {
        assertGitHandoff("WRITE_AND_COMMIT_REPO_FILE");
    }

    private void assertGitHandoff(String instruction) throws Exception {
        Path repository = gitRepository();
        var body = Map.of(
                "goal", "Git handoff",
                "repositories", List.of(Map.of(
                        "id", "demo",
                        "location", repository.toAbsolutePath().toString(),
                        "ref", "main")),
                "tasks", List.of(
                        Map.of("id", "first", "agentId", "codex", "repository", "demo",
                                "instruction", instruction, "dependsOn", List.of(),
                                "approvalRequired", false),
                        Map.of("id", "second", "agentId", "devin", "repository", "demo",
                                "instruction", "VERIFY_REPO_FILE", "dependsOn", List.of("first"),
                                "approvalRequired", false)));
        String id = post("/plans", body).then().statusCode(202).extract().path("id");
        var result = waitFor(id, r -> hasStatus(r, "COMPLETED"));
        String firstWorkspace = result.path("tasks.find { it.id == 'first' }.workspace");
        String secondWorkspace = result.path("tasks.find { it.id == 'second' }.workspace");
        String firstInput = result.path("tasks.find { it.id == 'first' }.artifact.inputCommit");
        String firstCommit = result.path("tasks.find { it.id == 'first' }.artifact.commit");
        String secondInput = result.path("tasks.find { it.id == 'second' }.artifact.inputCommit");
        String secondCommit = result.path("tasks.find { it.id == 'second' }.artifact.commit");
        String firstRef = result.path("tasks.find { it.id == 'first' }.artifact.ref");
        assertNotEquals(firstWorkspace, secondWorkspace);
        assertNotEquals(firstInput, firstCommit);
        assertEquals(firstCommit, secondInput);
        assertEquals(firstCommit, secondCommit);
        assertTrue(firstRef.startsWith("refs/orchestration/" + id + "/demo/first"));
        assertEquals("seed\n", Files.readString(Path.of(secondWorkspace, "seed.txt")));
        assertEquals("artifact-42\n", Files.readString(Path.of(secondWorkspace, "git-artifact.txt")));
    }

    @Test
    void overlappingTasksExposeTwoConcurrentPermissionsAndIndependentDecisions() throws Exception {
        String id = post("/plans", """
                {"goal":"Demo","tasks":[
                  {"id":"first","agentId":"devin","instruction":"ASK_PERMISSION"},
                  {"id":"second","agentId":"codex","instruction":"ASK_PERMISSION"}]}""")
                .then().statusCode(202).extract().path("id");
        var overlapping = waitFor(id, r -> r.jsonPath().getList("permissions").size() == 2);
        String first = overlapping.path("permissions.find { it.taskId == 'first' }.id");
        String second = overlapping.path("permissions.find { it.taskId == 'second' }.id");
        post("/executions/" + id + "/permissions/" + first, "{\"optionId\":\"once\"}").then().statusCode(200);
        post("/executions/" + id + "/permissions/" + second, "{\"optionId\":\"reject\"}").then().statusCode(200);
        waitFor(id, r -> hasStatus(r, "COMPLETED")).then().body("permissions", empty());
    }

    @Test
    void cancelsRunWithPendingPermission() throws Exception {
        String id = direct("ASK_PERMISSION");
        waitFor(id, r -> !r.jsonPath().getList("permissions").isEmpty());
        post("/executions/" + id + "/cancel", "{}").then().statusCode(200);
        waitFor(id, r -> hasStatus(r, "CANCELLED")).then().body("permissions", empty());
    }

    @Test
    void timesOutPermissionAndSkipsFailedDependency() throws Exception {
        String id = direct("ASK_PERMISSION");
        waitFor(id, r -> hasStatus(r, "COMPLETED")).then()
                .body("tasks[0].result.text", containsString("PermissionCancelled"));
        String failed = post("/plans", """
                {"goal":"Demo","tasks":[
                  {"id":"dependent","agentId":"codex","instruction":"WRITE_FIXTURE","dependsOn":["root"]},
                  {"id":"root","agentId":"devin","instruction":"FAIL_TASK"}]}""")
                .then().statusCode(202).extract().path("id");
        waitFor(failed, r -> hasStatus(r, "FAILED")).then().body("tasks[0].status", is("SKIPPED"));
    }

    @Test
    void validatesModelPlanAndWaitsForGovernance() throws Exception {
        post("/intentions", "{\"intention\":\"MOSTRAR_CICLO\"}").then().statusCode(400);
        String id = post("/intentions", "{\"intention\":\"Crie o arquivo da demo\"}")
                .then().statusCode(202).body("status", is("NEEDS_APPROVAL"))
                .body("tasks[0].status", is("PENDING")).extract().path("id");
        post("/executions/" + id + "/decision", "{\"approved\":true}").then().statusCode(200);
        waitFor(id, r -> hasStatus(r, "COMPLETED"));
    }

    @Test
    void rejectsUnknownAgentBeforeLaunching() {
        post("/direct", "{\"agentId\":\"outside\",\"instruction\":\"test\"}").then().statusCode(400);
    }

    @Test
    void controlledToolExecutesOnlyOnceAndReturnsObservedResult() {
        post("/tool-trials", "{\"agentId\":\"codex\",\"instruction\":\"WRITE_FIXTURE\"}")
                .then().statusCode(200)
                .body("summary", is("Resumo controlado."))
                .body("execution.status", is("COMPLETED"))
                .body("execution.tasks", hasSize(1))
                .body("execution.tasks[0].result.text", containsString("ACP-42"));
    }

    private static Path gitRepository() throws Exception {
        Files.createDirectories(Path.of("target"));
        Path repository = Files.createTempDirectory(Path.of("target"), "git-source-");
        command(repository, "git", "init", "-q", "-b", "main");
        Files.writeString(repository.resolve("seed.txt"), "seed\n");
        command(repository, "git", "config", "user.name", "Fixture");
        command(repository, "git", "config", "user.email", "fixture@local");
        command(repository, "git", "add", "seed.txt");
        command(repository, "git", "commit", "-q", "-m", "initial");
        return repository;
    }

    private static void command(Path directory, String... command) throws Exception {
        var process = new ProcessBuilder(command).directory(directory.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        int status = process.waitFor();
        if (status != 0) {
            throw new AssertionError(String.join(" ", command) + " failed: " + output);
        }
    }

    private static String direct(String instruction) {
        return post("/direct", Map.of("agentId", "devin", "instruction", instruction))
                .then().statusCode(202).extract().path("id");
    }

    private static Response post(String path, Object body) {
        return given().contentType("application/json").body(body).post("/lab" + path);
    }

    private static boolean hasStatus(Response response, String status) {
        return status.equals(response.path("status"));
    }

    private static Response waitFor(String id, Predicate<Response> condition) throws InterruptedException {
        Instant end = Instant.now().plus(Duration.ofSeconds(20));
        Response response;
        do {
            response = given().get("/lab/executions/" + id);
            if (condition.test(response)) {
                return response;
            }
            Thread.sleep(50);
        } while (Instant.now().isBefore(end));
        throw new AssertionError(response.asString());
    }
}
