package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class CredentialEndpointTest {
  KubernetesClient client;

  @Test
  void revealsOnlyAnActiveOwnersMatchingSecret() {
    var server = new DatabaseServer();
    server.setMetadata(
        new ObjectMetaBuilder().withName("reports").withNamespace(client.getNamespace()).build());
    server.setSpec(new DatabaseServer.Spec("PostgreSQL", "reports-db", 5432, "reports", "admin"));
    server = client.resource(server).create();
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder().withName("review").withNamespace(client.getNamespace()).build());
    request.setSpec(new AccessRequest.Spec("reader", 5, "Review", "alice"));
    request = client.resource(request).create();
    var uid = request.getMetadata().getUid();
    var secret = new RequestSecrets(client).getOrCreate(request.getMetadata());
    request.setStatus(
        new AccessRequest.Status(
            "Active",
            "alice",
            "bob",
            Instant.now().toString(),
            Instant.now().plusSeconds(60).toString(),
            "reports",
            server.getMetadata().getUid(),
            "reader",
            "version",
            secret.getMetadata().getName()));
    request = client.resource(request).replaceStatus();
    var endpoint = new CredentialEndpoint(client, null);
    var alice = new DecisionIdentity.Actor("alice", false);
    var access = endpoint.read("review", uid, alice);
    assertEquals("reports-db", access.host());
    assertEquals(43, access.password().length());
    assertFalse(access.toString().contains(access.password()));
    assertThrows(
        NotFoundException.class,
        () -> endpoint.read("review", uid, new DecisionIdentity.Actor("bob", true)));
    assertThrows(
        NotFoundException.class,
        () -> endpoint.read("review", UUID.randomUUID().toString(), alice));
    request.setStatus(request.getStatus().revoked("alice", Instant.now()));
    client.resource(request).replaceStatus();
    assertEquals(
        409,
        assertThrows(ClientErrorException.class, () -> endpoint.read("review", uid, alice))
            .getResponse()
            .getStatus());
  }

  @Test
  void rejectsIncompleteOrChangedGrantAndCredentialMetadata() {
    var namespace = client.getNamespace();
    var server = new DatabaseServer();
    server.setMetadata(new ObjectMetaBuilder().withName("mysql").withNamespace(namespace).build());
    server.setSpec(new DatabaseServer.Spec("MySQL", "mysql-db", 3306, "reports", "admin"));
    var savedServer = client.resource(server).create();
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder().withName("mysql-review").withNamespace(namespace).build());
    request.setSpec(new AccessRequest.Spec("reader", 5, "Review", "alice"));
    var saved = client.resource(request).create();
    String uid = saved.getMetadata().getUid();
    var endpoint = new CredentialEndpoint(client, null);
    var alice = new DecisionIdentity.Actor("alice", false);
    assertThrows(NotFoundException.class, () -> endpoint.read("unknown", uid, alice));
    assertEquals(
        409,
        assertThrows(ClientErrorException.class, () -> endpoint.read("mysql-review", uid, alice))
            .getResponse()
            .getStatus());
    var secret =
        new RequestSecrets(client)
            .getOrCreate(
                saved.getMetadata(),
                dev.ahmershah.grantlapse.engines.MysqlGrants.username(UUID.fromString(uid)));
    String secretName = secret.getMetadata().getName();
    String serverUid = savedServer.getMetadata().getUid();
    String expires = Instant.now().plusSeconds(180).toString();
    var reference =
        client.resources(AccessRequest.class).inNamespace(namespace).withName("mysql-review");
    var valid = status("Active", "alice", expires, "mysql", serverUid, secretName);
    for (var invalid :
        java.util.List.of(
            status("Requested", "alice", expires, "mysql", serverUid, secretName),
            status("Active", "bob", expires, "mysql", serverUid, secretName),
            status("Active", "alice", null, "mysql", serverUid, secretName),
            status(
                "Active",
                "alice",
                Instant.now().minusSeconds(2).toString(),
                "mysql",
                serverUid,
                secretName))) {
      var current = reference.get();
      current.setStatus(invalid);
      client.resource(current).replaceStatus();
      assertEquals(
          409,
          assertThrows(ClientErrorException.class, () -> endpoint.read("mysql-review", uid, alice))
              .getResponse()
              .getStatus());
    }
    for (var invalid :
        java.util.List.of(
            status("Active", "alice", expires, "mysql", serverUid, "wrong"),
            status("Active", "alice", expires, null, serverUid, secretName),
            status("Active", "alice", expires, "absent", serverUid, secretName),
            status(
                "Active", "alice", expires, "mysql", UUID.randomUUID().toString(), secretName))) {
      var current = reference.get();
      current.setStatus(invalid);
      client.resource(current).replaceStatus();
      assertThrows(
          jakarta.ws.rs.ServiceUnavailableException.class,
          () -> endpoint.read("mysql-review", uid, alice));
    }
    var current = reference.get();
    current.setStatus(valid);
    client.resource(current).replaceStatus();
    assertEquals("MySQL", endpoint.read("mysql-review", uid, alice).engine());
    var secretRef = client.secrets().inNamespace(namespace).withName(secretName);
    secretRef.delete();
    assertThrows(
        jakarta.ws.rs.ServiceUnavailableException.class,
        () -> endpoint.read("mysql-review", uid, alice));
    var owner = secret.getMetadata().getOwnerReferences().getFirst();
    var invalidOwner = new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner);
    var invalidSecrets =
        java.util.List.of(
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret).withImmutable(false),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret).withType("other"),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .editMetadata()
                .withOwnerReferences(java.util.List.of())
                .endMetadata(),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .editMetadata()
                .withOwnerReferences(invalidOwner.withUid(UUID.randomUUID().toString()).build())
                .endMetadata(),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .editMetadata()
                .withOwnerReferences(
                    new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                        .withName("other")
                        .build())
                .endMetadata(),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .editMetadata()
                .withOwnerReferences(
                    new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                        .withController(false)
                        .build())
                .endMetadata(),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .editMetadata()
                .withOwnerReferences(
                    new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                        .withKind("Other")
                        .build())
                .endMetadata(),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .editMetadata()
                .withOwnerReferences(
                    new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                        .withApiVersion("other/v1")
                        .build())
                .endMetadata(),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret).removeFromData("password"),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .addToData("username", "%%%invalid"),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .addToData("username", "b3RoZXI="),
            new io.fabric8.kubernetes.api.model.SecretBuilder(secret)
                .addToData("password", "c2hvcnQ="));
    for (var builder : invalidSecrets) {
      client
          .secrets()
          .inNamespace(namespace)
          .resource(
              builder.editMetadata().withUid(null).withResourceVersion(null).endMetadata().build())
          .create();
      assertThrows(
          jakarta.ws.rs.ServiceUnavailableException.class,
          () -> endpoint.read("mysql-review", uid, alice));
      secretRef.delete();
    }
  }

  private static AccessRequest.Status status(
      String phase,
      String requester,
      String expires,
      String server,
      String serverUid,
      String secret) {
    return new AccessRequest.Status(
        phase,
        requester,
        "bob",
        Instant.now().toString(),
        expires,
        server,
        serverUid,
        "reader",
        "version",
        secret);
  }
}
