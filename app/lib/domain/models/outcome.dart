// SPDX-License-Identifier: GPL-3.0-or-later

/// Why an expected failure happened, classified once at the engine boundary.
enum Cause { offline, signedOut, noPermission, noSpace, unreadable, unknown }

/// What a command or picker gave (contract v2): its result,
/// a cancel by the user (nothing to say), or an expected failure with its [Cause].
sealed class Outcome<T> {
  const Outcome();
}

final class Done<T> extends Outcome<T> {
  const Done(this.value);
  final T value;
}

final class Cancelled<T> extends Outcome<T> {
  const Cancelled();
}

final class Failed<T> extends Outcome<T> {
  const Failed(this.cause);
  final Cause cause;
}
