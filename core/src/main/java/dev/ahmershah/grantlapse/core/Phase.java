package dev.ahmershah.grantlapse.core;

public enum Phase {
  Requested,
  Approved,
  Active,
  Expired,
  Revoked,
  Denied,
  Failed;

  public Phase transitionTo(Phase next) {
    boolean allowed =
        switch (this) {
          case Requested -> next == Approved || next == Denied || next == Revoked || next == Failed;
          case Approved -> next == Active || next == Expired || next == Revoked || next == Failed;
          case Active -> next == Expired || next == Revoked || next == Failed;
          case Expired, Revoked, Denied, Failed -> false;
        };
    if (!allowed) {
      throw new IllegalStateException("Cannot move from " + this + " to " + next);
    }
    return next;
  }
}
