package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SqlServerGrantsTest {
  @Test
  void validatesTheRoleBeforeOpeningAConnection() {
    var grants = new SqlServerGrants(null);
    UUID id = UUID.randomUUID();
    assertTrue(grants.loginName(id).matches("gl_[a-f0-9]{32}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            grants.provision(
                id, "role]; DROP LOGIN", () -> new char[0], Instant.now().plusSeconds(60)));
  }
}
