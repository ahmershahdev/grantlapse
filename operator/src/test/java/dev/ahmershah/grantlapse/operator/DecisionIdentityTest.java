package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.ServiceUnavailableException;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient
class DecisionIdentityTest {
  KubernetesClient client;
  KubernetesMockServer server;

  @Test
  void acceptsOnlyAuthenticatedTokensForTheConfiguredAudience() {
    var auth = new DecisionIdentity(client, "fixture", java.util.Optional.of("operations"));
    assertThrows(NotAuthorizedException.class, () -> auth.authenticate(null));
    assertThrows(NotAuthorizedException.class, () -> auth.authenticate("Basic ignored"));
    String path = "/apis/authentication.k8s.io/v1/tokenreviews";
    for (var audience : java.util.List.of("other", "fixture")) {
      String response =
          """
        {"apiVersion":"authentication.k8s.io/v1","kind":"TokenReview",
        "status":{"authenticated":true,"audiences":["%s"],"user":{"username":"manager","groups":["operations"]}}}
        """
              .formatted(audience);
      server.expect().post().withPath(path).andReturn(201, response).once();
      if (audience.equals("fixture")) {
        assertEquals(
            new DecisionIdentity.Actor("manager", true), auth.authenticate("Bearer fixture-token"));
      } else {
        assertThrows(NotAuthorizedException.class, () -> auth.authenticate("Bearer fixture-token"));
      }
    }
    server.expect().post().withPath(path).andReturn(403, "{}").once();
    assertThrows(
        ServiceUnavailableException.class, () -> auth.authenticate("Bearer fixture-token"));
  }

  @Test
  void rejectsIncompleteReviewsAndDoesNotInferAdministrator() {
    var auth = new DecisionIdentity(client, "fixture", java.util.Optional.of("operations"));
    assertThrows(
        NotAuthorizedException.class, () -> auth.authenticate("Bearer " + "a".repeat(16384)));
    String path = "/apis/authentication.k8s.io/v1/tokenreviews";
    String prefix = "{\"apiVersion\":\"authentication.k8s.io/v1\",\"kind\":\"TokenReview\"";
    for (var status :
        java.util.List.of(
            "",
            ",\"status\":{}",
            ",\"status\":{\"authenticated\":false}",
            ",\"status\":{\"authenticated\":true}",
            ",\"status\":{\"authenticated\":true,\"audiences\":null}",
            ",\"status\":{\"authenticated\":true,\"audiences\":[\"fixture\"]}",
            ",\"status\":{\"authenticated\":true,\"audiences\":[\"fixture\"],\"user\":{}}",
            ",\"status\":{\"authenticated\":true,\"audiences\":[\"fixture\"],\"user\":{\"username\":\" \"}}",
            ",\"status\":{\"authenticated\":true,\"audiences\":[\"fixture\"],\"user\":{\"username\":\"system:anonymous\"}}")) {
      server.expect().post().withPath(path).andReturn(201, prefix + status + "}").once();
      assertThrows(NotAuthorizedException.class, () -> auth.authenticate("Bearer fixture-token"));
    }
    for (var groups : java.util.List.of("", ",\"groups\":null", ",\"groups\":[\"unrelated\"]")) {
      server
          .expect()
          .post()
          .withPath(path)
          .andReturn(
              201,
              prefix
                  + ",\"status\":{\"authenticated\":true,\"audiences\":[\"fixture\"],\"user\":{\"username\":\"analyst\""
                  + groups
                  + "}}}")
          .once();
      assertEquals(
          new DecisionIdentity.Actor("analyst", false), auth.authenticate("bearer fixture-token"));
    }
  }
}
