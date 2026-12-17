package dev.ahmershah.grantlapse.operator;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import com.mysql.cj.jdbc.MysqlDataSource;
import dev.ahmershah.grantlapse.engines.DatabaseGrants;
import dev.ahmershah.grantlapse.engines.MysqlGrants;
import dev.ahmershah.grantlapse.engines.PostgresGrants;
import dev.ahmershah.grantlapse.engines.SqlServerGrants;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Base64;
import org.postgresql.ds.PGSimpleDataSource;

final class DatabaseTarget {
  record Target(DatabaseServer.Spec spec, String username, String password) {
    @Override
    public String toString() {
      return "DatabaseTarget[" + spec.engine() + "]";
    }
  }

  static Target load(KubernetesClient client, String namespace, String name, String expectedUid) {
    var server = client.resources(DatabaseServer.class).inNamespace(namespace).withName(name).get();
    if (server == null || !server.getMetadata().getUid().equals(expectedUid)) {
      throw new IllegalStateException("The bound database server is unavailable");
    }
    var spec = server.getSpec();
    var secret = client.secrets().inNamespace(namespace).withName(spec.adminSecretRef()).get();
    if (secret == null || secret.getData() == null) {
      throw new IllegalStateException("Missing database admin Secret");
    }
    return new Target(
        spec, decode(secret.getData().get("username")), decode(secret.getData().get("password")));
  }

  static DatabaseGrants grants(KubernetesClient client, String namespace, String name, String uid) {
    var target = load(client, namespace, name, uid);
    return switch (target.spec().engine()) {
      case "PostgreSQL" -> new PostgresGrants(postgres(target));
      case "MySQL" -> new MysqlGrants(mysql(target));
      case "SQLServer" -> new SqlServerGrants(sqlServer(target));
      default -> throw new IllegalStateException("Unsupported database engine");
    };
  }

  static PGSimpleDataSource postgres(Target target) {
    var spec = target.spec();
    var db = new PGSimpleDataSource();
    db.setServerNames(new String[] {spec.host()});
    db.setPortNumbers(new int[] {spec.port()});
    db.setDatabaseName(spec.database());
    db.setSslMode("verify-full");
    db.setSslfactory("org.postgresql.ssl.DefaultJavaSSLFactory");
    db.setConnectTimeout(5);
    db.setSocketTimeout(30);
    db.setUser(target.username());
    db.setPassword(target.password());
    return db;
  }

  static MysqlDataSource mysql(Target target) {
    try {
      var spec = target.spec();
      var db = new MysqlDataSource();
      db.setServerName(spec.host());
      db.setPort(spec.port());
      db.setDatabaseName(spec.database());
      db.setSslMode("VERIFY_IDENTITY");
      db.setConnectTimeout(5000);
      db.setSocketTimeout(30000);
      db.setUser(target.username());
      db.setPassword(target.password());
      return db;
    } catch (SQLException e) {
      throw new IllegalStateException("Invalid MySQL connection settings");
    }
  }

  static SQLServerDataSource sqlServer(Target target) {
    var spec = target.spec();
    var db = new SQLServerDataSource();
    db.setServerName(spec.host());
    db.setPortNumber(spec.port());
    db.setDatabaseName(spec.database());
    db.setEncrypt("true");
    db.setTrustServerCertificate(false);
    db.setLoginTimeout(5);
    db.setSocketTimeout(30000);
    db.setUser(target.username());
    db.setPassword(target.password());
    return db;
  }

  private static String decode(String value) {
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException("Missing database admin credential");
    }
    return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
  }

  private DatabaseTarget() {}
}
