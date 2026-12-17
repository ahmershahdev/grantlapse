package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.client.KubernetesClient;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Path("/v1/dashboard")
@Produces(MediaType.APPLICATION_JSON)
@DecisionProtection
public class DashboardEndpoint {
  private final KubernetesClient client;
  private final DecisionIdentity identity;
  private final AuditStore audit;

  public DashboardEndpoint(KubernetesClient client, DecisionIdentity identity) {
    this(client, identity, null);
  }

  @Inject
  public DashboardEndpoint(KubernetesClient client, DecisionIdentity identity, AuditStore audit) {
    this.client = client;
    this.identity = identity;
    this.audit = audit;
  }

  public record PolicyView(String name, String server, String role, int maxDurationMinutes) {}

  public record RequestView(
      String name,
      String uid,
      String resourceVersion,
      String requester,
      String policy,
      String reason,
      int durationMinutes,
      boolean emergency,
      String phase,
      String expiresAt,
      String credentialSecret,
      List<String> actions) {}

  public record Dashboard(
      String username,
      List<PolicyView> policies,
      List<RequestView> requests,
      boolean auditAvailable) {}

  @GET
  public Dashboard dashboard(
      @HeaderParam("Authorization") String bearer, @Context SecurityContext transport) {
    if (!transport.isSecure()) throw new ForbiddenException("Use HTTPS");
    return forActor(identity.authenticate(bearer));
  }

  Dashboard forActor(DecisionIdentity.Actor actor) {
    var namespace = client.getNamespace();
    Map<String, AccessPolicy> policies =
        client.resources(AccessPolicy.class).inNamespace(namespace).list().getItems().stream()
            .collect(
                Collectors.toMap(policy -> policy.getMetadata().getName(), Function.identity()));
    var available =
        policies.values().stream()
            .filter(policy -> policy.getSpec().requesters().contains(actor.username()))
            .map(
                policy ->
                    new PolicyView(
                        policy.getMetadata().getName(),
                        policy.getSpec().serverRef(),
                        policy.getSpec().role(),
                        policy.getSpec().maxDurationMinutes()))
            .sorted(Comparator.comparing(PolicyView::name))
            .toList();
    var requests = new ArrayList<RequestView>();
    for (var request :
        client.resources(AccessRequest.class).inNamespace(namespace).list().getItems()) {
      var view = view(request, policies.get(request.getSpec().policyRef()), actor);
      if (view != null) requests.add(view);
    }
    requests.sort(Comparator.comparing(RequestView::name));
    return new Dashboard(
        actor.username(), available, List.copyOf(requests), audit != null && audit.enabled());
  }

  private static RequestView view(
      AccessRequest request, AccessPolicy policy, DecisionIdentity.Actor actor) {
    var spec = request.getSpec();
    var status = request.getStatus();
    var metadata = request.getMetadata();
    boolean owner = actor.username().equals(spec.requester());
    boolean approver = policy != null && policy.getSpec().approvers().contains(actor.username());
    if (!owner && !approver && !actor.administrator()) return null;
    String phase = status == null || status.phase() == null ? "Requested" : status.phase();
    var actions = new ArrayList<String>();
    if (status != null && metadata.getDeletionTimestamp() == null) {
      if (phase.equals("Requested")
          && policy != null
          && policy.getSpec().requesters().contains(spec.requester())) {
        boolean confirmed =
            Objects.equals(spec.requester(), status.verifiedRequester())
                && policy.getMetadata().getResourceVersion().equals(status.policyVersion());
        if (owner && !confirmed) actions.add("confirm");
        if (approver && !owner && confirmed) actions.addAll(List.of("approve", "deny"));
      }
      if (List.of("Requested", "Approved", "Active").contains(phase)) actions.add("revoke");
    }
    return new RequestView(
        metadata.getName(),
        metadata.getUid(),
        metadata.getResourceVersion(),
        spec.requester(),
        spec.policyRef(),
        spec.reason(),
        spec.durationMinutes(),
        Boolean.TRUE.equals(spec.emergency()),
        phase,
        status == null ? null : status.expiresAt(),
        owner && phase.equals("Active") && metadata.getDeletionTimestamp() == null
            ? status.credentialSecretRef()
            : null,
        List.copyOf(actions));
  }
}
