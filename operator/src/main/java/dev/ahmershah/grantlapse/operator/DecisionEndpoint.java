package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.core.Phase;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.time.Instant;

@Path("/v1/requests/{name: [a-z0-9][a-z0-9.-]{0,252}}/decision")
@Consumes(MediaType.APPLICATION_JSON)
@DecisionProtection
public class DecisionEndpoint {
  private final KubernetesClient client;
  private final DecisionIdentity identity;

  public DecisionEndpoint(KubernetesClient client, DecisionIdentity identity) {
    this.client = client;
    this.identity = identity;
  }

  public record Decision(String uid, String resourceVersion, String action) {}

  @POST
  public Response decide(
      @PathParam("name") String name,
      @HeaderParam("Authorization") String bearer,
      @Context SecurityContext transport,
      Decision decision) {
    if (!transport.isSecure()) {
      throw new ForbiddenException("Use HTTPS");
    }
    var actor = identity.authenticate(bearer);
    if (decision == null
        || decision.uid() == null
        || decision.resourceVersion() == null
        || !java.util.Set.of("confirm", "approve", "deny", "revoke")
            .contains(decision.action() == null ? "" : decision.action())) {
      throw new BadRequestException("Expected the request UID, resourceVersion and a decision");
    }
    try {
      recordDecision(name, actor, decision);
    } catch (KubernetesClientException e) {
      if (e.getCode() == 409) {
        throw new ClientErrorException("Request changed", 409);
      }
      throw new ServiceUnavailableException("Decision storage unavailable");
    }
    return Response.noContent().header("Cache-Control", "no-store").build();
  }

  void recordDecision(String name, DecisionIdentity.Actor principal, Decision decision) {
    var actor = principal.username();
    var ns = client.getNamespace();
    var request = client.resources(AccessRequest.class).inNamespace(ns).withName(name).get();
    if (request == null) {
      throw new NotFoundException();
    }
    var metadata = request.getMetadata();
    var spec = request.getSpec();
    var policy =
        client.resources(AccessPolicy.class).inNamespace(ns).withName(spec.policyRef()).get();
    var status = request.getStatus();
    if (metadata.getDeletionTimestamp() != null
        || !decision.uid().equals(metadata.getUid())
        || !decision.resourceVersion().equals(metadata.getResourceVersion())
        || status == null) {
      throw new ClientErrorException("Reload the request", 409);
    }
    if ("revoke".equals(decision.action())) {
      var requester =
          status.verifiedRequester() != null ? status.verifiedRequester() : spec.requester();
      if (!actor.equals(requester)
          && !principal.administrator()
          && (policy == null || !policy.getSpec().approvers().contains(actor))) {
        throw new ForbiddenException();
      }
      if (!java.util.Set.of("Requested", "Approved", "Active").contains(status.phase())) {
        throw new ClientErrorException("Access has already ended", 409);
      }
      var at = Instant.now();
      request.setStatus(
          AuditTrail.append(request, status.revoked(actor, at), "Revoked", actor, at));
      client.resource(request).lockResourceVersion().replaceStatus();
      return;
    }
    boolean confirm = "confirm".equals(decision.action());
    if (policy == null
        || !policy.getSpec().requesters().contains(spec.requester())
        || (confirm
            ? !actor.equals(spec.requester())
            : actor.equals(spec.requester()) || !policy.getSpec().approvers().contains(actor))) {
      throw new ForbiddenException();
    }
    if (!"Requested".equals(status.phase())
        || (!confirm
            && (!spec.requester().equals(status.verifiedRequester())
                || !policy.getMetadata().getResourceVersion().equals(status.policyVersion())))) {
      throw new ClientErrorException("Reload the confirmed, pending request", 409);
    }
    if (confirm
        && spec.requester().equals(status.verifiedRequester())
        && policy.getMetadata().getResourceVersion().equals(status.policyVersion())) {
      throw new ClientErrorException("Request already confirmed", 409);
    }
    if (confirm && status.audit().size() >= 120) {
      throw new ClientErrorException("Submit a new request after repeated policy changes", 409);
    }
    if (confirm && Boolean.TRUE.equals(spec.emergency())) {
      EmergencyNotice.publish(client, request);
    }
    var phase =
        confirm
            ? Phase.Requested
            : Phase.Requested.transitionTo(
                "approve".equals(decision.action()) ? Phase.Approved : Phase.Denied);
    var decisionTime = Instant.now();
    var next =
        new AccessRequest.Status(
            phase.name(),
            spec.requester(),
            confirm ? null : actor,
            confirm ? null : decisionTime.toString(),
            null,
            null,
            null,
            null,
            policy.getMetadata().getResourceVersion(),
            null);
    request.setStatus(
        AuditTrail.append(
            request, next, confirm ? "Confirmed" : phase.name(), actor, decisionTime));
    client.resource(request).lockResourceVersion().replaceStatus();
  }
}
