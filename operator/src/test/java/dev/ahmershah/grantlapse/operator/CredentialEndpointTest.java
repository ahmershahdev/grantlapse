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
}
