package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class DatabaseTargetTest {
  KubernetesClient client;

  @Test
  void pinsTheTargetUidAndReadsCredentialsFromItsNamespace() throws Exception {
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
    var loaded = DatabaseTarget.load(client, namespace, "reports", uid);
    var target = DatabaseTarget.postgres(loaded);
    assertEquals("reports-db", target.getServerNames()[0]);
    assertEquals(5433, target.getPortNumbers()[0]);
    assertEquals("warehouse", target.getDatabaseName());
    assertEquals("admin", target.getUser());
    assertEquals("verify-full", target.getSslMode());
    var mysql = DatabaseTarget.mysql(loaded);
    assertEquals("reports-db", mysql.getServerName());
    assertEquals(5433, mysql.getPort());
    assertEquals("warehouse", mysql.getDatabaseName());
    assertEquals("VERIFY_IDENTITY", mysql.getSslMode());
    assertEquals("admin", mysql.getUser());
    var sqlServer = DatabaseTarget.sqlServer(loaded);
    assertEquals("reports-db", sqlServer.getServerName());
    assertEquals(5433, sqlServer.getPortNumber());
    assertEquals("warehouse", sqlServer.getDatabaseName());
    assertEquals("true", sqlServer.getEncrypt());
    assertFalse(sqlServer.getTrustServerCertificate());
    assertEquals("admin", sqlServer.getUser());
    assertFalse(loaded.toString().contains("fixture"));
    var sqlServerResource = new DatabaseServer();
    sqlServerResource.setMetadata(
        new ObjectMetaBuilder().withName("sql-reports").withNamespace(namespace).build());
    sqlServerResource.setSpec(
        new DatabaseServer.Spec("SQLServer", "reports-db", 1433, "warehouse", "admin"));
    var registered = client.resource(sqlServerResource).create();
    assertInstanceOf(
        dev.ahmershah.grantlapse.engines.SqlServerGrants.class,
        DatabaseTarget.grants(client, namespace, "sql-reports", registered.getMetadata().getUid()));
    assertThrows(
        IllegalStateException.class,
        () -> DatabaseTarget.load(client, namespace, "reports", UUID.randomUUID().toString()));
    assertThrows(
        IllegalStateException.class,
        () -> DatabaseTarget.load(client, "elsewhere", "reports", uid));
    client.secrets().inNamespace(namespace).withName("admin").delete();
    assertThrows(
        IllegalStateException.class, () -> DatabaseTarget.load(client, namespace, "reports", uid));
  }
}
