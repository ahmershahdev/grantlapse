package dev.ahmershah.grantlapse.operator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;

final class AuditTrail {
  private AuditTrail() {}

  static AccessRequest.Status transition(
      AccessRequest request, AccessRequest.Status next, Instant at) {
    var current = request.getStatus();
    String actor = "system:grantlapse";
    String event = null;
    if (current == null || !Objects.equals(current.phase(), next.phase())) {
      event = next.phase();
      if ("Requested".equals(event) && request.getSpec().requester() != null)
        actor = request.getSpec().requester();
    } else if (current.credentialSecretRef() != null && next.credentialSecretRef() == null) {
      event = "Removed";
    }
    return append(request, next, event, actor, at);
  }

  static AccessRequest.Status append(
      AccessRequest request, AccessRequest.Status next, String event, String actor, Instant at) {
    var current = request.getStatus();
    var entries = new ArrayList<AccessRequest.AuditEntry>();
    if (current != null) entries.addAll(current.audit());
    if (event != null)
      entries.add(
          new AccessRequest.AuditEntry(
              UUID.randomUUID().toString(), event, next.phase(), actor, at.toString()));
    return next.withAudit(entries);
  }
}
