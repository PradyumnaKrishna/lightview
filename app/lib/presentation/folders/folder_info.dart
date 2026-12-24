// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/list_row.dart';
import '../../ui/tokens.dart';
import 'folders_text.dart';

/// Whose Drive folder it is, how it stands and what opens it; pops true to change its crypt config.
class FolderInfo extends StatelessWidget {
  const FolderInfo({super.key, required this.folder, required this.state, required this.account});

  final LibraryFolder folder;
  final FolderState state;
  final DriveAccount? account;

  @override
  Widget build(BuildContext context) {
    const padding = EdgeInsets.symmetric(horizontal: Space.xl);
    final l10n = context.l10n;
    final account = this.account;
    return AlertDialog(
      title: Text(folder.name),
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            ListRow(
              padding: padding,
              icon: Icons.account_circle_outlined,
              title: account == null ? l10n.foldersGoogleDrive : accountName(account),
              subtitle: state.text,
            ),
            if (folder.encryption == Encryption.crypt)
              ListRow(
                padding: padding,
                icon: Icons.lock_outline,
                title: l10n.foldersEncryption,
                subtitle: folder.crypt?.name,
                onTap: () => Navigator.pop(context, true),
              ),
          ],
        ),
      ),
    );
  }
}
