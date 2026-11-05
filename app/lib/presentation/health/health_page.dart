// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'health_strings.dart';

class HealthPage extends ConsumerWidget {
  const HealthPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final healthClient = ref.read(healthClientProvider);
    final sources = ref.read(sourcesClientProvider);
    final container = ProviderScope.containerOf(context);
    final health = ref.watch(healthProvider);
    final needsOwner = ref.watch(statusProvider).value?.needsOwner ?? 0;
    Future<void> act(Future<Object?> action) async {
      final outcome = await action;
      container.invalidate(healthProvider);
      if (outcome is Failed && context.mounted) showToast(context, CommonStrings.notNow, kind: ToastKind.error);
    }

    return PageScaffold(
      title: HealthStrings.title,
      actions: [
        IconButton(
          icon: const Icon(Icons.copy_all_outlined),
          tooltip: HealthStrings.report,
          // Copied until sharing comes with the engine's share call.
          onPressed: () async {
            await Clipboard.setData(ClipboardData(text: await healthClient.healthReport()));
            if (context.mounted) showToast(context, HealthStrings.copied);
          },
        ),
      ],
      body: AsyncBody(
        values: [health],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(healthProvider),
        builder: (context) {
          final report = health.requireValue;
          final failing = report.checks.where((c) => c.severity == Severity.needsYou && !c.ignored).toList();
          final groups = report.groups.entries.where((e) => e.value.files + e.value.hidden > 0).toList();
          final needsYou = failing.isNotEmpty || report.heldSweeps.isNotEmpty || report.unlisted.isNotEmpty;
          return ListView(
            children: [
              Padding(
                padding: const EdgeInsets.all(Space.l),
                child: Row(
                  spacing: Space.m,
                  children: [
                    Icon(
                      needsYou ? Icons.info_outline : Icons.check_circle_outline,
                      size: IconSizes.large,
                      color: context.palette.accent,
                    ),
                    Expanded(
                      child: Text(
                        needsYou ? HealthStrings.needCount(needsOwner) : HealthStrings.healthy,
                        style: Theme.of(context).textTheme.titleLarge,
                      ),
                    ),
                  ],
                ),
              ),
              if (needsYou) ...[
                const SectionHeader(HealthStrings.needsYou),
                for (final c in failing)
                  ListRow(
                    icon: Icons.warning_amber,
                    title: HealthStrings.check(c),
                    subtitle: c.detail,
                    trailing: switch (c.action) {
                      final action? => TextButton(
                        onPressed: () => act(healthClient.fixCheck(c.kind)),
                        child: Text(HealthStrings.action(action)),
                      ),
                      null => null,
                    },
                    onTap: () => _choose(context, HealthStrings.check(c), {
                      if (c.action case final action?)
                        HealthStrings.action(action): () => act(healthClient.fixCheck(c.kind)),
                      HealthStrings.ignore: () => act(healthClient.ignoreCheck(c.kind, ignored: true)),
                    }),
                  ),
                for (final s in report.heldSweeps)
                  ListRow(
                    icon: Icons.search_off,
                    title: HealthStrings.sweep(s.name, s.missing),
                    subtitle: HealthStrings.sweepDetail,
                    trailing: TextButton(
                      onPressed: () => _choose(context, HealthStrings.sweep(s.name, s.missing), {
                        HealthStrings.hide: () => act(sources.resolveHeldSweep(s.folderId, hide: true)),
                        HealthStrings.keep: () => act(sources.resolveHeldSweep(s.folderId, hide: false)),
                      }),
                      child: const Text(HealthStrings.review),
                    ),
                  ),
                for (final u in report.unlisted)
                  ListRow(
                    icon: Icons.folder_off_outlined,
                    title: u.path,
                    subtitle: HealthStrings.cause(u.cause),
                    trailing: TextButton(
                      onPressed: () => act(sources.indexFolder(u.folderId)),
                      child: const Text(HealthStrings.retry),
                    ),
                  ),
              ],
              if (groups.isNotEmpty) ...[
                const SectionHeader(HealthStrings.files),
                for (final e in groups)
                  ListRow(
                    icon: _icon(e.key),
                    title: HealthStrings.group(e.key),
                    trailing: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [Text('${e.value.files + e.value.hidden}'), const Icon(Icons.chevron_right)],
                    ),
                    onTap: () => context.push(Routes.healthGroup(e.key)),
                  ),
              ],
              const Divider(),
              ListRow(
                icon: Icons.fact_check_outlined,
                title: HealthStrings.checks,
                subtitle: HealthStrings.checksFine(
                  report.checks.where((c) => c.severity == Severity.fine).length,
                  report.checks.length,
                ),
                trailing: const Icon(Icons.chevron_right),
                onTap: () => context.push(Routes.healthChecks),
              ),
            ],
          );
        },
      ),
    );
  }

  static IconData _icon(ProblemGroup g) => switch (g) {
    ProblemGroup.waiting => Icons.schedule,
    ProblemGroup.setAside => Icons.block,
    ProblemGroup.unreadable => Icons.help_outline,
    ProblemGroup.noPreview => Icons.image_not_supported_outlined,
    ProblemGroup.ignored => Icons.notifications_off_outlined,
  };

  static Future<void> _choose(BuildContext context, String title, Map<String, VoidCallback> choices) async {
    final chosen = await showSheet<VoidCallback>(
      context,
      builder: (context) => Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
            child: Text(title, style: Theme.of(context).textTheme.titleMedium),
          ),
          for (final e in choices.entries) ListRow(title: e.key, onTap: () => Navigator.pop(context, e.value)),
        ],
      ),
    );
    chosen?.call();
  }
}
