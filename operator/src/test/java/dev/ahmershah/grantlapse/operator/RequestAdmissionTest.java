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

  @Test
  void rejectsMalformedReviewsAndProtectsCleanupMetadata() {
    var admission = new RequestAdmission(json, java.util.Optional.of("operator"));
    var spec = new RequestAdmission.SubmittedSpec("alice");
    var plain = new RequestAdmission.Document(spec, null);
    var finalizer =
        new RequestAdmission.Document(
            spec,
            new RequestAdmission.Metadata(
                java.util.List.of("grantlapse.ahmershah.dev/remove-access"), null));
    var owner =
        new RequestAdmission.Document(
            spec, new RequestAdmission.Metadata(null, java.util.List.of(Map.of("uid", "fixture"))));
    var valid = request("CREATE", "alice", plain, null);
    assertThrows(jakarta.ws.rs.BadRequestException.class, () -> admission.admit(null));
    assertThrows(
        jakarta.ws.rs.BadRequestException.class,
        () -> admission.admit(new RequestAdmission.Review("wrong", "AdmissionReview", valid)));
    assertThrows(
        jakarta.ws.rs.BadRequestException.class,
        () -> admission.admit(new RequestAdmission.Review("admission.k8s.io/v1", "wrong", valid)));
    assertThrows(
        jakarta.ws.rs.BadRequestException.class,
        () ->
            admission.admit(
                new RequestAdmission.Review("admission.k8s.io/v1", "AdmissionReview", null)));
    assertThrows(
        jakarta.ws.rs.BadRequestException.class,
        () ->
            admission.admit(
                new RequestAdmission.Review(
                    "admission.k8s.io/v1",
                    "AdmissionReview",
                    new RequestAdmission.Request(
                        null,
                        "test",
                        valid.resource(),
                        null,
                        "CREATE",
                        valid.userInfo(),
                        plain,
                        null))));
    var invalid =
        java.util.List.of(
            new RequestAdmission.Request(
                "uid",
                "test",
                new RequestAdmission.Resource("other", "v1alpha1", "accessrequests"),
                null,
                "CREATE",
                valid.userInfo(),
                plain,
                null),
            new RequestAdmission.Request(
                "uid", "test", valid.resource(), "status", "CREATE", valid.userInfo(), plain, null),
            new RequestAdmission.Request(
                "uid", "test", valid.resource(), "", "CREATE", valid.userInfo(), finalizer, null),
            request("CREATE", "alice", null, null),
            request("CREATE", "alice", new RequestAdmission.Document(null, null), null),
            request("CREATE", null, plain, null),
            request("CREATE", " ", plain, null),
            request("CREATE", "alice", owner, null),
            request("DELETE", "alice", plain, plain),
            request("UPDATE", "alice", plain, null),
            request("UPDATE", "alice", plain, new RequestAdmission.Document(null, null)),
            request("UPDATE", "alice", owner, plain),
            request("UPDATE", "alice", finalizer, plain),
            request("UPDATE", "alice", plain, finalizer));
    for (var denied : invalid) assertFalse(allowed(admission, denied));
    assertTrue(allowed(admission, valid));
    assertTrue(allowed(admission, request("UPDATE", "operator", finalizer, plain)));
    assertTrue(allowed(admission, request("UPDATE", "operator", plain, finalizer)));
  }

  private static RequestAdmission.Request request(
      String operation,
      String actor,
      RequestAdmission.Document next,
      RequestAdmission.Document previous) {
    return new RequestAdmission.Request(
        "uid",
        "test",
        new RequestAdmission.Resource("grantlapse.ahmershah.dev", "v1alpha1", "accessrequests"),
        null,
        operation,
        actor == null ? null : new RequestAdmission.User(actor),
        next,
        previous);
  }

  private boolean allowed(RequestAdmission admission, RequestAdmission.Request request) {
    return Boolean.TRUE.equals(
        ((Map<?, ?>)
                admission
                    .admit(
                        new RequestAdmission.Review(
                            "admission.k8s.io/v1", "AdmissionReview", request))
                    .get("response"))
            .get("allowed"));
  }
}
