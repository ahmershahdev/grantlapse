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
}
