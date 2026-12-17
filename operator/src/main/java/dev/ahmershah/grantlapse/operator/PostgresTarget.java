package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.client.KubernetesClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.postgresql.ds.PGSimpleDataSource;

final class PostgresTarget {
  static PGSimpleDataSource connect(
      KubernetesClient client, String namespace, String name, String expectedUid) {
    var server = client.resources(DatabaseServer.class).inNamespace(namespace).withName(name).get();
    if (server == null || !server.getMetadata().getUid().equals(expectedUid)) {
      throw new IllegalStateException("The bound database server is unavailable");
    }
    var spec = server.getSpec();
    if (!"PostgreSQL".equals(spec.engine())) {
      throw new IllegalStateException("Unsupported database engine");
    }
    var secret = client.secrets().inNamespace(namespace).withName(spec.adminSecretRef()).get();
    if (secret == null || secret.getData() == null) {
      throw new IllegalStateException("Missing database admin Secret");
    }
    var db = new PGSimpleDataSource();
    db.setServerNames(new String[] {spec.host()});
    db.setPortNumbers(new int[] {spec.port()});
    db.setDatabaseName(spec.database());
    db.setSslMode("verify-full");
    db.setSslfactory("org.postgresql.ssl.DefaultJavaSSLFactory");
    db.setConnectTimeout(5);
    db.setSocketTimeout(30);
    db.setUser(decode(secret.getData().get("username")));
    db.setPassword(decode(secret.getData().get("password")));
    return db;
  }

  private static String decode(String value) {
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException("Missing database admin credential");
    }
    return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
  }

  private PostgresTarget() {}
}
