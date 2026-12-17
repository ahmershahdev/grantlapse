package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class PostgresTargetTest {
  KubernetesClient client;

  @Test
  void pinsTheTargetUidAndReadsCredentialsFromItsNamespace() {
    String namespace = "reporting";
    var server = new DatabaseServer();
    server.setMetadata(
        new ObjectMetaBuilder().withName("reports").withNamespace(namespace).build());
    server.setSpec(new DatabaseServer.Spec("PostgreSQL", "reports-db", 5433, "warehouse", "admin"));
    var resource =
        client.resources(DatabaseServer.class).inNamespace(namespace).resource(server).create();
    var uid = resource.getMetadata().getUid();
    client
        .secrets()
        .inNamespace(namespace)
        .resource(
            new SecretBuilder()
                .withNewMetadata()
                .withName("admin")
                .endMetadata()
                .addToData("username", "YWRtaW4=")
                .addToData("password", "Zml4dHVyZQ==")
                .build())
        .create();
    var target = PostgresTarget.connect(client, namespace, "reports", uid);
    assertEquals("reports-db", target.getServerNames()[0]);
    assertEquals(5433, target.getPortNumbers()[0]);
    assertEquals("warehouse", target.getDatabaseName());
    assertEquals("admin", target.getUser());
    assertEquals("verify-full", target.getSslMode());
    assertThrows(
        IllegalStateException.class,
        () -> PostgresTarget.connect(client, namespace, "reports", UUID.randomUUID().toString()));
    assertThrows(
        IllegalStateException.class,
        () -> PostgresTarget.connect(client, "elsewhere", "reports", uid));
    client.secrets().inNamespace(namespace).withName("admin").delete();
    assertThrows(
        IllegalStateException.class,
        () -> PostgresTarget.connect(client, namespace, "reports", uid));
  }
}
