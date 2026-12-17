package dev.ahmershah.grantlapse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PhaseTest {
  static Stream<Arguments> transitions() {
    List<String> rows =
        List.of(
            "Requested Approved Denied Revoked Failed",
            "Approved Active Expired Revoked Failed",
            "Active Expired Revoked Failed",
            "Expired",
            "Revoked",
            "Denied",
            "Failed");
    assertEquals(Phase.values().length, rows.size());
    return rows.stream()
        .flatMap(
            row -> {
              var phases = List.of(row.split(" "));
              var from = Phase.valueOf(phases.getFirst());
              return Stream.of(Phase.values())
                  .map(
                      to ->
                          Arguments.of(
                              from, to, phases.subList(1, phases.size()).contains(to.name())));
            });
  }

  @ParameterizedTest(name = "{0} to {1} allowed={2}")
  @MethodSource("transitions")
  void enforcesTransition(Phase from, Phase to, boolean allowed) {
    if (allowed) {
      assertEquals(to, from.transitionTo(to));
    } else {
      assertThrows(IllegalStateException.class, () -> from.transitionTo(to));
    }
  }
}
