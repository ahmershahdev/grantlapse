package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.engines.MysqlGrants;
import dev.ahmershah.grantlapse.engines.PostgresGrants;
import io.fabric8.kubernetes.client.KubernetesClient;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

@Path("/v1/requests/{name: [a-z0-9][a-z0-9.-]{0,252}}/credential")
@Produces(MediaType.APPLICATION_JSON)
@DecisionProtection
public class CredentialEndpoint {
  private final KubernetesClient client;
  private final DecisionIdentity identity;

  public CredentialEndpoint(KubernetesClient client, DecisionIdentity identity) {
    this.client = client;
    this.identity = identity;
  }

  public record Credential(
      String username,
      String password,
      String engine,
      String host,
      int port,
      String database,
      String expiresAt) {
    @Override
    public String toString() {
      return "Credential[redacted]";
    }
  }

  @GET
  public Credential credential(
      @PathParam("name") String name,
      @QueryParam("uid") String uid,
      @HeaderParam("Authorization") String bearer,
      @Context SecurityContext transport) {
    if (!transport.isSecure()) throw new ForbiddenException("Use HTTPS");
    return read(name, uid, identity.authenticate(bearer));
  }

  Credential read(String name, String uid, DecisionIdentity.Actor actor) {
    String namespace = client.getNamespace();
    var reference = client.resources(AccessRequest.class).inNamespace(namespace).withName(name);
    var request = reference.get();
    if (request == null
        || !Objects.equals(uid, request.getMetadata().getUid())
        || !actor.username().equals(request.getSpec().requester())) throw new NotFoundException();
    var status = request.getStatus();
    if (!active(request, actor)) throw new ClientErrorException("Access is no longer active", 409);
    var requestId = UUID.fromString(uid);
    String secretName = RequestSecrets.name(requestId);
    if (!secretName.equals(status.credentialSecretRef()))
      throw new ServiceUnavailableException("Credential unavailable");
    var secret = client.secrets().inNamespace(namespace).withName(secretName).get();
    if (secret == null
        || secret.getMetadata().getDeletionTimestamp() != null
        || !Boolean.TRUE.equals(secret.getImmutable())
        || !"Opaque".equals(secret.getType())
        || secret.getData() == null
        || secret.getMetadata().getOwnerReferences() == null
        || secret.getMetadata().getOwnerReferences().size() != 1
        || !secret.getMetadata().getOwnerReferences().stream()
            .anyMatch(
                owner ->
                    uid.equals(owner.getUid())
                        && name.equals(owner.getName())
                        && Boolean.TRUE.equals(owner.getController())
                        && "AccessRequest".equals(owner.getKind())
                        && "grantlapse.ahmershah.dev/v1alpha1".equals(owner.getApiVersion()))) {
      throw new ServiceUnavailableException("Credential unavailable");
    }
    if (status.serverRef() == null) throw new ServiceUnavailableException("Database unavailable");
    var server =
        client
            .resources(DatabaseServer.class)
            .inNamespace(namespace)
            .withName(status.serverRef())
            .get();
    if (server == null || !Objects.equals(status.serverUid(), server.getMetadata().getUid())) {
      throw new ServiceUnavailableException("Database unavailable");
    }
    var latest = reference.get();
    if (latest == null
        || !uid.equals(latest.getMetadata().getUid())
        || !request
            .getMetadata()
            .getResourceVersion()
            .equals(latest.getMetadata().getResourceVersion())
        || !active(latest, actor)) throw new ClientErrorException("Access changed", 409);
    var spec = server.getSpec();
    try {
      String username = decode(secret.getData().get("username"));
      String password = decode(secret.getData().get("password"));
      String expected =
          "MySQL".equals(spec.engine())
              ? MysqlGrants.username(requestId)
              : PostgresGrants.username(requestId);
      if (!expected.equals(username) || !password.matches("[A-Za-z0-9_-]{43}")) {
        throw new IllegalArgumentException();
      }
      return new Credential(
          username,
          password,
          spec.engine(),
          spec.host(),
          spec.port(),
          spec.database(),
          status.expiresAt());
    } catch (IllegalArgumentException invalid) {
      throw new ServiceUnavailableException("Credential unavailable");
    }
  }

  private static boolean active(AccessRequest request, DecisionIdentity.Actor actor) {
    var status = request.getStatus();
    return request.getMetadata().getDeletionTimestamp() == null
        && status != null
        && "Active".equals(status.phase())
        && actor.username().equals(status.verifiedRequester())
        && status.expiresAt() != null
        && Instant.now().isBefore(Instant.parse(status.expiresAt()));
  }

  private static String decode(String value) {
    if (value == null) throw new IllegalArgumentException("Missing credential");
    return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
  }
}
