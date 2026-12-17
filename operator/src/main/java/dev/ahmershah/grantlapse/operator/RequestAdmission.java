package dev.ahmershah.grantlapse.operator;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.jackson.databind.ObjectMapper;

@Path("/admission/accessrequests")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class RequestAdmission {
  private static final String VERSION = "admission.k8s.io/v1";
  private final ObjectMapper json;
  private final Optional<String> operatorIdentity;
  private static final String FINALIZER = "grantlapse.ahmershah.dev/remove-access";

  public RequestAdmission(
      ObjectMapper json,
      @ConfigProperty(name = "grantlapse.auth.operator-identity")
          Optional<String> operatorIdentity) {
    this.operatorIdentity = operatorIdentity;
    this.json = json;
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Review(String apiVersion, String kind, Request request) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Request(
      String uid,
      String namespace,
      Resource resource,
      String subResource,
      String operation,
      User userInfo,
      Document object,
      Document oldObject) {}

  public record Resource(String group, String version, String resource) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record User(String username) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Document(SubmittedSpec spec, Metadata metadata) {
    Metadata lifecycle() {
      return metadata == null ? new Metadata(null, null) : metadata;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Metadata(List<String> finalizers, List<Map<String, Object>> ownerReferences) {
    public Metadata {
      finalizers = finalizers == null ? List.of() : List.copyOf(finalizers);
      ownerReferences = ownerReferences == null ? List.of() : List.copyOf(ownerReferences);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record SubmittedSpec(String requester) {}

  @POST
  public Map<String, Object> admit(Review review) {
    if (review == null
        || !VERSION.equals(review.apiVersion())
        || !"AdmissionReview".equals(review.kind())
        || review.request() == null
        || review.request().uid() == null) {
      throw new BadRequestException(
          "Expected an admission.k8s.io/v1 AdmissionReview with a request UID");
    }
    var request = review.request();
    return Map.of("apiVersion", VERSION, "kind", "AdmissionReview", "response", decision(request));
  }

  private Map<String, Object> decision(Request request) {
    if (!new Resource("grantlapse.ahmershah.dev", "v1alpha1", "accessrequests")
            .equals(request.resource())
        || (request.subResource() != null && !request.subResource().isEmpty())
        || request.object() == null
        || request.object().spec() == null) {
      return deny(request, "Expected an AccessRequest");
    }
    var actor = request.userInfo() == null ? null : request.userInfo().username();
    if (actor == null || actor.isBlank() || "system:anonymous".equals(actor)) {
      return deny(request, "An authenticated Kubernetes user is required");
    }
    var next = request.object().lifecycle();
    if ("CREATE".equals(request.operation())) {
      if (!next.finalizers().isEmpty() || !next.ownerReferences().isEmpty()) {
        return deny(request, "New requests must have no finalizers or owner references");
      }
      var patch = List.of(Map.of("op", "add", "path", "/spec/requester", "value", actor));
      return Map.of(
          "uid",
          request.uid(),
          "allowed",
          true,
          "patchType",
          "JSONPatch",
          "patch",
          Base64.getEncoder().encodeToString(json.writeValueAsBytes(patch)));
    }
    if ("UPDATE".equals(request.operation())
        && request.oldObject() != null
        && request.oldObject().spec() != null
        && Objects.equals(
            request.oldObject().spec().requester(), request.object().spec().requester())) {
      var old = request.oldObject().lifecycle();
      String operator =
          operatorIdentity.orElse(
              "system:serviceaccount:" + request.namespace() + ":grantlapse-operator");
      if (!old.ownerReferences().containsAll(next.ownerReferences())
          || (!actor.equals(operator)
              && ((!old.finalizers().containsAll(next.finalizers()))
                  || old.finalizers().contains(FINALIZER)
                      != next.finalizers().contains(FINALIZER)))) {
        return deny(request, "AccessRequest cleanup metadata is protected");
      }
      return Map.of("uid", request.uid(), "allowed", true);
    }
    return deny(request, "The requester is immutable");
  }

  private static Map<String, Object> deny(Request request, String reason) {
    return Map.of(
        "uid", request.uid(), "allowed", false, "status", Map.of("code", 403, "message", reason));
  }
}
