package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.api.model.authentication.TokenReviewBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.ServiceUnavailableException;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class DecisionIdentity {
  private final KubernetesClient client;
  private final String audience;
  private final Optional<String> adminGroup;

  public record Actor(String username, boolean administrator) {}

  public DecisionIdentity(
      KubernetesClient client,
      @ConfigProperty(name = "grantlapse.auth.audience", defaultValue = "grantlapse.ahmershah.dev")
          String audience,
      @ConfigProperty(name = "grantlapse.auth.admin-group") Optional<String> adminGroup) {
    this.client = client;
    this.audience = audience;
    this.adminGroup = adminGroup;
  }

  public Actor authenticate(String header) {
    if (header == null
        || header.length() > 16384
        || !header.matches("(?i:Bearer) [A-Za-z0-9._~+/=-]+")) {
      throw new NotAuthorizedException("Bearer");
    }
    var review =
        new TokenReviewBuilder()
            .withNewSpec()
            .withAudiences(List.of(audience))
            .withToken(header.substring(7))
            .endSpec()
            .build();
    try {
      var status = client.authentication().v1().tokenReviews().create(review).getStatus();
      if (status != null
          && Boolean.TRUE.equals(status.getAuthenticated())
          && status.getAudiences() != null
          && status.getAudiences().contains(audience)
          && status.getUser() != null) {
        var name = status.getUser().getUsername();
        if (name != null && !name.isBlank() && !"system:anonymous".equals(name)) {
          var groups = status.getUser().getGroups();
          return new Actor(name, groups != null && adminGroup.filter(groups::contains).isPresent());
        }
      }
    } catch (KubernetesClientException unavailable) {
      throw new ServiceUnavailableException("Identity verification unavailable");
    }
    throw new NotAuthorizedException("Bearer");
  }
}
