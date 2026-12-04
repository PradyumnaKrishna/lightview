// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/health.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import 'health_text.dart';

class ChecksPage extends ConsumerWidget {
  const ChecksPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final healthClient = ref.read(healthClientProvider);
    final container = ProviderScope.containerOf(context);
    final health = ref.watch(healthProvider);
    final l10n = context.l10n;
    return PageScaffold(
      title: l10n.healthBackgroundChecks,
      body: AsyncBody(
        values: [health],
        onRetry: () => ref.invalidate(healthProvider),
        builder: (context) => ListView(
          children: [
            for (final c in health.requireValue.checks)
              ListRow(
                icon: switch (c.severity) {
                  Severity.fine || Severity.handled => Icons.check,
                  Severity.unknown => Icons.help_outline,
                  _ => Icons.warning_amber,
                },
                title: checkName(l10n, c),
                subtitle: c.ignored
                    ? l10n.healthIgnored
                    : (checkFactsText(l10n, c.facts) ?? l10n.healthSeverity(c.severity.name)),
                trailing: c.ignored
                    ? AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () async {
                          await healthClient.ignoreCheck(c.kind, ignored: false);
                          container.invalidate(healthProvider);
                        },
                        label: l10n.healthAlertAgain,
                      )
                    : null,
              ),
          ],
        ),
      ),
    );
  }
}
