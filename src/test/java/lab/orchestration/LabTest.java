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
            cfg.put("orchestration.workspace-root", "target/test-workspaces");
            cfg.put("orchestration.permission-timeout", "3s");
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
