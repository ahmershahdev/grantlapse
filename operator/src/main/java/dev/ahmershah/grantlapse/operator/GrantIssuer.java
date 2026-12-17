package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.engines.DatabaseGrants;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

public final class GrantIssuer {
  public record Policy(
      String role, int maxDurationMinutes, List<String> requesters, List<String> approvers) {}

  public record Approval(
      String requester, String approver, Instant approvedAt, int durationMinutes) {
    public Instant expiry(Policy policy, Instant now) {
      if (requester == null
          || approver == null
          || requester.equals(approver)
          || !policy.requesters().contains(requester)
          || !policy.approvers().contains(approver)) {
        throw new IllegalArgumentException("The approval does not satisfy the access policy");
      }
      if (durationMinutes < 1
          || durationMinutes > policy.maxDurationMinutes()
          || approvedAt.isAfter(now)) {
        throw new IllegalArgumentException("The grant duration is outside the approved window");
      }
      return approvedAt.plusSeconds(durationMinutes * 60L);
    }
  }

  public record Receipt(String secretName, Instant expiresAt) {}

  private final RequestSecrets secrets;
  private final DatabaseGrants database;
  private final Runnable checkCurrent;

  public GrantIssuer(RequestSecrets secrets, DatabaseGrants database) {
    this(secrets, database, () -> {});
  }

  GrantIssuer(RequestSecrets secrets, DatabaseGrants database, Runnable checkCurrent) {
    this.secrets = secrets;
    this.database = database;
    this.checkCurrent = checkCurrent;
  }

  public Receipt issue(ObjectMeta request, Approval approval, Policy policy, Instant now)
      throws SQLException {
    var expiry = approval.expiry(policy, now);
    if (!now.isBefore(expiry)) {
      throw new IllegalArgumentException("The approved window has ended");
    }
    var uid = UUID.fromString(request.getUid());
    database.provision(uid, policy.role(), () -> passwordFor(request), expiry);
    return new Receipt(RequestSecrets.name(uid), expiry);
  }

  private char[] passwordFor(ObjectMeta request) {
    checkCurrent.run();
    var secret =
        secrets.getOrCreate(request, database.loginName(UUID.fromString(request.getUid())));
    byte[] bytes = Base64.getDecoder().decode(secret.getData().get("password"));
    char[] password = new char[bytes.length];
    try {
      for (int i = 0; i < bytes.length; i++) {
        password[i] = (char) bytes[i];
      }
      return password;
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }
}
