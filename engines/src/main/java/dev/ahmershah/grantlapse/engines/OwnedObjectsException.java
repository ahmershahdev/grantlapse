package dev.ahmershah.grantlapse.engines;

import java.sql.SQLException;

public final class OwnedObjectsException extends SQLException {
  public OwnedObjectsException() {
    super("Owned database objects require administrative cleanup", "GL001");
  }
}
