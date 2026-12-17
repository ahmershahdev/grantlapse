package dev.ahmershah.grantlapse.engines;

import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

public interface DatabaseGrants {
  String loginName(UUID id);

  void provision(UUID id, String role, Supplier<char[]> password, Instant expiry)
      throws SQLException;

  void remove(UUID id) throws SQLException;
}
