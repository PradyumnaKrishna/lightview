// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../common_strings.dart';
import 'settings_strings.dart';

/// Settings › Previews: which photos get a preview ahead of being opened, and what each
/// choice costs, as the engine reckons it.
class PreviewsPage extends ConsumerWidget {
  const PreviewsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final device = ref.read(deviceClientProvider);
    final settingsClient = ref.read(settingsClientProvider);
    final settings = ref.watch(settingsProvider);
    final estimates = ref.watch(previewEstimatesProvider);
    return PageScaffold(
      title: SettingsStrings.previews,
      body: AsyncBody(
        values: [settings, estimates],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(previewEstimatesProvider),
        builder: (context) {
          final scope = settings.requireValue.previewScope;
          final pending = estimates.requireValue.where((e) => e.scope == scope).firstOrNull?.toDownload ?? 0;
          return ListView(
            children: [
              RadioGroup<PreviewScope>(
                groupValue: scope,
                onChanged: (s) async {
                  await settingsClient.updateSettings(SetPreviewScope(s!));
                  ref.invalidate(previewEstimatesProvider);
                },
                child: Column(
                  children: [
                    for (final e in estimates.requireValue)
                      RadioListTile(
                        value: e.scope,
                        title: Text(SettingsStrings.scope(e.scope)),
                        subtitle: Text(SettingsStrings.estimate(e)),
                      ),
                  ],
                ),
              ),
              if (pending > 0)
                ListRow(
                  icon: Icons.download_outlined,
                  title: SettingsStrings.downloadNow(pending),
                  subtitle: 'Ignores the charging rule; keeps the daily limit.',
                  onTap: () async {
                    if (await device.downloadPreviewsNow() is Failed && context.mounted) {
                      showToast(context, CommonStrings.notNow, kind: ToastKind.error);
                    }
                  },
                ),
            ],
          );
        },
      ),
    );
  }
}
