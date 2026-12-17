package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class RequestSecretsTest {
  KubernetesClient client;

  private ObjectMeta request() {
    return new ObjectMetaBuilder()
        .withName("quarterly-review")
        .withNamespace("reporting")
        .withUid(UUID.randomUUID().toString())
        .build();
  }

  @Test
  void retriesReturnOneImmutableOwnedSecret() throws Exception {
    var request = request();
    var store = new RequestSecrets(client);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = pool.submit(() -> store.getOrCreate(request));
      var second = pool.submit(() -> store.getOrCreate(request));
      var a = first.get();
      var b = second.get();
      assertEquals(a.getMetadata().getUid(), b.getMetadata().getUid());
      assertTrue(a.getData().equals(b.getData()));
      assertTrue(a.getImmutable());
      assertEquals(request.getUid(), a.getMetadata().getOwnerReferences().getFirst().getUid());
      assertEquals(1, client.secrets().inNamespace("reporting").list().getItems().size());
      assertTrue(a.getData().containsKey("password"));
    }
  }

  @Test
  void refusesToReplaceAnUnownedSecret() {
    var request = request();
    var name = RequestSecrets.name(UUID.fromString(request.getUid()));
    var resource = client.secrets().inNamespace("reporting");
    resource
        .resource(
            new SecretBuilder()
                .withNewMetadata()
                .withName(name)
                .endMetadata()
                .withType("Opaque")
                .build())
        .create();
    assertThrows(
        IllegalStateException.class, () -> new RequestSecrets(client).getOrCreate(request));
    assertTrue(resource.withName(name).get().getMetadata().getOwnerReferences().isEmpty());
  }
}
