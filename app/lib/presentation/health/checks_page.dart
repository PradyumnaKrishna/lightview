// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/health.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../common_strings.dart';
import 'health_strings.dart';

class ChecksPage extends ConsumerWidget {
  const ChecksPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final healthClient = ref.read(healthClientProvider);
    final container = ProviderScope.containerOf(context);
    final health = ref.watch(healthProvider);
    return PageScaffold(
      title: HealthStrings.checks,
      body: AsyncBody(
        values: [health],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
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
                title: HealthStrings.check(c),
                subtitle: c.ignored
                    ? 'Ignored'
                    : (HealthStrings.checkFacts(c.facts) ?? HealthStrings.severity(c.severity)),
                trailing: c.ignored
                    ? AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () async {
                          await healthClient.ignoreCheck(c.kind, ignored: false);
                          container.invalidate(healthProvider);
                        },
                        label: 'Alert again',
                      )
                    : null,
              ),
          ],
        ),
      ),
    );
  }
}
