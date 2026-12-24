// SPDX-License-Identifier: GPL-3.0-or-later

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../l10n/l10n.dart';
import '../../ui/format.dart';

String cryptUnusableText(AppLocalizations l10n, CryptUnusable u) => switch (u.problem) {
  CryptProblem.fileUnreadable => l10n.foldersCryptFileUnreadable,
  CryptProblem.encryptedConfig => l10n.foldersCryptEncrypted,
  CryptProblem.noCryptRemote => l10n.foldersCryptNoCryptRemote,
  CryptProblem.noPassword => l10n.foldersCryptNoPassword,
  CryptProblem.unknownNameMode => l10n.foldersCryptUnknownNameMode,
  CryptProblem.unsupportedEncoding => l10n.foldersCryptUnsupportedEncoding(u.encoding),
};

String folderName(AppLocalizations l10n, LibraryFolder folder) => folder.onPhone ? l10n.phonePhotos : folder.name;

String accountName(DriveAccount account) => account.label ?? account.email;

enum FolderHealth {
  synced,
  reading,

  /// Goes on by itself.
  waiting,
  signedOut,

  /// Drive no longer opens it: moved, or no longer shared.
  lost,

  /// Encrypted, with no config on this phone that opens it.
  needsConfig,
  cantRead,
}

/// How a Drive folder stands, in a word or two.
typedef FolderState = ({FolderHealth health, String text});

FolderState folderState(AppLocalizations l10n, LibraryFolder folder, {required bool signedIn}) {
  FolderState state(FolderHealth health, String text) => (health: health, text: text);
  FolderState stopped(Cause cause) => switch (cause) {
    Cause.offline => state(FolderHealth.waiting, l10n.foldersWaitingConnection),
    Cause.signedOut => state(FolderHealth.signedOut, l10n.foldersSignedOut),
    Cause.noPermission => state(FolderHealth.lost, l10n.foldersAccessLost),
    Cause.unreadable => state(FolderHealth.cantRead, l10n.foldersCantReadKeys),
    Cause.noSpace => state(FolderHealth.cantRead, l10n.foldersStorageLow),
    Cause.unknown => state(FolderHealth.cantRead, l10n.foldersCouldntRead),
  };
  if (!signedIn) return stopped(Cause.signedOut);
  if (folder.encryption == Encryption.crypt && folder.crypt == null) {
    return state(FolderHealth.needsConfig, l10n.foldersNeedsConfig);
  }
  switch (folder.scan) {
    case ScanListing(waitingFor: null):
      return state(FolderHealth.reading, l10n.foldersReading);
    case ScanListing(waitingFor: Cause.unknown):
      // Drive itself is having trouble, which passes.
      return stopped(Cause.offline);
    case ScanListing(waitingFor: final cause?):
      return stopped(cause);
    case ScanFailed(:final cause):
      return stopped(cause);
    case ScanIncomplete(:final at):
      return state(FolderHealth.waiting, l10n.foldersPartlyRead(formatWhen(l10n, at)));
    case ScanComplete() when folder.awaitingDetails > 0:
      // Files awaiting details may include a Live Photo's video, which the counts fold into its still.
      final counted = folder.photos + folder.videos;
      final total = counted > folder.awaitingDetails ? counted : folder.awaitingDetails;
      final percent = 100 * (total - folder.awaitingDetails) ~/ total;
      return state(FolderHealth.reading, l10n.foldersReadingPercent(percent));
    case ScanComplete(:final at):
      return state(FolderHealth.synced, _synced(l10n, DateTime.now().difference(at)));
  }
}

String _synced(AppLocalizations l10n, Duration ago) => switch (ago) {
  _ when ago.inMinutes < 1 => l10n.foldersSyncedNow,
  _ when ago.inHours < 1 => l10n.foldersSyncedMinutes(ago.inMinutes),
  _ when ago.inDays < 1 => l10n.foldersSyncedHours(ago.inHours),
  _ => l10n.foldersSyncedDays(ago.inDays),
};
