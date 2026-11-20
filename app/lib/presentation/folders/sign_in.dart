// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'folders_text.dart';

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
      await tell(context, title: 'Another account', message: _otherAccount(expected));
    case SignInFailed(:final cause):
      showToast(context, folderCauseText(cause), kind: ToastKind.error);
  }
  return false;
}

String _otherAccount(String expected) =>
    'Your library\'s folders are in $expected. Sign in with that account, or remove the folders first.';
