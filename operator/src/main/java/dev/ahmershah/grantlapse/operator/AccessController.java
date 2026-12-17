package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.core.Phase;
import dev.ahmershah.grantlapse.engines.DatabaseGrants;
import dev.ahmershah.grantlapse.engines.OwnedObjectsException;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.reconciler.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@ApplicationScoped
@ControllerConfiguration(
    name = "access",
    generationAwareEventProcessing = false,
    finalizerName = "grantlapse.ahmershah.dev/remove-access")
public class AccessController implements Reconciler<AccessRequest>, Cleaner<AccessRequest> {
  private final KubernetesClient client;
  private final AuditStore audit;
  private final RemovalMetrics metrics;

  public AccessController(KubernetesClient client) {
    this(client, null, null);
  }

  @Inject
  public AccessController(KubernetesClient client, AuditStore audit, RemovalMetrics metrics) {
    this.client = client;
    this.audit = audit;
    this.metrics = metrics;
  }

  @Override
  public UpdateControl<AccessRequest> reconcile(
      AccessRequest request, Context<AccessRequest> context) {
    var status = request.getStatus();
    if (status == null || status.phase() == null) {
      var initial =
          new AccessRequest.Status(
              "Requested", null, null, null, null, null, null, null, null, null);
      write(request, initial);
      return UpdateControl.noUpdate();
    }
    try {
      return switch (Phase.valueOf(status.phase())) {
        case Approved -> approve(request, Instant.now());
        case Active -> supervise(request, Instant.now());
        case Revoked, Expired, Failed -> {
          if (status.serverUid() != null && status.credentialSecretRef() != null) {
            remove(request);
            write(request, change(status, status.phase(), null));
          }
          yield UpdateControl.noUpdate();
        }
        default -> UpdateControl.noUpdate();
      };
    } catch (OwnedObjectsException e) {
      throw new IllegalStateException(
          "The login is disabled. Database ownership requires administrative cleanup.");
    } catch (SQLException e) {
      throw new IllegalStateException(
          "Database reconciliation failed, SQL state " + e.getSQLState());
    }
  }

  private UpdateControl<AccessRequest> approve(AccessRequest request, Instant now)
      throws SQLException {
    var ns = request.getMetadata().getNamespace();
    var status = request.getStatus();
    var policy =
        client
            .resources(AccessPolicy.class)
            .inNamespace(ns)
            .withName(request.getSpec().policyRef())
            .get();
    if (policy == null
        || status.approvedBy() == null
        || status.approvedAt() == null
        || ((status.serverUid() != null || status.policyVersion() != null)
            && !policy.getMetadata().getResourceVersion().equals(status.policyVersion()))) {
      return finish(request, Phase.Failed);
    }
    var p = policy.getSpec();
    var rules =
        new GrantIssuer.Policy(p.role(), p.maxDurationMinutes(), p.requesters(), p.approvers());
    var approval =
        new GrantIssuer.Approval(
            status.verifiedRequester(),
            status.approvedBy(),
            Instant.parse(status.approvedAt()),
            request.getSpec().durationMinutes());
    Instant expiry;
    try {
      expiry = approval.expiry(rules, now);
    } catch (IllegalArgumentException e) {
      return finish(request, Phase.Failed);
    }
    if (!now.isBefore(expiry)) {
      return finish(request, Phase.Expired);
    }
    if (status.serverUid() == null) {
      if (Boolean.TRUE.equals(request.getSpec().emergency())) {
        EmergencyNotice.publish(client, request);
      }
      var server =
          client.resources(DatabaseServer.class).inNamespace(ns).withName(p.serverRef()).get();
      if (server == null) {
        return finish(request, Phase.Failed);
      }
      var binding =
          new AccessRequest.Status(
              status.phase(),
              status.verifiedRequester(),
              status.approvedBy(),
              status.approvedAt(),
              expiry.toString(),
              p.serverRef(),
              server.getMetadata().getUid(),
              p.role(),
              policy.getMetadata().getResourceVersion(),
              RequestSecrets.name(UUID.fromString(request.getMetadata().getUid())));
      write(request, binding);
      return soon();
    }
    var db = database(request);
    var issuer = new GrantIssuer(new RequestSecrets(client), db, () -> checkCurrent(request));
    issuer.issue(request.getMetadata(), approval, rules, now);
    write(
        request,
        change(
            status,
            Phase.Approved.transitionTo(Phase.Active).name(),
            status.credentialSecretRef()));
    return soon();
  }

