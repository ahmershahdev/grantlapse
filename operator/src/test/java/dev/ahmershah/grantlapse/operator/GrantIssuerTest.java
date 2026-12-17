package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import dev.ahmershah.grantlapse.engines.PostgresGrants;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@EnableKubernetesMockClient(crud = true)
class GrantIssuerTest {
  KubernetesClient client;
  final GrantIssuer.Policy policy =
      new GrantIssuer.Policy("reader", 60, List.of("analyst"), List.of("manager", "analyst"));
  final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

  @Test
  void issueAndRetryDeliverAWorkingLoginWithTheOriginalDeadline() throws Exception {
    try (var db = new PostgreSQLContainer("postgres:17-alpine")) {
      db.start();
      var admin = new PGSimpleDataSource();
      admin.setURL(db.getJdbcUrl());
      admin.setUser(db.getUsername());
      admin.setPassword(db.getPassword());
      try (var c = admin.getConnection();
          var q = c.createStatement()) {
        q.execute("CREATE ROLE reader NOLOGIN");
      }
      var issuer = new GrantIssuer(new RequestSecrets(client), new PostgresGrants(admin));
      var request =
          new ObjectMetaBuilder()
              .withName("review")
              .withNamespace("testing")
              .withUid(UUID.randomUUID().toString())
              .build();
      var approval = new GrantIssuer.Approval("analyst", "manager", now, 30);
      var receipt = issuer.issue(request, approval, policy, now);
      assertEquals(receipt, issuer.issue(request, approval, policy, now.plusSeconds(15)));
      client.secrets().inNamespace("testing").withName(receipt.secretName()).delete();
      assertEquals(receipt, issuer.issue(request, approval, policy, now.plusSeconds(30)));
      var secret = client.secrets().inNamespace("testing").withName(receipt.secretName()).get();
      var login = decode(secret.getData().get("username"));
      try (var c = admin.getConnection(login, decode(secret.getData().get("password")));
          var q = c.createStatement();
          var row =
              q.executeQuery(
                  "SELECT current_user, rolvaliduntil FROM pg_roles WHERE rolname = current_user")) {
        assertTrue(row.next());
        assertEquals(login, row.getString(1));
        assertEquals(now.plusSeconds(1800), row.getTimestamp(2).toInstant());
      }
    }
  }

  @Test
  void credentialsUseTheSelectedEngineLogin() throws Exception {
    var request =
        new ObjectMetaBuilder()
            .withName("mysql")
            .withNamespace("testing")
            .withUid(UUID.randomUUID().toString())
            .build();
    var id = UUID.fromString(request.getUid());
    var loginName = dev.ahmershah.grantlapse.engines.MysqlGrants.username(id);
    var grants =
        new dev.ahmershah.grantlapse.engines.DatabaseGrants() {
          @Override
          public String loginName(UUID uid) {
            assertEquals(id, uid);
            return loginName;
          }

          @Override
          public void provision(
              UUID uid, String role, java.util.function.Supplier<char[]> password, Instant expiry) {
            assertEquals(id, uid);
            assertEquals("reader", role);
            assertEquals(43, password.get().length);
          }

          @Override
          public void remove(UUID uid) {}
        };
    var receipt =
        new GrantIssuer(new RequestSecrets(client), grants)
            .issue(request, new GrantIssuer.Approval("analyst", "manager", now, 30), policy, now);
    var secret = client.secrets().inNamespace("testing").withName(receipt.secretName()).get();
    assertEquals(loginName, decode(secret.getData().get("username")));
  }

  @Test
  void refusesUnauthorizedAndStaleApprovalsBeforeIssuingCredentials() {
    var issuer = new GrantIssuer(new RequestSecrets(client), null);
    var invalid =
        List.of(
            new GrantIssuer.Approval("analyst", "analyst", now, 30),
            new GrantIssuer.Approval("stranger", "manager", now, 30),
            new GrantIssuer.Approval("analyst", "stranger", now, 30),
            new GrantIssuer.Approval("analyst", "manager", now, 61),
            new GrantIssuer.Approval("analyst", "manager", now, 0),
            new GrantIssuer.Approval("analyst", "manager", now.plusSeconds(1), 30),
            new GrantIssuer.Approval("analyst", "manager", now.minusSeconds(60), 1));
    for (var approval : invalid) {
      assertThrows(IllegalArgumentException.class, () -> issuer.issue(null, approval, policy, now));
    }
    assertTrue(client.secrets().inNamespace("testing").list().getItems().isEmpty());
  }

  private static String decode(String value) {
    return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
  }
}
