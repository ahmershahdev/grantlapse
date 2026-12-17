package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.Version;

@Group("grantlapse.ahmershah.dev")
@Version("v1alpha1")
public class DatabaseServer extends CustomResource<DatabaseServer.Spec, Void>
    implements Namespaced {
  public record Spec(
      String engine, String host, int port, String database, String adminSecretRef) {}
}