  private UpdateControl<AccessRequest> supervise(AccessRequest request, Instant now)
      throws SQLException {
    var remaining = Duration.between(now, Instant.parse(request.getStatus().expiresAt()));
    if (!remaining.isPositive()) {
      return finish(request, Phase.Expired);
    }
    return UpdateControl.<AccessRequest>noUpdate().rescheduleAfter(remaining);
  }

  private UpdateControl<AccessRequest> finish(AccessRequest request, Phase finalPhase)
      throws SQLException {
    var status = request.getStatus();
    if (status.serverUid() != null) {
      remove(request);
    }
    var phase = Phase.valueOf(status.phase()).transitionTo(finalPhase);
    write(request, change(status, phase.name(), null));
    return UpdateControl.noUpdate();
  }

  private void remove(AccessRequest request) throws SQLException {
    var uid = UUID.fromString(request.getMetadata().getUid());
    try {
      database(request).remove(uid);
      new RequestSecrets(client).remove(request.getMetadata());
      if (metrics != null) metrics.removed(request.getStatus(), Instant.now());
    } catch (SQLException | RuntimeException failed) {
      if (metrics != null) metrics.failed();
      throw failed;
    }
  }

  private DatabaseGrants database(AccessRequest request) {
    var status = request.getStatus();
    return DatabaseTarget.grants(
        client, request.getMetadata().getNamespace(), status.serverRef(), status.serverUid());
  }

  private void checkCurrent(AccessRequest request) {
    var metadata = request.getMetadata();
    var current = client.resource(request).get();
    var policy =
        client
            .resources(AccessPolicy.class)
            .inNamespace(metadata.getNamespace())
            .withName(request.getSpec().policyRef())
            .get();
    if (current == null
        || policy == null
        || !policy.getMetadata().getResourceVersion().equals(request.getStatus().policyVersion())
        || !Instant.now().isBefore(Instant.parse(request.getStatus().expiresAt()))
        || current.getMetadata().getDeletionTimestamp() != null
        || !metadata.getUid().equals(current.getMetadata().getUid())
        || !metadata.getResourceVersion().equals(current.getMetadata().getResourceVersion())) {
      throw new IllegalStateException("The request changed during reconciliation");
    }
  }

  @Override
  public DeleteControl cleanup(AccessRequest request, Context<AccessRequest> context) {
    try {
      var live = client.resource(request).get();
      if (live != null && request.getMetadata().getUid().equals(live.getMetadata().getUid())) {
        if (live.getStatus() != null && live.getStatus().credentialSecretRef() != null)
          remove(live);
        if (audit != null) audit.record(live);
      }
      return DeleteControl.defaultDelete();
    } catch (OwnedObjectsException e) {
      throw new IllegalStateException(
          "The login is disabled. Database ownership requires administrative cleanup.");
    } catch (SQLException e) {
      throw new IllegalStateException("Database cleanup failed, SQL state " + e.getSQLState());
    }
  }

  private static AccessRequest.Status change(AccessRequest.Status s, String phase, String secret) {
    return new AccessRequest.Status(
        phase,
        s.verifiedRequester(),
        s.approvedBy(),
        s.approvedAt(),
        s.expiresAt(),
        s.serverRef(),
        s.serverUid(),
        s.role(),
        s.policyVersion(),
        secret,
        s.revokedBy(),
        s.revokedAt());
  }

  private void write(AccessRequest request, AccessRequest.Status status) {
    var updated = new AccessRequest();
    updated.setMetadata(request.getMetadata());
    updated.setSpec(request.getSpec());
    updated.setStatus(AuditTrail.transition(request, status, Instant.now()));
    client.resource(updated).lockResourceVersion().replaceStatus();
  }

  private static UpdateControl<AccessRequest> soon() {
    return UpdateControl.<AccessRequest>noUpdate().rescheduleAfter(Duration.ofMillis(100));
  }
}
