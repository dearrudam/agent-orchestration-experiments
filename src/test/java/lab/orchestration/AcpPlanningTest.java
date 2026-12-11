package lab.orchestration;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;

@QuarkusTest
@TestProfile(AcpPlanningTest.Profile.class)
class AcpPlanningTest {
    public static class Profile extends LabTest.Profile {
        @Override
        public Map<String, String> getConfigOverrides() {
            var config = super.getConfigOverrides();
            config.put("orchestration.llm-enabled", "false");
            config.put("orchestration.planning-agent", "devin");
            return config;
        }
    }

    @Test
    void generatesPlanThroughAcpWithoutDirectModelAndWaitsForApproval() {
        given().contentType("application/json").body(Map.of("intention", "Crie o arquivo da demo"))
                .post("/lab/intentions").then().statusCode(202)
                .body("status", is("NEEDS_APPROVAL"))
                .body("tasks[0].id", is("write"))
                .body("tasks[0].status", is("PENDING"));
    }

    @Test
    void rejectsInvalidAgentAndTrailingText() {
        given().contentType("application/json").body(Map.of("intention", "INVALID_AGENT"))
                .post("/lab/intentions").then().statusCode(400);
        given().contentType("application/json").body(Map.of("intention", "INVALID_JSON"))
                .post("/lab/intentions").then().statusCode(502);
    }
}
