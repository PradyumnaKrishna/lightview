// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'folders_text.dart';

/// The crypt remotes of an rclone.conf the user picks; empty when none came, which a file without any explains.
Future<List<CryptRemote>> importCrypt(BuildContext context, WidgetRef ref) async {
  final result = await ref.read(libraryFoldersProvider.notifier).importCrypt();
  switch (result) {
    case CryptImported(:final remotes):
      return remotes;
    case final CryptUnusable unusable when context.mounted:
      final l10n = context.l10n;
      await tell(context, title: l10n.foldersImportConf, message: cryptUnusableText(l10n, unusable));
    case CryptUnusable() || CryptImportCancelled():
  }
  return const [];
}

/// Opens an encrypted folder with a config from another rclone.conf.
Future<void> replaceCrypt(BuildContext context, WidgetRef ref, LibraryFolder folder) async {
  final remotes = await importCrypt(context, ref);
  if (remotes.isEmpty || !context.mounted) return;
  final remote = remotes.length == 1
      ? remotes.single
      : await chooseOne(
          context,
          title: context.l10n.foldersEncryption,
          options: remotes,
          plain: true,
          icon: (_) => Icons.lock_outline,
          label: (r) => r.name,
          detail: (r) => r.wraps,
        );
  if (remote == null || !context.mounted) return;
  final replaced = await ref.read(libraryFoldersProvider.notifier).replaceCrypt(folder.id, remote);
  if (!context.mounted) return;
  final l10n = context.l10n;
  switch (replaced) {
    case CryptReplaced():
      showToast(context, l10n.foldersCryptReplaced(remote.name));
      await ref.read(libraryFoldersProvider.notifier).checkNow();
    case CryptDoesNotOpen():
      await tell(context, title: l10n.foldersEncryption, message: l10n.foldersCryptDoesNotOpenFolder(folder.name));
    case CryptCantCheck(:final cause):
      showToast(context, l10n.foldersCause(cause.name), kind: ToastKind.error);
  }
}
