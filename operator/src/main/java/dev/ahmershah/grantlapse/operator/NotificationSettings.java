package dev.ahmershah.grantlapse.operator;

import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class NotificationSettings {
  private final Optional<URI> webhook;
  private final Optional<String> secret;
  private final Optional<String> recipient;

  public NotificationSettings(
      @ConfigProperty(name = "grantlapse.notifications.webhook-url") Optional<String> url,
      @ConfigProperty(name = "grantlapse.notifications.webhook-secret") Optional<String> secret,
      @ConfigProperty(name = "grantlapse.notifications.email") Optional<String> recipient) {
    this.secret = secret.filter(value -> value.length() >= 32);
    this.webhook =
        url.flatMap(NotificationSettings::https).filter(ignored -> this.secret.isPresent());
    this.recipient = recipient.filter(value -> value.matches("[^\\s@]+@[^\\s@]+"));
  }

  private static Optional<URI> https(String value) {
    try {
      var uri = URI.create(value);
      if ("https".equalsIgnoreCase(uri.getScheme())
          && uri.getHost() != null
          && uri.getUserInfo() == null
          && uri.getFragment() == null) return Optional.of(uri);
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
    return Optional.empty();
  }

  List<String> channels() {
    var channels = new ArrayList<String>();
    if (webhook.isPresent()) channels.add("webhook");
    if (recipient.isPresent()) channels.add("email");
    return List.copyOf(channels);
  }

  URI webhook() {
    return webhook.orElseThrow();
  }

  String recipient() {
    return recipient.orElseThrow();
  }

  String signature(String id, String timestamp, String payload) throws GeneralSecurityException {
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(
        new SecretKeySpec(secret.orElseThrow().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return HexFormat.of()
        .formatHex(
            mac.doFinal((id + "." + timestamp + "." + payload).getBytes(StandardCharsets.UTF_8)));
  }
}
