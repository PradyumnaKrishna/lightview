// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

/// The background checks. A check this app version doesn't
/// know arrives as [other], with the engine's label.
enum CheckKind {
  listing,
  details,
  lastRun,
  batteryExempt,
  standbyBucket,
  powerSave,
  backgroundRestricted,
  samsungSleeping,
  storage,
  driveClient,
  other,
}

/// How a check stands: fine, the user can act, nothing the app can do (power saving),
/// or not known (Samsung's sleeping apps can't be read).
enum Severity { fine, needsYou, cantFixHere, unknown }

/// What fixing a check starts.
enum CheckAction { allow, openSettings, indexNow, readNow }

/// One check, as the engine judges it: its severity, whether the user silenced it, the
/// engine's words on it, and the action it can start.
typedef HealthCheck = ({
  CheckKind kind,
  String label,
  Severity severity,
  bool ignored,
  String? detail,
  CheckAction? action,
});

/// In the order Library health shows them.
enum ProblemGroup { waiting, setAside, unreadable, noPreview, ignored }

/// Everything Library health shows at its top level, from the engine in one answer.
class HealthReport {
  const HealthReport({required this.checks, required this.heldSweeps, required this.unlisted, required this.groups});

  final List<HealthCheck> checks;

  /// Held until the user decides whether to hide the missing files.
  final List<({int folderId, String name, int missing})> heldSweeps;

  /// Folders inside a library folder that couldn't be listed, and why.
  final List<({int folderId, String path, Cause cause})> unlisted;

  /// Files per group, hidden ones counted apart so they are never named.
  final Map<ProblemGroup, ({int files, int hidden})> groups;
}

/// A file with a problem, as its group lists it: why ([cause], and the engine's
/// optional [detail]), its tries, and the technical text to share.
typedef ProblemFile = ({
  String id,
  String name,
  String folder,
  int bytes,
  Cause cause,
  String? detail,
  int attempts,
  int maxAttempts,
  DateTime? lastTry,
  DateTime? nextTry,
  String technical,
});
