// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/settings.dart';
import '../providers/engine_providers.dart';

/// Returns true to allow mobile data until the work is done, false to keep to Wi-Fi (also
/// when nothing needed asking), or null when the user dismissed it and nothing starts.
Future<bool?> askMobileData(BuildContext context, WidgetRef ref, NowAction action) async {
  final kinds = await ref.read(settingsClientProvider).mobileConsentNeeded(action);
  if (kinds.isEmpty) return false;
  if (!context.mounted) return null;
  return showDialog<bool>(
    context: context,
    builder: (context) => AlertDialog(
      title: const Text('Use mobile data?'),
      content: Text(_kindsText(kinds)),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Wi-Fi only')),
        FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Use mobile data')),
      ],
    ),
  );
}

/// "This network counts as mobile data, and previews are set to Wi-Fi only…", naming
/// [kinds] (not empty) in Settings › Data and battery's order.
String _kindsText(Set<DataKind> kinds) {
  final names = [
    for (final k in DataKind.values)
      if (kinds.contains(k))
        switch (k) {
          DataKind.opened => 'opening photos',
          DataKind.check => 'finding new photos',
          DataKind.details => 'photo details',
          DataKind.previews => 'previews',
          DataKind.backup => 'backing up details and previews',
        },
  ];
  final list = names.length == 1 ? names.single : '${names.sublist(0, names.length - 1).join(', ')} and ${names.last}';
  final one = names.length == 1;
  return 'This network counts as mobile data, and $list ${one ? 'is' : 'are'} set to Wi-Fi only. '
      'Mobile data would be used until ${one ? 'it\'s' : 'they\'re'} done.';
}
