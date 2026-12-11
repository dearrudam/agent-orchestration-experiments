package lab.orchestration;

import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Path("/lab")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RunOnVirtualThread
public class LabResource {
    public record Direct(String agentId, String instruction, String repository,
                         List<Plan.Repository> repositories) {}
    public record Intention(String intention, List<Plan.Repository> repositories) {}
    public record Decision(Boolean approved) {}
    public record PermissionDecision(String optionId) {}

    private final AgentRegistry registry;
    private final Orchestrator orchestrator;
    private final Planning planning;

    LabResource(AgentRegistry registry, Orchestrator orchestrator, Planning planning) {
        this.registry = registry;
        this.orchestrator = orchestrator;
        this.planning = planning;
    }

    @GET
    @Path("/agents")
    public List<AgentRegistry.Summary> agents() {
        return registry.summaries();
    }

    @POST
    @Path("/direct")
    public Response direct(Direct request) {
        return accepted(orchestrator.submit(singleTask(request), "direct", false));
    }

    @POST
    @Path("/plans")
    public Response deterministic(Plan plan) {
        return accepted(orchestrator.submit(plan, "deterministic", false));
    }

    @POST
    @Path("/intentions")
    public Response planned(Intention request) {
        return accepted(planning.plan(request == null ? null : request.intention(),
                request == null ? null : request.repositories()));
    }

    @POST
    @Path("/tool-trials")
    public Planning.TrialResult toolTrial(Direct request) {
        return planning.delegate(singleTask(request));
    }

    @GET
    @Path("/executions/{id}")
    public Orchestrator.Execution execution(@PathParam("id") UUID id) {
        return orchestrator.get(id).view();
    }

    @POST
    @Path("/executions/{id}/decision")
    public Orchestrator.Execution decidePlan(@PathParam("id") UUID id, Decision decision) {
        return orchestrator.get(id).decidePlan(approved(decision));
    }

    @POST
    @Path("/executions/{id}/tasks/{task}/decision")
    public Orchestrator.Execution decideTask(@PathParam("id") UUID id, @PathParam("task") String task,
                                               Decision decision) {
        return orchestrator.get(id).decideTask(task, approved(decision));
    }

    @POST
    @Path("/executions/{id}/permissions/{permission}")
    public Orchestrator.Execution decidePermission(@PathParam("id") UUID id,
            @PathParam("permission") UUID permission, PermissionDecision decision) {
        if (decision == null) {
            throw new IllegalArgumentException("Informe optionId ou null para cancelar.");
        }
        return orchestrator.get(id).decidePermission(permission, decision.optionId());
    }

    @POST
    @Path("/executions/{id}/cancel")
    public Orchestrator.Execution cancel(@PathParam("id") UUID id) {
        return orchestrator.get(id).cancel();
    }

    @ServerExceptionMapper
    public Response invalid(IllegalArgumentException exception) {
        return Response.status(400).entity(Map.of("error", exception.getMessage())).build();
    }

    private static boolean approved(Decision decision) {
        if (decision == null || decision.approved() == null) {
            throw new IllegalArgumentException("Informe approved.");
        }
        return decision.approved();
    }

    private static Response accepted(Orchestrator.Run run) {
        return Response.accepted(run.view()).build();
    }

    private static Plan singleTask(Direct request) {
        if (request == null) {
            throw new IllegalArgumentException("Informe agente e instrução.");
        }
        return new Plan("Delegação direta", List.of(new Plan.Task("direct", request.agentId(),
                request.instruction(), List.of(), false, request.repository())), request.repositories());
    }
}
