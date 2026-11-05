// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/toast.dart';
import '../common_strings.dart';
import 'settings_strings.dart';

/// Settings › Background: how work runs with the app closed, and the
/// recent runs. Its health checks live in Library health.
class BackgroundPage extends ConsumerWidget {
  const BackgroundPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final device = ref.read(deviceClientProvider);
    final settingsClient = ref.read(settingsClientProvider);
    final settings = ref.watch(settingsProvider);
    final runs = ref.watch(runsProvider);
    return PageScaffold(
      title: SettingsStrings.background,
      actions: [
        IconButton(
          icon: const Icon(Icons.copy_all_outlined),
          tooltip: SettingsStrings.shareDiagnostics,
          // Copied until sharing comes with the engine's share call.
          onPressed: () async {
            await Clipboard.setData(ClipboardData(text: await device.diagnostics()));
            if (context.mounted) showToast(context, SettingsStrings.copied);
          },
        ),
      ],
      body: AsyncBody(
        values: [settings, runs],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(runsProvider),
        builder: (context) {
          final s = settings.requireValue;
          return ListView(
            children: [
              const SectionHeader(SettingsStrings.withAppClosed),
              SwitchListTile(
                value: s.previewsWhileChargingOnly,
                onChanged: (on) => settingsClient.updateSettings(SetPreviewsWhileChargingOnly(on)),
                title: const Text(SettingsStrings.chargingOnly),
                subtitle: const Text(SettingsStrings.chargingOnlyDetail),
              ),
              SwitchListTile(
                value: s.workInForeground,
                onChanged: (on) => settingsClient.updateSettings(SetWorkInForeground(on)),
                title: const Text(SettingsStrings.keepWorking),
                subtitle: const Text(SettingsStrings.keepWorkingDetail),
              ),
              const SectionHeader(SettingsStrings.recentRuns),
              for (final r in runs.requireValue)
                ListRow(title: SettingsStrings.run(r), subtitle: SettingsStrings.runDetail(r)),
            ],
          );
        },
      ),
    );
  }
}
