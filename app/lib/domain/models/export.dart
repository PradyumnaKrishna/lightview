// SPDX-License-Identifier: GPL-3.0-or-later

/// [hidden] items never leave the app.
enum NotExported {
  hidden,
  gone,
  waitingForWifi,
  noPreview,
  offline,
  signedOut,
  noPermission,
  noSpace,
  unreadable,
  unknown,
}

/// What saving or sharing did: [done] items, and why each other one wasn't. A share the
/// user [cancelled] opened no sheet.
final class ExportOutcome {
  const ExportOutcome({required this.done, this.notDone = const [], this.cancelled = false});

  final int done;
  final List<NotExported> notDone;
  final bool cancelled;
}

typedef ReadProgress = ({int bytes, int? total});
