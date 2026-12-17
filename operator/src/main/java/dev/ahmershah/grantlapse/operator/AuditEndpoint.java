package dev.ahmershah.grantlapse.operator;

import dev.ahmershah.grantlapse.core.Phase;
import io.fabric8.kubernetes.client.KubernetesClient;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@Path("/v1/audit")
@DecisionProtection
public class AuditEndpoint {
  private final KubernetesClient client;
  private final DecisionIdentity identity;
  private final AuditStore store;

  public AuditEndpoint(KubernetesClient client, DecisionIdentity identity, AuditStore store) {
    this.client = client;
    this.identity = identity;
    this.store = store;
  }

  public record Page(List<AuditRepository.Event> events, boolean truncated) {}

  @GET
  public Response events(
      @HeaderParam("Authorization") String bearer,
      @Context SecurityContext transport,
      @QueryParam("phase") String phase,
      @QueryParam("request") String request,
      @QueryParam("after") String after,
      @QueryParam("before") String before,
      @QueryParam("format") String format) {
    if (!transport.isSecure()) throw new ForbiddenException("Use HTTPS");
    var actor = identity.authenticate(bearer);
    if (!store.enabled()) throw new ServiceUnavailableException("Audit database is not configured");
    var filter = filter(phase, request, after, before);
    boolean export = "csv".equals(format);
    if (format != null && !export && !"json".equals(format))
      throw new BadRequestException("Unknown audit format");
    int limit = export ? 5000 : 200;
    List<AuditRepository.Event> events;
    try {
      events = store.repository().search(client.getNamespace(), actor, filter, limit + 1);
    } catch (SQLException | RuntimeException error) {
      throw new ServiceUnavailableException("Audit database unavailable");
    }
    boolean truncated = events.size() > limit;
    if (export) {
      if (truncated)
        throw new ClientErrorException("Narrow the audit date range before exporting", 413);
      return Response.ok(csv(events), "text/csv; charset=utf-8")
          .header("Content-Disposition", "attachment; filename=grantlapse-audit.csv")
          .build();
    }
    return Response.ok(
            new Page(events.subList(0, Math.min(events.size(), limit)), truncated),
            MediaType.APPLICATION_JSON)
        .build();
  }

  static AuditRepository.Filter filter(String phase, String request, String after, String before) {
    try {
      if (phase != null) Phase.valueOf(phase);
      if (request != null && !request.matches("[a-z0-9]([-a-z0-9.]{0,251}[a-z0-9])?"))
        throw new IllegalArgumentException();
      var start = after == null ? null : OffsetDateTime.parse(after);
      var end = before == null ? null : OffsetDateTime.parse(before);
      if (start != null && end != null && start.isAfter(end)) throw new IllegalArgumentException();
      return new AuditRepository.Filter(phase, request, start, end);
    } catch (IllegalArgumentException | DateTimeParseException error) {
      throw new BadRequestException("Invalid audit filters");
    }
  }

  static String csv(List<AuditRepository.Event> events) {
    var rows =
        new StringBuilder(
            "id,request_uid,request,policy,requester,event,phase,actor,occurred_at\r\n");
    for (var event : events) {
      rows.append(
              String.join(
                  ",",
                  List.of(
                          event.id(),
                          event.requestUid(),
                          event.request(),
                          event.policy(),
                          event.requester(),
                          event.event(),
                          event.phase(),
                          event.actor(),
                          event.occurredAt())
                      .stream()
                      .map(AuditEndpoint::cell)
                      .toList()))
          .append("\r\n");
    }
    return rows.toString();
  }

  private static String cell(String value) {
    if (!value.isEmpty() && "=+-@\t\r\n".indexOf(value.charAt(0)) >= 0) value = "'" + value;
    return "\"" + value.replace("\"", "\"\"") + "\"";
  }
}
