package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.Version;
import java.util.List;

@io.fabric8.kubernetes.model.annotation.Plural("accesspolicies")
@Group("grantlapse.ahmershah.dev")
@Version("v1alpha1")
public class AccessPolicy extends CustomResource<AccessPolicy.Spec, Void> implements Namespaced {
  public record Spec(
      String serverRef,
      String role,
      int maxDurationMinutes,
      List<String> requesters,
      List<String> approvers) {}
}
