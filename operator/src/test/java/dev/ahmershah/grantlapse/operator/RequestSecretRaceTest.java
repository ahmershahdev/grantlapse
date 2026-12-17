package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@EnableKubernetesMockClient
class RequestSecretRaceTest {
  KubernetesClient client;
  KubernetesMockServer server;

  @Test
  void rejectsAConflictIfTheWinningSecretDisappearsAndPropagatesOtherFailures() {
    var id = UUID.randomUUID();
    var request =
        new ObjectMetaBuilder()
            .withName("review")
            .withNamespace(client.getNamespace())
            .withUid(id.toString())
            .build();
    String collection = "/api/v1/namespaces/" + client.getNamespace() + "/secrets";
    String resource = collection + "/" + RequestSecrets.name(id);
    var store = new RequestSecrets(client);
    server.expect().get().withPath(resource).andReturn(404, "{}").once();
    server.expect().post().withPath(collection).andReturn(403, "{}").once();
    assertEquals(
        403,
        assertThrows(KubernetesClientException.class, () -> store.getOrCreate(request)).getCode());
    server.expect().get().withPath(resource).andReturn(404, "{}").times(2);
    server.expect().post().withPath(collection).andReturn(409, "{}").once();
    assertThrows(IllegalStateException.class, () -> store.getOrCreate(request));
  }

  @Test
  void refusesADeletingSecretAndAnExplicitNullCredentialMap() {
    var id = UUID.randomUUID();
    var request =
        new ObjectMetaBuilder()
            .withName("review")
            .withNamespace(client.getNamespace())
            .withUid(id.toString())
            .build();
    String name = RequestSecrets.name(id);
    String path = "/api/v1/namespaces/" + client.getNamespace() + "/secrets/" + name;
    var owner =
        new OwnerReferenceBuilder()
            .withApiVersion("grantlapse.ahmershah.dev/v1alpha1")
            .withKind("AccessRequest")
            .withName("review")
            .withUid(id.toString())
            .withController(true)
            .build();
    var secret =
        new SecretBuilder()
            .withNewMetadata()
            .withNamespace(client.getNamespace())
            .withName(name)
            .withOwnerReferences(owner)
            .endMetadata()
            .withType("Opaque")
            .withImmutable(true)
            .build();
    var deleting =
        new SecretBuilder(secret)
            .editMetadata()
            .withDeletionTimestamp("2026-01-01T00:00:00Z")
            .endMetadata()
            .build();
    var store = new RequestSecrets(client);
    server.expect().get().withPath(path).andReturn(200, deleting).once();
    assertThrows(IllegalStateException.class, () -> store.getOrCreate(request));
    var node = (ObjectNode) new ObjectMapper().valueToTree(secret);
    node.putNull("data");
    server.expect().get().withPath(path).andReturn(200, node.toString()).once();
    assertThrows(IllegalStateException.class, () -> store.getOrCreate(request));
  }
}
