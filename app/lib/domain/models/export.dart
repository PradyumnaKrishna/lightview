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

  /// Saving: it is already on this phone.
  onPhone,
  unknown,
}

/// A [cancelled] share or save did nothing more.
final class ExportOutcome {
  const ExportOutcome({required this.done, this.notDone = const [], this.cancelled = false});

  final int done;
  final List<NotExported> notDone;
  final bool cancelled;
}

typedef ReadProgress = ({int bytes, int? total});

/// [file] counts from 1.
typedef ExportProgress = ({bool saving, int file, int files, int bytes, int totalBytes});
