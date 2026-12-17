package dev.ahmershah.grantlapse.operator;

import io.agroal.api.AgroalDataSource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.quarkus.agroal.DataSource;
import io.quarkus.arc.InjectableInstance;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.SQLException;
import org.jboss.logging.Logger;

@ApplicationScoped
public class AuditStore {
  private static final Logger LOG = Logger.getLogger(AuditStore.class);
  private final KubernetesClient client;
  private final InjectableInstance<AgroalDataSource> source;
  private final NotificationSettings notifications;
  private AuditRepository repository;

  public AuditStore(
      KubernetesClient client,
      @DataSource("audit") InjectableInstance<AgroalDataSource> source,
      NotificationSettings notifications) {
    this.client = client;
    this.source = source;
    this.notifications = notifications;
  }

  boolean enabled() {
    return source.getHandle().getBean().isActive();
  }

  synchronized AuditRepository repository() {
    if (repository == null) repository = new AuditRepository(source.get());
    return repository;
  }

  void record(AccessRequest request) throws SQLException {
    if (!enabled()) return;
    try {
      repository().record(request, notifications.channels());
    } catch (RuntimeException failed) {
      throw new IllegalStateException("Audit database unavailable");
    }
  }

  @Scheduled(every = "10s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
  void sweep() {
    if (!enabled()) return;
    try {
      for (var request :
          client
              .resources(AccessRequest.class)
              .inNamespace(client.getNamespace())
              .list()
              .getItems()) {
        record(request);
      }
    } catch (SQLException | RuntimeException failed) {
      LOG.warn("Audit projection will retry");
    }
  }
}
