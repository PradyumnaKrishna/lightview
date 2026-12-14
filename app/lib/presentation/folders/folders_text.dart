// SPDX-License-Identifier: GPL-3.0-or-later

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../l10n/l10n.dart';

String cryptUnusableText(AppLocalizations l10n, CryptUnusable u) => switch (u.problem) {
  CryptProblem.fileUnreadable => l10n.foldersCryptFileUnreadable,
  CryptProblem.encryptedConfig => l10n.foldersCryptEncrypted,
  CryptProblem.noSuchRemote => l10n.foldersCryptNoSuchRemote(u.subject),
  CryptProblem.noCryptRemote => l10n.foldersCryptNoCryptRemote,
  CryptProblem.severalRemotes => l10n.foldersCryptSeveralRemotes,
  CryptProblem.noPassword => l10n.foldersCryptNoPassword,
  CryptProblem.unknownNameMode => l10n.foldersCryptUnknownNameMode,
  CryptProblem.unsupportedEncoding => l10n.foldersCryptUnsupportedEncoding(u.subject),
  CryptProblem.cantCheck => switch (u.cause) {
    Cause.offline => l10n.foldersCryptCantCheckOffline(u.subject),
    Cause.signedOut => l10n.foldersCryptCantCheckSignedOut(u.subject),
    _ => l10n.foldersCryptCantCheck(u.subject),
  },
  CryptProblem.doesNotOpenFolder => l10n.foldersCryptDoesNotOpenFolder(u.subject),
  CryptProblem.doesNotOpenLibrary => l10n.foldersCryptDoesNotOpenLibrary,
};

String folderName(AppLocalizations l10n, LibraryFolder folder) => folder.onPhone ? l10n.phoneOnThisPhone : folder.name;

String folderContentsText(AppLocalizations l10n, {required int photos, required int videos, required int folders}) => [
  if (photos > 0) l10n.foldersCount(photos, 'photo'),
  if (videos > 0) l10n.foldersCount(videos, 'video'),
  if (folders > 0) l10n.foldersCount(folders, 'folder'),
].join(' · ');
