package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient
class DecisionBoundaryTest {
  KubernetesClient client;
  KubernetesMockServer server;
  private final String uid = UUID.randomUUID().toString();
  private final DecisionIdentity.Actor alice = new DecisionIdentity.Actor("alice", false);
  private final DecisionIdentity.Actor bob = new DecisionIdentity.Actor("bob", false);
  private final DecisionIdentity.Actor outsider = new DecisionIdentity.Actor("outsider", false);

  @Test
  void validatesTheHttpsDecisionEnvelopeAndMapsStorageFailures() {
    var identity =
        new DecisionIdentity(client, "fixture", Optional.empty()) {
          @Override
          public Actor authenticate(String bearer) {
            return alice;
          }
        };
    var endpoint = new DecisionEndpoint(client, identity);
    assertThrows(
        ForbiddenException.class, () -> endpoint.decide("review", null, transport(false), null));
    assertThrows(
        BadRequestException.class, () -> endpoint.decide("review", null, transport(true), null));
    for (var invalid :
        List.of(
            new DecisionEndpoint.Decision(null, "1", "confirm"),
            new DecisionEndpoint.Decision(uid, null, "confirm"),
            new DecisionEndpoint.Decision(uid, "1", null),
            new DecisionEndpoint.Decision(uid, "1", "other"))) {
      assertThrows(
          BadRequestException.class,
          () -> endpoint.decide("review", null, transport(true), invalid));
    }
    server.expect().get().withPath(requestPath()).andReturn(409, "{}").once();
    assertEquals(
        409,
        assertThrows(
                ClientErrorException.class,
                () -> endpoint.decide("review", null, transport(true), decision("confirm")))
            .getResponse()
            .getStatus());
    server.expect().get().withPath(requestPath()).andReturn(403, "{}").once();
    assertThrows(
        ServiceUnavailableException.class,
        () -> endpoint.decide("review", null, transport(true), decision("confirm")));
    server.expect().get().withPath(requestPath()).andReturn(404, "{}").once();
    assertThrows(
        NotFoundException.class,
        () -> endpoint.decide("review", null, transport(true), decision("confirm")));
    var pending = request(status("Requested", null, null));
    fixture(pending, policy(List.of("alice")));
    server.expect().put().withPath(requestPath() + "/status").andReturn(200, pending).once();
    var response = endpoint.decide("review", null, transport(true), decision("confirm"));
    assertEquals(204, response.getStatus());
    assertEquals("no-store", response.getHeaderString("Cache-Control"));
  }

  @Test
  void rejectsDeletedStaleAndUnconfirmedRequests() {
    var endpoint = new DecisionEndpoint(client, null);
    var policy = policy(List.of("alice"));
    var pending = request(status("Requested", null, null));
    fixture(pending, policy);
    conflict(
        () ->
            endpoint.recordDecision(
                "review",
                alice,
                new DecisionEndpoint.Decision(UUID.randomUUID().toString(), "1", "confirm")));
    var deleting = request(status("Requested", null, null));
    deleting.getMetadata().setDeletionTimestamp("2026-01-01T00:00:00Z");
    fixture(deleting, policy);
    conflict(() -> endpoint.recordDecision("review", alice, decision("confirm")));
    fixture(request(null), policy);
    conflict(() -> endpoint.recordDecision("review", alice, decision("confirm")));
    fixture(request(status("Requested", "alice", "old")), policy);
    conflict(() -> endpoint.recordDecision("review", bob, decision("approve")));
    fixture(request(status("Requested", "alice", "9")), policy);
    conflict(() -> endpoint.recordDecision("review", alice, decision("confirm")));
    var bounded =
        status("Requested", "alice", "old")
            .withAudit(
                Collections.nCopies(
                    120,
                    new AccessRequest.AuditEntry(
                        UUID.randomUUID().toString(),
                        "Confirmed",
                        "Requested",
                        "alice",
                        Instant.now().toString())));
    fixture(request(bounded), policy);
    conflict(() -> endpoint.recordDecision("review", alice, decision("confirm")));
    fixture(request(status("Denied", "alice", "9")), policy);
    conflict(() -> endpoint.recordDecision("review", alice, decision("revoke")));
    fixture(pending, null);
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.recordDecision("review", outsider, decision("revoke")));
    fixture(pending, policy);
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.recordDecision("review", outsider, decision("revoke")));
    fixture(pending, null);
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.recordDecision("review", alice, decision("confirm")));
    fixture(pending, policy(List.of("carol")));
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.recordDecision("review", alice, decision("confirm")));
    fixture(pending, policy);
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.recordDecision("review", bob, decision("confirm")));
  }

  @Test
  void emergencyConfirmationPublishesAWarningBeforeUpdatingStatus() {
    var endpoint = new DecisionEndpoint(client, null);
    var pending = request(status("Requested", null, null));
    pending.setSpec(new AccessRequest.Spec("reports", 2, "Emergency review", "alice", true));
    fixture(pending, policy(List.of("alice")));
    server
        .expect()
        .post()
        .withPath("/apis/events.k8s.io/v1/namespaces/" + client.getNamespace() + "/events")
        .andReturn(201, new io.fabric8.kubernetes.api.model.events.v1.EventBuilder().build())
        .once();
    server.expect().put().withPath(requestPath() + "/status").andReturn(200, pending).once();
    endpoint.recordDecision("review", alice, decision("confirm"));
  }

  private void fixture(AccessRequest request, AccessPolicy policy) {
    server.expect().get().withPath(requestPath()).andReturn(200, request).once();
    if (policy == null) server.expect().get().withPath(policyPath()).andReturn(404, "{}").once();
    else server.expect().get().withPath(policyPath()).andReturn(200, policy).once();
  }

  private AccessRequest request(AccessRequest.Status status) {
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder()
            .withName("review")
            .withNamespace(client.getNamespace())
            .withUid(uid)
            .withResourceVersion("1")
            .build());
    request.setSpec(new AccessRequest.Spec("reports", 2, "Review", "alice"));
    request.setStatus(status);
    return request;
  }

  private AccessPolicy policy(List<String> requesters) {
    var policy = new AccessPolicy();
    policy.setMetadata(
        new ObjectMetaBuilder()
            .withName("reports")
            .withNamespace(client.getNamespace())
            .withResourceVersion("9")
            .build());
    policy.setSpec(new AccessPolicy.Spec("db", "reader", 5, requesters, List.of("bob")));
    return policy;
  }

  private static AccessRequest.Status status(String phase, String requester, String version) {
    return new AccessRequest.Status(
        phase, requester, null, null, null, null, null, null, version, null);
  }

  private DecisionEndpoint.Decision decision(String action) {
    return new DecisionEndpoint.Decision(uid, "1", action);
  }

  private String requestPath() {
    return "/apis/grantlapse.ahmershah.dev/v1alpha1/namespaces/"
        + client.getNamespace()
        + "/accessrequests/review";
  }

  private String policyPath() {
    return "/apis/grantlapse.ahmershah.dev/v1alpha1/namespaces/"
        + client.getNamespace()
        + "/accesspolicies/reports";
  }

  private static void conflict(Runnable action) {
    assertEquals(
        409, assertThrows(ClientErrorException.class, action::run).getResponse().getStatus());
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
