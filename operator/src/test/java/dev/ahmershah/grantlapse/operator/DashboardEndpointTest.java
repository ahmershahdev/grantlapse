package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.List;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class DashboardEndpointTest {
  KubernetesClient client;

  @Test
  void exposesOnlyEligiblePoliciesAndRequestsWithServerValidatedActions() {
    var policy = new AccessPolicy();
    policy.setMetadata(
        new ObjectMetaBuilder().withName("reports").withNamespace(client.getNamespace()).build());
    policy.setSpec(
        new AccessPolicy.Spec("db", "reader", 10, List.of("alice"), List.of("alice", "bob")));
    var approvedPolicy = client.resource(policy).create();
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder().withName("review").withNamespace(client.getNamespace()).build());
    request.setSpec(new AccessRequest.Spec("reports", 2, "Review", "alice"));
    var saved = client.resource(request).create();
    new AccessController(client).reconcile(saved, null);
    var endpoint = new DashboardEndpoint(client, null);
    var alice = new DecisionIdentity.Actor("alice", false);
    var bob = new DecisionIdentity.Actor("bob", false);
    var outsider = endpoint.forActor(new DecisionIdentity.Actor("outsider", false));
    assertTrue(outsider.policies().isEmpty());
    assertTrue(outsider.requests().isEmpty());
    assertEquals(1, endpoint.forActor(alice).policies().size());
    assertEquals(
        List.of("confirm", "revoke"), endpoint.forActor(alice).requests().getFirst().actions());
    assertEquals(List.of("revoke"), endpoint.forActor(bob).requests().getFirst().actions());
    var current = client.resource(request).get();
    new DecisionEndpoint(client, null)
        .recordDecision(
            "review",
            alice,
            new DecisionEndpoint.Decision(
                current.getMetadata().getUid(),
                current.getMetadata().getResourceVersion(),
                "confirm"));
    assertEquals(List.of("revoke"), endpoint.forActor(alice).requests().getFirst().actions());
    assertEquals(
        List.of("approve", "deny", "revoke"),
        endpoint.forActor(bob).requests().getFirst().actions());
    current = client.resource(request).get();
    current.setStatus(
        new AccessRequest.Status(
            "Active",
            "alice",
            "bob",
            "2026-12-17T00:00:00Z",
            "2099-01-01T00:00:00Z",
            "db",
            "uid",
            "reader",
            approvedPolicy.getMetadata().getResourceVersion(),
            "credential"));
    client.resource(current).replaceStatus();
    assertEquals("credential", endpoint.forActor(alice).requests().getFirst().credentialSecret());
    assertNull(endpoint.forActor(bob).requests().getFirst().credentialSecret());
  }

  @Test
  void hidesUnavailableActionsAndExposesOnlyAuthorizedRequests() {
    var allowed = policy("allowed", List.of("alice"));
    policy("restricted", List.of("carol"));
    create("new", "missing", true, null);
    create("orphan", "missing", false, status("Requested", null, null));
    create("ineligible", "restricted", false, status("Requested", null, null));
    create("stale", "allowed", false, status("Requested", "alice", "old"));
    create(
        "denied",
        "allowed",
        false,
        status("Denied", "alice", allowed.getMetadata().getResourceVersion()));
    create("uninitialized", "allowed", false, status(null, null, null));
    var alice = new DecisionIdentity.Actor("alice", false);
    var admin = new DecisionIdentity.Actor("admin", true);
    var identity =
        new DecisionIdentity(client, "test", java.util.Optional.empty()) {
          @Override
          public Actor authenticate(String bearer) {
            return alice;
          }
        };
    var audit =
        new AuditStore(client, null, null) {
          @Override
          boolean enabled() {
            return true;
          }
        };
    var endpoint = new DashboardEndpoint(client, identity, audit);
    assertThrows(
        jakarta.ws.rs.ForbiddenException.class, () -> endpoint.dashboard(null, transport(false)));
    var dashboard = endpoint.dashboard("Bearer fixture-token", transport(true));
    assertEquals("alice", dashboard.username());
    assertTrue(dashboard.auditAvailable());
    assertEquals(
        List.of("allowed"),
        dashboard.policies().stream().map(DashboardEndpoint.PolicyView::name).toList());
    var views =
        dashboard.requests().stream()
            .collect(
                java.util.stream.Collectors.toMap(
                    DashboardEndpoint.RequestView::name, java.util.function.Function.identity()));
    assertTrue(views.get("new").emergency());
    assertEquals("Requested", views.get("new").phase());
    assertNull(views.get("new").expiresAt());
    assertTrue(views.get("new").actions().isEmpty());
    assertEquals(List.of("revoke"), views.get("orphan").actions());
    assertEquals(List.of("revoke"), views.get("ineligible").actions());
    assertEquals(List.of("confirm", "revoke"), views.get("stale").actions());
    assertTrue(views.get("denied").actions().isEmpty());
    assertNull(views.get("denied").credentialSecret());
    assertEquals("Requested", views.get("uninitialized").phase());
    assertEquals(6, endpoint.forActor(admin).requests().size());
    assertTrue(endpoint.forActor(admin).policies().isEmpty());
    var disabled =
        new AuditStore(client, null, null) {
          @Override
          boolean enabled() {
            return false;
          }
        };
    assertFalse(new DashboardEndpoint(client, identity, disabled).forActor(alice).auditAvailable());
    var bob = endpoint.forActor(new DecisionIdentity.Actor("bob", false));
    assertEquals(
        List.of("denied", "ineligible", "stale", "uninitialized"),
        bob.requests().stream().map(DashboardEndpoint.RequestView::name).toList());
    assertTrue(bob.requests().stream().allMatch(view -> !view.actions().contains("approve")));
  }

  private AccessPolicy policy(String name, List<String> requesters) {
    var policy = new AccessPolicy();
    policy.setMetadata(
        new ObjectMetaBuilder().withName(name).withNamespace(client.getNamespace()).build());
    policy.setSpec(new AccessPolicy.Spec("db", "reader", 10, requesters, List.of("bob")));
    return client.resource(policy).create();
  }

  private void create(String name, String policy, boolean emergency, AccessRequest.Status status) {
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder().withName(name).withNamespace(client.getNamespace()).build());
    request.setSpec(new AccessRequest.Spec(policy, 2, "Review", "alice", emergency));
    var saved = client.resource(request).create();
    if (status != null) {
      saved.setStatus(status);
      client.resource(saved).replaceStatus();
    }
  }

  private static AccessRequest.Status status(String phase, String requester, String version) {
    return new AccessRequest.Status(
        phase, requester, null, null, null, null, null, null, version, null);
  }

  private static jakarta.ws.rs.core.SecurityContext transport(boolean secure) {
    return new jakarta.ws.rs.core.SecurityContext() {
      public java.security.Principal getUserPrincipal() {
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
