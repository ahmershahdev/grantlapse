package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.engines.PostgresGrants;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

public final class RequestSecrets {
  private static final SecureRandom RANDOM = new SecureRandom();
  private final KubernetesClient client;

  public RequestSecrets(KubernetesClient client) {
    this.client = client;
  }

  public static String name(UUID uid) {
    return "grantlapse-" + uid;
  }

  public Secret getOrCreate(ObjectMeta request) {
    return getOrCreate(request, PostgresGrants.username(UUID.fromString(request.getUid())));
  }

  public Secret getOrCreate(ObjectMeta request, String login) {
    var uid = UUID.fromString(request.getUid());
    var owner =
        new OwnerReferenceBuilder()
            .withApiVersion("grantlapse.ahmershah.dev/v1alpha1")
            .withKind("AccessRequest")
            .withName(request.getName())
            .withUid(request.getUid())
            .withController(true)
            .build();
    var secrets = client.secrets().inNamespace(request.getNamespace());
    var reference = secrets.withName(name(uid));
    var secret = reference.get();
    if (secret == null) {
      var bytes = new byte[32];
      RANDOM.nextBytes(bytes);
      try {
        var candidate =
            new SecretBuilder()
                .withNewMetadata()
                .withName(name(uid))
                .withNamespace(request.getNamespace())
                .withOwnerReferences(owner)
                .endMetadata()
                .withType("Opaque")
                .withImmutable(true)
                .addToData("username", encode(login))
                .addToData(
                    "password",
                    encode(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)))
                .build();
        try {
          secret = secrets.resource(candidate).create();
        } catch (KubernetesClientException e) {
          if (e.getCode() != 409) {
            throw e;
          }
          secret = reference.get();
        }
      } finally {
        Arrays.fill(bytes, (byte) 0);
      }
    }
    if (secret == null
        || !List.of(owner).equals(secret.getMetadata().getOwnerReferences())
        || secret.getMetadata().getDeletionTimestamp() != null
        || !Boolean.TRUE.equals(secret.getImmutable())
        || !"Opaque".equals(secret.getType())
        || secret.getData() == null
        || !encode(login).equals(secret.getData().get("username"))
        || !validPassword(secret.getData().get("password"))) {
      throw new IllegalStateException("The credential Secret does not match this request");
    }
    return secret;
  }

  private static String encode(String value) {
    return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  public void remove(ObjectMeta request) {
    var reference =
        client
            .secrets()
            .inNamespace(request.getNamespace())
            .withName(name(UUID.fromString(request.getUid())));
    var existing = reference.get();
    if (existing != null
        && existing.getMetadata().getOwnerReferences().stream()
            .anyMatch(
                owner ->
                    request.getUid().equals(owner.getUid())
                        && Boolean.TRUE.equals(owner.getController())
                        && "AccessRequest".equals(owner.getKind())
                        && "grantlapse.ahmershah.dev/v1alpha1".equals(owner.getApiVersion()))) {
      reference.lockResourceVersion(existing.getMetadata().getResourceVersion()).delete();
    }
  }

  private static boolean validPassword(String encoded) {
    if (encoded == null || encoded.length() != 60) {
      return false;
    }
    try {
      var raw = new String(Base64.getDecoder().decode(encoded), StandardCharsets.US_ASCII);
      return raw.matches("[A-Za-z0-9_-]{43}");
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
