// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';

/// True once signed in; a failure says why, a cancel says nothing.
Future<bool> signIn(BuildContext context, WidgetRef ref) async {
  final outcome = await ref.read(accountProvider.notifier).signIn();
  if (!context.mounted) return outcome is SignedIn;
  switch (outcome) {
    case SignedIn():
      return true;
    case SignInCancelled():
      break;
    case SignInOtherAccount(:final expected):
      await tell(
        context,
        title: context.l10n.foldersOtherAccount,
        message: context.l10n.foldersOtherAccountMessage(expected),
      );
    case SignInFailed(:final cause):
      showToast(context, context.l10n.foldersCause(cause.name), kind: ToastKind.error);
  }
  return false;
}
