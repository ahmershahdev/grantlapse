package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.Objects;
import java.util.UUID;

@Path("/v1/dashboard/requests")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@DecisionProtection
public class RequestSubmission {
  private final KubernetesClient client;
  private final DecisionIdentity identity;

  public RequestSubmission(KubernetesClient client, DecisionIdentity identity) {
    this.client = client;
    this.identity = identity;
  }

  public record Submission(
      UUID id, String policy, int durationMinutes, String reason, Boolean emergency) {}

  public record Receipt(String name, String uid) {}

  @POST
  public Response submit(
      Submission input,
      @HeaderParam("Authorization") String bearer,
      @Context SecurityContext transport) {
    if (!transport.isSecure()) throw new ForbiddenException("Use HTTPS");
    var actor = identity.authenticate(bearer);
    var spec = validate(input, actor);
    String name = "request-" + input.id();
    String namespace = client.getNamespace();
    var requests = client.resources(AccessRequest.class).inNamespace(namespace);
    var existing = requests.withName(name).get();
    if (existing != null) return receipt(existing, spec, actor, 200);
    var request = new AccessRequest();
    request.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(namespace).build());
    request.setSpec(spec);
    try (var submitter =
        new KubernetesClientBuilder().withConfig(userConfig(bearer.substring(7))).build()) {
      var created =
          submitter
              .resources(AccessRequest.class)
              .inNamespace(namespace)
              .resource(request)
              .create();
      return receipt(created, spec, actor, 201);
    } catch (KubernetesClientException error) {
      if (error.getCode() == 409) {
        var raced = requests.withName(name).get();
        if (raced != null) return receipt(raced, spec, actor, 200);
      }
      if (error.getCode() == 401 || error.getCode() == 403)
        throw new ForbiddenException("Request creation is not permitted");
      throw new ServiceUnavailableException("Request creation unavailable");
    }
  }

  AccessRequest.Spec validate(Submission input, DecisionIdentity.Actor actor) {
    if (input == null
        || input.id() == null
        || input.policy() == null
        || !input.policy().matches("[a-z0-9]([-a-z0-9.]{0,251}[a-z0-9])?")
        || input.reason() == null
        || input.reason().isBlank()
        || input.reason().length() > 512
        || input.durationMinutes() < 1)
      throw new BadRequestException("Enter a policy, duration and reason");
    var policy =
        client
            .resources(AccessPolicy.class)
            .inNamespace(client.getNamespace())
            .withName(input.policy())
            .get();
    if (policy == null || !policy.getSpec().requesters().contains(actor.username()))
      throw new ForbiddenException("Policy unavailable");
    if (input.durationMinutes() > policy.getSpec().maxDurationMinutes())
      throw new BadRequestException("Duration exceeds the policy limit");
    return new AccessRequest.Spec(
        input.policy(),
        input.durationMinutes(),
        input.reason().strip(),
        null,
        Boolean.TRUE.equals(input.emergency()));
  }

  private Config userConfig(String token) {
    var cluster = client.getConfiguration();
    return new ConfigBuilder(Config.empty())
        .withMasterUrl(cluster.getMasterUrl())
        .withNamespace(client.getNamespace())
        .withCaCertData(cluster.getCaCertData())
        .withCaCertFile(cluster.getCaCertFile())
        .withOauthToken(token)
        .withTrustCerts(false)
        .withAutoConfigure(false)
        .withConnectionTimeout(5000)
        .withRequestTimeout(10000)
        .build();
  }

  private static Response receipt(
      AccessRequest stored, AccessRequest.Spec expected, DecisionIdentity.Actor actor, int status) {
    var spec = stored.getSpec();
    if (stored.getMetadata().getDeletionTimestamp() != null
        || !actor.username().equals(spec.requester())
        || !expected.policyRef().equals(spec.policyRef())
        || expected.durationMinutes() != spec.durationMinutes()
        || !expected.reason().equals(spec.reason())
        || !Objects.equals(expected.emergency(), Boolean.TRUE.equals(spec.emergency()))) {
      throw new ClientErrorException(
          "Request identifier already used or admission unavailable", 409);
    }
    return Response.status(status)
        .entity(new Receipt(stored.getMetadata().getName(), stored.getMetadata().getUid()))
        .build();
  }
}
