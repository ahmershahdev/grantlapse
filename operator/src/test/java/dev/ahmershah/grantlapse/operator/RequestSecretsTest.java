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

  @Test
  void refusesMalformedCredentialsAndDeletesOnlyOwnedSecrets() {
    var request = request();
    var store = new RequestSecrets(client);
    var valid = store.getOrCreate(request);
    var reference =
        client.secrets().inNamespace("reporting").withName(valid.getMetadata().getName());
    var malformed =
        java.util.List.of(
            new SecretBuilder(valid).withImmutable(false),
            new SecretBuilder(valid).withType("other"),
            new SecretBuilder(valid).withData(null),
            new SecretBuilder(valid).addToData("username", "invalid"),
            new SecretBuilder(valid).removeFromData("password"),
            new SecretBuilder(valid).addToData("password", "short"),
            new SecretBuilder(valid).addToData("password", "!".repeat(60)),
            new SecretBuilder(valid)
                .addToData(
                    "password",
                    java.util.Base64.getEncoder()
                        .encodeToString(
                            "!".repeat(43).getBytes(java.nio.charset.StandardCharsets.US_ASCII))));
    int index = 0;
    for (var builder : malformed) {
      reference.delete();
      client
          .secrets()
          .inNamespace("reporting")
          .resource(
              builder.editMetadata().withResourceVersion(null).withUid(null).endMetadata().build())
          .create();
      assertThrows(
          IllegalStateException.class,
          () -> store.getOrCreate(request),
          "Malformed secret " + index++);
    }
    var owner = valid.getMetadata().getOwnerReferences().getFirst();
    for (var invalid :
        java.util.List.of(
            new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                .withUid(UUID.randomUUID().toString())
                .build(),
            new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                .withController(false)
                .build(),
            new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                .withKind("Other")
                .build(),
            new io.fabric8.kubernetes.api.model.OwnerReferenceBuilder(owner)
                .withApiVersion("other/v1")
                .build())) {
      reference.delete();
      client
          .secrets()
          .inNamespace("reporting")
          .resource(
              new SecretBuilder(valid)
                  .editMetadata()
                  .withResourceVersion(null)
                  .withUid(null)
                  .withOwnerReferences(invalid)
                  .endMetadata()
                  .build())
          .create();
      store.remove(request);
      assertNotNull(reference.get());
    }
    reference.delete();
    store.remove(request);
    store.getOrCreate(request);
    store.remove(request);
    assertNull(reference.get());
  }
}
