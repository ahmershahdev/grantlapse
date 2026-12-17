package dev.ahmershah.grantlapse.core;

import java.time.Duration;
import java.util.Objects;

public record GrantDuration(Duration value) {
  public GrantDuration {
    Objects.requireNonNull(value, "duration");
    if (!value.isPositive()) {
      throw new IllegalArgumentException("Grant duration must be positive");
    }
  }
}
