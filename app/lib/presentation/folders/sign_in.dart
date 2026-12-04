// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';

Future<bool> signIn(BuildContext context) async {
  final container = ProviderScope.containerOf(context);
  final outcome = await container.read(sourcesClientProvider).signIn();
  container.invalidate(accountProvider);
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
