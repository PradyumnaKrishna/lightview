// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'account_avatar.dart';
import 'folders_text.dart';

/// The account signed in, or null; a failure says why, a cancel says nothing. With no Google client yet, its
/// setup comes first and signing in goes on from there. [account] null lets the user pick one.
Future<String?> signIn(BuildContext context, WidgetRef ref, {String? account}) async {
  final outcome = await ref.read(accountsProvider.notifier).signIn(account: account);
  if (outcome case SignedIn(:final email)) return email;
  if (!context.mounted) return null;
  switch (outcome) {
    case SignedIn() || SignInCancelled():
      break;
    case SignInNoClient():
      final set = await context.push<bool>(Routes.settingsGoogleClient, extra: true) ?? false;
      if (set && context.mounted) return signIn(context, ref, account: account);
    case SignInClientRefused():
      await tell(context, title: context.l10n.foldersClientRefused, message: context.l10n.foldersClientRefusedMessage);
    case SignInFailed(:final cause):
      showToast(context, context.l10n.foldersCause(cause.name), kind: ToastKind.error);
  }
  return null;
}

/// Chooses the account, signing in when there is none to choose, then browses its Drive.
Future<void> addDriveFolder(BuildContext context, WidgetRef ref) async {
  final accounts = (await ref.read(accountsProvider.future)).where((a) => a.signedIn).toList();
  if (!context.mounted) return;
  final chosen = accounts.isEmpty
      ? await signIn(context, ref)
      : switch (await showDialog<_Choice>(context: context, builder: (_) => _ChooseAccount(accounts))) {
          null => null,
          (account: null) => context.mounted ? await signIn(context, ref) : null,
          (:final account?) => account.email,
        };
  if (chosen != null && context.mounted) await context.push(Routes.addFolder(chosen));
}

/// A null account adds one.
typedef _Choice = ({DriveAccount? account});

class _ChooseAccount extends StatelessWidget {
  const _ChooseAccount(this.accounts);

  final List<DriveAccount> accounts;

  @override
  Widget build(BuildContext context) {
    const padding = EdgeInsets.symmetric(horizontal: Space.xl);
    final accent = Theme.of(context).colorScheme.primary;
    return AlertDialog(
      title: Text(context.l10n.accountsChoose),
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final account in accounts)
              ListRow(
                padding: padding,
                leading: AccountAvatar(account),
                title: accountName(account),
                subtitle: account.label == null ? null : account.email,
                onTap: () => Navigator.pop<_Choice>(context, (account: account)),
              ),
            ListRow(
              padding: padding,
              leading: Container(
                width: 32,
                height: 32,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  border: Border.all(color: accent),
                ),
                child: Icon(Icons.add, size: IconSizes.compact, color: accent),
              ),
              title: context.l10n.accountsAdd,
              accent: true,
              onTap: () => Navigator.pop<_Choice>(context, (account: null)),
            ),
          ],
        ),
      ),
    );
  }
}
