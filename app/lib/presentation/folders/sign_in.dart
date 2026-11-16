// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'folders_strings.dart';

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
      await tell(context, title: 'Another account', message: FoldersStrings.otherAccount(expected));
    case SignInFailed(:final cause):
      showToast(context, FoldersStrings.cause(cause), kind: ToastKind.error);
  }
  return false;
}
