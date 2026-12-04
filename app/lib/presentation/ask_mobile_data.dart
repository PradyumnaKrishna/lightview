// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/settings.dart';
import '../l10n/l10n.dart';
import '../providers/settings_providers.dart';
import '../ui/components/dialogs.dart';

/// Returns true to allow mobile data until the work is done, false to keep to Wi-Fi (also
/// when nothing needed asking), or null when the user dismissed it and nothing starts.
Future<bool?> askMobileData(BuildContext context, WidgetRef ref, NowAction action) async {
  final kinds = await ref.read(settingsProvider.notifier).mobileConsentNeeded(action);
  if (kinds.isEmpty) return false;
  if (!context.mounted) return null;
  return askEither(
    context,
    title: context.l10n.askMobileDataTitle,
    message: _kindsText(context.l10n, kinds),
    action: context.l10n.askMobileDataAction,
    cancelLabel: context.l10n.askMobileDataCancel,
  );
}

String _kindsText(AppLocalizations l10n, Set<DataKind> kinds) {
  final names = [
    for (final k in DataKind.values)
      if (kinds.contains(k)) l10n.askMobileDataKind(k.name),
  ];
  final list = names.length == 1
      ? names.single
      : l10n.askMobileDataList(names.sublist(0, names.length - 1).join(', '), names.last);
  return l10n.askMobileDataMessage(names.length, list);
}
