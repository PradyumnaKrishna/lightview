// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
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
      : switch (await _chooseAccount(context, accounts)) {
          null => null,
          (account: null) => context.mounted ? await signIn(context, ref) : null,
          (:final account?) => account.email,
        };
  if (chosen != null && context.mounted) await context.push(Routes.addFolder(chosen));
}

/// A null account adds one.
typedef _Choice = ({DriveAccount? account});

Future<_Choice?> _chooseAccount(BuildContext context, List<DriveAccount> accounts) {
  final l10n = context.l10n;
  return chooseOne<_Choice>(
    context,
    title: l10n.accountsChoose,
    options: [for (final account in accounts) (account: account), (account: null)],
    plain: true,
    leading: (choice) => switch (choice.account) {
      final account? => AccountAvatar(account),
      null => const SizedBox.square(dimension: 32, child: Icon(Icons.add)),
    },
    label: (choice) => switch (choice.account) {
      final account? => accountName(account),
      null => l10n.accountsAdd,
    },
    detail: (choice) => choice.account?.label == null ? null : choice.account!.email,
  );
}
