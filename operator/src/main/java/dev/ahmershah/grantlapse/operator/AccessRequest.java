package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.core.Phase;
import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.Version;
import java.time.Instant;

@Group("grantlapse.ahmershah.dev")
@Version("v1alpha1")
public class AccessRequest extends CustomResource<AccessRequest.Spec, AccessRequest.Status>
    implements Namespaced {
  public record Spec(String policyRef, int durationMinutes, String reason, String requester) {}

  public record Status(
      String phase,
      String verifiedRequester,
      String approvedBy,
      String approvedAt,
      String expiresAt,
      String serverRef,
      String serverUid,
      String role,
      String policyVersion,
      String credentialSecretRef,
      String revokedBy,
      String revokedAt) {
    public Status(
        String phase,
        String verifiedRequester,
        String approvedBy,
        String approvedAt,
        String expiresAt,
        String serverRef,
        String serverUid,
        String role,
        String policyVersion,
        String credentialSecretRef) {
      this(
          phase,
          verifiedRequester,
          approvedBy,
          approvedAt,
          expiresAt,
          serverRef,
          serverUid,
          role,
          policyVersion,
          credentialSecretRef,
          null,
          null);
    }

    Status revoked(String actor, Instant at) {
      return new Status(
          Phase.valueOf(phase).transitionTo(Phase.Revoked).name(),
          verifiedRequester,
          approvedBy,
          approvedAt,
          expiresAt,
          serverRef,
          serverUid,
          role,
          policyVersion,
          credentialSecretRef,
          actor,
          at.toString());
    }
  }
}
