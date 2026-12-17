package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(https = false)
class RequestSubmissionTest {
  KubernetesClient client;
  KubernetesMockServer server;
  private RequestSubmission endpoint;
  private String requestPath;
  private String policyPath;
  private static final DecisionIdentity.Actor ALICE = new DecisionIdentity.Actor("alice", false);

  @BeforeEach
  void configure() {
    endpoint =
        new RequestSubmission(
            client,
            new DecisionIdentity(client, "fixture", Optional.empty()) {
              @Override
              public Actor authenticate(String header) {
                assertEquals("Bearer fixture-token", header);
                return ALICE;
              }
            });
    var base = "/apis/grantlapse.ahmershah.dev/v1alpha1/namespaces/" + client.getNamespace();
    requestPath = base + "/accessrequests";
    policyPath = base + "/accesspolicies/";
    var policy = new AccessPolicy();
    policy.setMetadata(
        new ObjectMetaBuilder().withNamespace(client.getNamespace()).withName("reader").build());
    policy.setSpec(new AccessPolicy.Spec("db", "reader", 5, List.of("alice"), List.of("manager")));
    server.expect().get().withPath(policyPath + "reader").andReturn(200, policy).always();
    server.expect().get().withPath(policyPath + "missing").andReturn(404, status(404)).always();
  }

  @Test
  void validatesEveryUntrustedInputBeforeCreatingAResource() {
    var id = UUID.randomUUID();
    assertThrows(BadRequestException.class, () -> endpoint.validate(null, ALICE));
    List<RequestSubmission.Submission> invalid =
        List.of(
            new RequestSubmission.Submission(null, "reader", 1, "Report", false),
            new RequestSubmission.Submission(id, null, 1, "Report", false),
            new RequestSubmission.Submission(id, "reader'", 1, "Report", false),
            new RequestSubmission.Submission(id, "reader", 1, null, false),
            new RequestSubmission.Submission(id, "reader", 1, "  ", false),
            new RequestSubmission.Submission(id, "reader", 1, "a".repeat(513), false),
            new RequestSubmission.Submission(id, "reader", 0, "Report", false),
            new RequestSubmission.Submission(id, "reader", 6, "Report", false));
    for (var input : invalid)
      assertThrows(BadRequestException.class, () -> endpoint.validate(input, ALICE));
    assertThrows(
        ForbiddenException.class,
        () ->
            endpoint.validate(
                new RequestSubmission.Submission(id, "missing", 1, "Report", false), ALICE));
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.validate(input(id), new DecisionIdentity.Actor("outsider", true)));
    var spec =
        endpoint.validate(
            new RequestSubmission.Submission(id, "reader", 5, " Report ", true), ALICE);
    assertEquals("Report", spec.reason());
    assertNull(spec.requester());
    assertEquals(true, spec.emergency());
    assertFalse(
        endpoint
            .validate(new RequestSubmission.Submission(id, "reader", 1, "Report", null), ALICE)
            .emergency());
    assertThrows(
        ForbiddenException.class,
        () -> endpoint.submit(input(id), "Bearer fixture-token", context(false)));
  }

  @Test
  void acceptsIdempotentRetriesAndRejectsAConflictingIdentifier() {
    var id = UUID.randomUUID();
    var saved = stored(id, "reader", "alice", 1, "Report", false);
    server.expect().get().withPath(path(id)).andReturn(200, saved).once();
    var response = endpoint.submit(input(id), "Bearer fixture-token", context(true));
    assertEquals(200, response.getStatus());
    assertEquals("request-" + id, ((RequestSubmission.Receipt) response.getEntity()).name());
    for (var wrong :
        List.of(
            stored(id, "other", "alice", 1, "Report", false),
            stored(id, "reader", "other", 1, "Report", false),
            stored(id, "reader", "alice", 2, "Report", false),
            stored(id, "reader", "alice", 1, "Changed", false),
            stored(id, "reader", "alice", 1, "Report", true))) {
      server.expect().get().withPath(path(id)).andReturn(200, wrong).once();
      assertEquals(
          409,
          assertThrows(
                  ClientErrorException.class,
                  () -> endpoint.submit(input(id), "Bearer fixture-token", context(true)))
              .getResponse()
              .getStatus());
    }
    saved.getMetadata().setDeletionTimestamp("2026-12-17T00:00:00Z");
    server.expect().get().withPath(path(id)).andReturn(200, saved).once();
    assertThrows(
        ClientErrorException.class,
        () -> endpoint.submit(input(id), "Bearer fixture-token", context(true)));
  }

  @Test
  void creationUsesTheAuthenticatedClientAndRecoversRacingRetries() {
    var id = UUID.randomUUID();
    server.expect().get().withPath(path(id)).andReturn(404, status(404)).once();
    server
        .expect()
        .post()
        .withPath(requestPath)
        .andReturn(201, stored(id, "reader", "alice", 1, "Report", false))
        .once();
    assertEquals(
        201, endpoint.submit(input(id), "Bearer fixture-token", context(true)).getStatus());
    var raced = UUID.randomUUID();
    server.expect().get().withPath(path(raced)).andReturn(404, status(404)).once();
    server.expect().post().withPath(requestPath).andReturn(409, status(409)).once();
    server
        .expect()
        .get()
        .withPath(path(raced))
        .andReturn(200, stored(raced, "reader", "alice", 1, "Report", false))
        .once();
    assertEquals(
        200, endpoint.submit(input(raced), "Bearer fixture-token", context(true)).getStatus());
    var disappeared = UUID.randomUUID();
    server.expect().get().withPath(path(disappeared)).andReturn(404, status(404)).always();
    server.expect().post().withPath(requestPath).andReturn(409, status(409)).once();
    assertThrows(
        ServiceUnavailableException.class,
        () -> endpoint.submit(input(disappeared), "Bearer fixture-token", context(true)));
    for (int code : new int[] {401, 403, 500}) {
      var failed = UUID.randomUUID();
      server.expect().get().withPath(path(failed)).andReturn(404, status(404)).once();
      server.expect().post().withPath(requestPath).andReturn(code, status(code)).once();
      var type = code == 500 ? ServiceUnavailableException.class : ForbiddenException.class;
      assertThrows(
          type, () -> endpoint.submit(input(failed), "Bearer fixture-token", context(true)));
    }
  }

  private String path(UUID id) {
    return requestPath + "/request-" + id;
  }

  private static io.fabric8.kubernetes.api.model.Status status(int code) {
    return new StatusBuilder().withCode(code).withStatus("Failure").withMessage("Fixture").build();
  }

  private static RequestSubmission.Submission input(UUID id) {
    return new RequestSubmission.Submission(id, "reader", 1, "Report", false);
  }

  private AccessRequest stored(
      UUID id, String policy, String user, int duration, String reason, boolean emergency) {
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder()
            .withName("request-" + id)
            .withNamespace(client.getNamespace())
            .withUid(id.toString())
            .build());
    request.setSpec(new AccessRequest.Spec(policy, duration, reason, user, emergency));
    return request;
  }

  private static SecurityContext context(boolean secure) {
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
        return "Bearer";
      }
    };
  }
}
