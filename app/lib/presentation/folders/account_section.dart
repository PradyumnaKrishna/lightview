// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/overflow_menu.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'account_avatar.dart';
import 'folder_entry.dart';
import 'folders_text.dart';
import 'sign_in.dart';

/// A line, the account and its folders. A null [account] heads folders no account has taken yet.
class AccountSection extends ConsumerWidget {
  const AccountSection({super.key, required this.account, required this.folders, required this.divider});

  final DriveAccount? account;
  final List<LibraryFolder> folders;
  final bool divider;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final account = this.account;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (divider) const Divider(height: Space.xl, indent: Space.l, endIndent: Space.l),
        Padding(
          padding: const EdgeInsets.only(left: Space.l, right: Space.xs),
          child: Row(
            spacing: Space.m,
            children: [
              if (account != null) AccountAvatar(account, size: 28),
              Expanded(
                child: Semantics(
                  header: true,
                  child: Text(
                    account == null ? l10n.foldersGoogleDrive : accountName(account),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Theme.of(context).textTheme.titleSmall?.copyWith(color: context.palette.accent),
                  ),
                ),
              ),
              OverflowMenu(
                entries: [
                  if (account == null || !account.signedIn)
                    (
                      icon: Icons.login,
                      label: l10n.commonSignIn,
                      onTap: () => signIn(context, ref, account: account?.email),
                    ),
                  if (account != null)
                    (icon: Icons.edit_outlined, label: l10n.foldersRename, onTap: () => _rename(context, ref, account)),
                  if (account != null && account.signedIn)
                    (
                      icon: Icons.logout,
                      label: l10n.foldersSignOut,
                      onTap: () => ref.read(accountsProvider.notifier).signOut(account.email),
                    ),
                ],
                // Signed out first: one way out at a time, and the lighter one before the one that takes folders.
                removal: account == null || account.signedIn
                    ? null
                    : (
                        icon: Icons.person_remove_outlined,
                        label: l10n.accountsRemove,
                        onTap: () => _remove(context, ref, account),
                      ),
              ),
            ],
          ),
        ),
        for (final folder in folders)
          FolderEntry(
            key: ValueKey(folder.id),
            folder: folder,
            state: folderState(l10n, folder, signedIn: account?.signedIn ?? false),
          ),
      ],
    );
  }

  Future<void> _rename(BuildContext context, WidgetRef ref, DriveAccount account) async {
    final l10n = context.l10n;
    final accounts = ref.read(accountsProvider.notifier);
    final label = await askText(
      context,
      title: l10n.accountsRename,
      label: account.email,
      action: l10n.foldersRename,
      initial: account.label ?? '',
      textCapitalization: TextCapitalization.sentences,
      valid: (_) => true,
    );
    if (label != null) await accounts.rename(account.email, label);
  }

  Future<void> _remove(BuildContext context, WidgetRef ref, DriveAccount account) async {
    final l10n = context.l10n;
    final accounts = ref.read(accountsProvider.notifier);
    final sure = await confirmRemoval(
      context,
      title: l10n.accountsRemoveTitle(accountName(account)),
      action: l10n.accountsRemove,
      detail: l10n.accountsRemoveDetail,
    );
    if (sure) await accounts.remove(account.email);
  }
}
