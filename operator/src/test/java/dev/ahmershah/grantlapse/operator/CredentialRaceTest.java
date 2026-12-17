package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import dev.ahmershah.grantlapse.engines.PostgresGrants;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.SecurityContext;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient
class CredentialRaceTest {
  KubernetesClient client;
  KubernetesMockServer server;
  private final String uid = UUID.randomUUID().toString();
  private final String targetUid = UUID.randomUUID().toString();

  @Test
  void deniesTransportAndCertificateIdentityFailures() {
    var endpoint =
        new CredentialEndpoint(client, new DecisionIdentity(client, "test", Optional.empty()));
    assertThrows(
        ForbiddenException.class, () -> endpoint.credential("review", uid, null, transport(false)));
    assertThrows(
        NotAuthorizedException.class,
        () -> endpoint.credential("review", uid, null, transport(true)));
    server
        .expect()
        .post()
        .withPath("/apis/authentication.k8s.io/v1/tokenreviews")
        .andReturn(
            201,
            "{\"apiVersion\":\"authentication.k8s.io/v1\",\"kind\":\"TokenReview\",\"status\":{\"authenticated\":true,\"audiences\":[\"test\"],\"user\":{\"username\":\"alice\"}}}")
        .once();
    var current = request(uid, "1", "Active");
    server.expect().get().withPath(requestPath()).andReturn(200, current).times(2);
    server.expect().get().withPath(secretPath()).andReturn(200, secret()).once();
    server.expect().get().withPath(targetPath()).andReturn(200, target()).once();
    assertEquals(
        "PostgreSQL",
        endpoint.credential("review", uid, "Bearer fixture-token", transport(true)).engine());
  }

  @Test
  void checksTheLatestGrantBeforeReleasingTheCredential() {
    var endpoint = new CredentialEndpoint(client, null);
    var actor = new DecisionIdentity.Actor("alice", false);
    var original = request(uid, "1", "Active");
    var path = requestPath();
    var secret = secret();
    var target = target();
    server.expect().get().withPath(path).andReturn(200, original).once();
    server.expect().get().withPath(secretPath()).andReturn(200, secret).once();
    server.expect().get().withPath(targetPath()).andReturn(200, target).once();
    server.expect().get().withPath(path).andReturn(404, "{}").once();
    assertEquals(
        409,
        assertThrows(ClientErrorException.class, () -> endpoint.read("review", uid, actor))
            .getResponse()
            .getStatus());
    for (var latest :
        java.util.List.of(
            request(UUID.randomUUID().toString(), "1", "Active"),
            request(uid, "2", "Active"),
            request(uid, "1", "Revoked"))) {
      server.expect().get().withPath(path).andReturn(200, original).once();
      server.expect().get().withPath(secretPath()).andReturn(200, secret).once();
      server.expect().get().withPath(targetPath()).andReturn(200, target).once();
      server.expect().get().withPath(path).andReturn(200, latest).once();
      assertEquals(
          409,
          assertThrows(ClientErrorException.class, () -> endpoint.read("review", uid, actor))
              .getResponse()
              .getStatus());
    }
    original.getMetadata().setDeletionTimestamp("2026-01-01T00:00:00Z");
    server.expect().get().withPath(path).andReturn(200, original).once();
    assertEquals(
        409,
        assertThrows(ClientErrorException.class, () -> endpoint.read("review", uid, actor))
            .getResponse()
            .getStatus());
  }

  @Test
  void rejectsSecretDeletionAndExplicitlyMissingFields() {
    var endpoint = new CredentialEndpoint(client, null);
    var actor = new DecisionIdentity.Actor("alice", false);
    var deleting =
        new SecretBuilder(secret())
            .editMetadata()
            .withDeletionTimestamp("2026-01-01T00:00:00Z")
            .endMetadata()
            .build();
    server
        .expect()
        .get()
        .withPath(requestPath())
        .andReturn(200, request(uid, "1", "Active"))
        .once();
    server.expect().get().withPath(secretPath()).andReturn(200, deleting).once();
    assertThrows(ServiceUnavailableException.class, () -> endpoint.read("review", uid, actor));
    var mapper = new tools.jackson.databind.ObjectMapper();
    for (var field : java.util.List.of("data", "ownerReferences")) {
      var node = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(secret());
      if (field.equals("data")) node.putNull(field);
      else ((tools.jackson.databind.node.ObjectNode) node.get("metadata")).putNull(field);
      server
          .expect()
          .get()
          .withPath(requestPath())
          .andReturn(200, request(uid, "1", "Active"))
          .once();
      server.expect().get().withPath(secretPath()).andReturn(200, node.toString()).once();
      assertThrows(ServiceUnavailableException.class, () -> endpoint.read("review", uid, actor));
    }
  }

  private AccessRequest request(String requestUid, String version, String phase) {
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder()
            .withNamespace(client.getNamespace())
            .withName("review")
            .withUid(requestUid)
            .withResourceVersion(version)
            .build());
    request.setSpec(new AccessRequest.Spec("reader", 5, "Review", "alice"));
    request.setStatus(
        new AccessRequest.Status(
            phase,
            "alice",
            "bob",
            Instant.now().toString(),
            Instant.now().plusSeconds(180).toString(),
            "reports",
            targetUid,
            "reader",
            "version",
            RequestSecrets.name(UUID.fromString(uid))));
    return request;
  }

  private DatabaseServer target() {
    var target = new DatabaseServer();
    target.setMetadata(
        new ObjectMetaBuilder()
            .withNamespace(client.getNamespace())
            .withName("reports")
            .withUid(targetUid)
            .build());
    target.setSpec(
        new DatabaseServer.Spec("PostgreSQL", "db.example.test", 5432, "reports", "admin"));
    return target;
  }

  private io.fabric8.kubernetes.api.model.Secret secret() {
    var owner =
        new OwnerReferenceBuilder()
            .withApiVersion("grantlapse.ahmershah.dev/v1alpha1")
            .withKind("AccessRequest")
            .withName("review")
            .withUid(uid)
            .withController(true)
            .build();
    return new SecretBuilder()
        .withNewMetadata()
        .withNamespace(client.getNamespace())
        .withName(RequestSecrets.name(UUID.fromString(uid)))
        .withOwnerReferences(owner)
        .endMetadata()
        .withType("Opaque")
        .withImmutable(true)
        .addToData("username", encode(PostgresGrants.username(UUID.fromString(uid))))
        .addToData("password", encode("a".repeat(43)))
        .build();
  }

  private static String encode(String value) {
    return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  private String requestPath() {
    return "/apis/grantlapse.ahmershah.dev/v1alpha1/namespaces/"
        + client.getNamespace()
        + "/accessrequests/review";
  }

  private String targetPath() {
    return "/apis/grantlapse.ahmershah.dev/v1alpha1/namespaces/"
        + client.getNamespace()
        + "/databaseservers/reports";
  }

  private String secretPath() {
    return "/api/v1/namespaces/"
        + client.getNamespace()
        + "/secrets/"
        + RequestSecrets.name(UUID.fromString(uid));
  }

  private static SecurityContext transport(boolean secure) {
    return new SecurityContext() {
      public Principal getUserPrincipal() {
        return null;
      }

      public boolean isUserInRole(String role) {
        return false;
      }

      public boolean isSecure() {
        return secure;
      }

      public String getAuthenticationScheme() {
        return null;
      }
    };
  }
}
