package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@QuarkusTest
class RequestAdmissionTest {
  @TestHTTPResource("/admission/accessrequests")
  URI endpoint;

  @Inject ObjectMapper json;

  JsonNode review(String operation, String user, String requester, String previous)
      throws Exception {
    var resource =
        Map.of(
            "group",
            "grantlapse.ahmershah.dev",
            "version",
            "v1alpha1",
            "resource",
            "accessrequests");
    var request =
        Map.of(
            "uid",
            "fixture-uid",
            "operation",
            operation,
            "resource",
            resource,
            "userInfo",
            Map.of("username", user, "groups", java.util.List.of("analysts")),
            "object",
            Map.of("spec", Map.of("requester", requester)),
            "oldObject",
            Map.of("spec", Map.of("requester", previous)));
    var envelope =
        Map.of("apiVersion", "admission.k8s.io/v1", "kind", "AdmissionReview", "request", request);
    var call =
        HttpRequest.newBuilder(endpoint)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(envelope)))
            .build();
    var result = HttpClient.newHttpClient().send(call, HttpResponse.BodyHandlers.ofByteArray());
    assertEquals(200, result.statusCode());
    var decision = json.readTree(result.body()).get("response");
    assertEquals("fixture-uid", decision.get("uid").asString());
    return decision;
  }

  @Test
  void stampsTheAuthenticatedUserAndProtectsTheIdentityOnUpdate() throws Exception {
    var created = review("CREATE", "analyst@example.test", "operator", "unused");
    assertTrue(created.get("allowed").asBoolean());
    assertEquals("JSONPatch", created.get("patchType").asString());
    var patch = json.readTree(Base64.getDecoder().decode(created.get("patch").asString())).get(0);
    assertEquals("/spec/requester", patch.get("path").asString());
    assertEquals("analyst@example.test", patch.get("value").asString());
    assertTrue(review("UPDATE", "manager", "analyst", "analyst").get("allowed").asBoolean());
    assertFalse(review("UPDATE", "manager", "other", "analyst").get("allowed").asBoolean());
    assertFalse(
        review("CREATE", "system:anonymous", "analyst", "unused").get("allowed").asBoolean());
  }
}
