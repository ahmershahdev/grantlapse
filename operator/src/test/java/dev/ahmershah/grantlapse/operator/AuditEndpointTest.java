package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.ws.rs.BadRequestException;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuditEndpointTest {
  @Test
  void validatesFiltersAndEscapesSpreadsheetFormulas() {
    assertThrows(
        BadRequestException.class, () -> AuditEndpoint.filter("invalid", null, null, null));
    assertThrows(
        BadRequestException.class, () -> AuditEndpoint.filter(null, "foo' OR 1", null, null));
    assertThrows(BadRequestException.class, () -> AuditEndpoint.filter(null, null, "bad", null));
    assertThrows(
        BadRequestException.class,
        () -> AuditEndpoint.filter(null, null, "2026-12-18T00:00:00Z", "2026-12-17T00:00:00Z"));
    var event =
        new AuditRepository.Event(
            "id",
            "uid",
            "review",
            "reports",
            "=1+1",
            "Requested",
            "Requested",
            "name, \"quoted\"",
            "2026-12-17T12:00:00Z");
    String csv = AuditEndpoint.csv(List.of(event));
    assertTrue(csv.contains("\"'=1+1\""));
    assertTrue(csv.contains("\"name, \"\"quoted\"\"\""));
  }
}
