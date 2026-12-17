package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@EnableKubernetesMockClient
class AuditExportTest {
  KubernetesClient client;

  @Test
  void limitsExportsAndReturnsOnlyTheRequestedHistory() throws Exception {
    try (var postgres = new PostgreSQLContainer("postgres:17-alpine")) {
      postgres.start();
      var data = new PGSimpleDataSource();
      data.setURL(postgres.getJdbcUrl());
      data.setUser(postgres.getUsername());
      data.setPassword(postgres.getPassword());
      var repository = new AuditRepository(data);
      repository.migrate();
      try (var connection = data.getConnection();
          var insert =
              connection.prepareStatement(
                  """
              INSERT INTO grantlapse_audit
               (id, namespace, request_uid, request_name, policy, requester, event, phase, actor, occurred_at)
              SELECT gen_random_uuid(), ?, gen_random_uuid(), 'bulk', 'reports', 'alice', 'Requested',
                     'Requested', 'alice', '2026-12-17T05:00:00Z'::timestamptz
              FROM generate_series(1, 5001)
              """)) {
        insert.setString(1, client.getNamespace());
        assertEquals(5001, insert.executeUpdate());
      }
      try (var connection = data.getConnection();
          var insert =
              connection.prepareStatement(
                  """
              INSERT INTO grantlapse_audit
               (id, namespace, request_uid, request_name, policy, requester, event, phase, actor, occurred_at)
              VALUES (gen_random_uuid(), ?, gen_random_uuid(), 'review', 'reports', 'alice',
                      'Expired', 'Expired', '', '2026-12-17T06:00:00Z')
              """)) {
        insert.setString(1, client.getNamespace());
        assertEquals(1, insert.executeUpdate());
      }
      var identity =
          new DecisionIdentity(client, "fixture", Optional.empty()) {
            @Override
            public Actor authenticate(String bearer) {
              return new Actor("alice", false);
            }
          };
      var store =
          new AuditStore(client, null, null) {
            @Override
            boolean enabled() {
              return true;
            }

            @Override
            synchronized AuditRepository repository() {
              return repository;
            }
          };
      var endpoint = new AuditEndpoint(client, identity, store);
      assertThrows(
          ForbiddenException.class,
          () -> endpoint.events(null, transport(false), null, null, null, null, null));
      assertThrows(
          BadRequestException.class,
          () -> endpoint.events(null, transport(true), null, null, null, null, "xml"));
      var page = endpoint.events(null, transport(true), null, null, null, null, null);
      var result = (AuditEndpoint.Page) page.getEntity();
      assertEquals(200, result.events().size());
      assertTrue(result.truncated());
      var filtered =
          endpoint.events(
              null,
              transport(true),
              "Expired",
              "review",
              "2026-12-17T00:00:00Z",
              "2026-12-18T00:00:00Z",
              "json");
      var details = (AuditEndpoint.Page) filtered.getEntity();
      assertEquals(1, details.events().size());
      assertFalse(details.truncated());
      assertEquals("review", details.events().getFirst().request());
      var csv =
          endpoint.events(
              null, transport(true), null, "review", null, "2026-12-18T00:00:00Z", "csv");
      assertEquals(
          "attachment; filename=grantlapse-audit.csv", csv.getHeaderString("Content-Disposition"));
      assertTrue(csv.getEntity().toString().contains("\"Expired\",\"Expired\",\"\""));
      assertEquals(
          413,
          assertThrows(
                  ClientErrorException.class,
                  () ->
                      endpoint.events(
                          null, transport(true), null, "bulk", "2026-12-17T00:00:00Z", null, "csv"))
              .getResponse()
              .getStatus());
      var disabled =
          new AuditStore(client, null, null) {
            @Override
            boolean enabled() {
              return false;
            }
          };
      assertThrows(
          ServiceUnavailableException.class,
          () ->
              new AuditEndpoint(client, identity, disabled)
                  .events(null, transport(true), null, null, null, null, null));
      var unavailable =
          new AuditStore(client, null, null) {
            @Override
            boolean enabled() {
              return true;
            }

            @Override
            synchronized AuditRepository repository() {
              throw new IllegalStateException("Fixture database unavailable");
            }
          };
      assertThrows(
          ServiceUnavailableException.class,
          () ->
              new AuditEndpoint(client, identity, unavailable)
                  .events(null, transport(true), null, null, null, null, null));
    }
  }

  private static SecurityContext transport(boolean secure) {
    return new SecurityContext() {
      public Principal getUserPrincipal() {
        return null;
      }

      public boolean isUserInRole(String role) {
        return false;
      }

      public boolean isSecure() {
        return secure;
      }

      public String getAuthenticationScheme() {
        return null;
      }
    };
  }
}
