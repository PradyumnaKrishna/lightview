// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'health_strings.dart';

/// Hidden files are counted, never named.
class ProblemGroupPage extends ConsumerWidget {
  const ProblemGroupPage({super.key, required this.group});

  final ProblemGroup group;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final healthClient = ref.read(healthClientProvider);
    final container = ProviderScope.containerOf(context);
    final files = ref.watch(problemsProvider(group));
    final hidden = ref.watch(healthProvider).value?.groups[group]?.hidden ?? 0;
    final ignoredGroup = group == ProblemGroup.ignored;

    Future<void> retry({Set<String>? ids}) async {
      final outcome = await healthClient.retryProblems(group, ids: ids);
      container
        ..invalidate(problemsProvider(group))
        ..invalidate(healthProvider);
      if (context.mounted) {
        outcome is Failed
            ? showToast(context, CommonStrings.notNow, kind: ToastKind.error)
            : showToast(context, 'Trying again');
      }
    }

    Future<void> ignore({Set<String>? ids}) async {
      await healthClient.ignoreProblems(group, ids: ids, ignored: !ignoredGroup);
      container
        ..invalidate(problemsProvider(group))
        ..invalidate(healthProvider);
    }

    return PageScaffold(
      title: HealthStrings.group(group),
      actions: [
        if (!ignoredGroup) AppButton(emphasis: ButtonEmphasis.plain, onPressed: retry, label: 'Retry all'),
        AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: ignore,
          label: ignoredGroup ? 'Stop ignoring' : 'Ignore all',
        ),
      ],
      body: AsyncBody(
        values: [files],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(problemsProvider(group)),
        builder: (context) {
          final list = files.requireValue;
          if (list.isEmpty && hidden == 0) {
            return const StateView.empty(icon: Icons.check_circle_outline, title: 'Nothing here');
          }
          return ListView(
            children: [
              for (final f in list)
                ListRow(
                  icon: Icons.insert_drive_file_outlined,
                  title: f.name,
                  subtitle: '${f.detail ?? HealthStrings.cause(f.cause)}\n${HealthStrings.where(f)}',
                  onTap: () => _fileSheet(context, f, ignoredGroup, retry: retry, ignore: ignore),
                ),
              if (hidden > 0) ListRow(icon: Icons.visibility_off_outlined, title: HealthStrings.hiddenItems(hidden)),
            ],
          );
        },
      ),
    );
  }

  Future<void> _fileSheet(
    BuildContext context,
    ProblemFile f,
    bool ignoredGroup, {
    required Future<void> Function({Set<String>? ids}) retry,
    required Future<void> Function({Set<String>? ids}) ignore,
  }) => showSheet<void>(
    context,
    builder: (sheet) => Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.s,
        children: [
          Text(f.name, style: Theme.of(sheet).textTheme.titleMedium),
          Text(HealthStrings.where(f)),
          Text(f.detail ?? HealthStrings.cause(f.cause)),
          Text(HealthStrings.tries(f), style: Theme.of(sheet).textTheme.bodySmall),
          ExpansionTile(
            title: const Text('Technical details'),
            tilePadding: EdgeInsets.zero,
            children: [SelectableText(f.technical)],
          ),
          Wrap(
            spacing: Space.s,
            children: [
              AppButton(
                emphasis: ButtonEmphasis.secondary,
                onPressed: () {
                  Navigator.pop(sheet);
                  context.push(Routes.viewerOfItem(f.id));
                },
                label: 'Open',
              ),
              if (!ignoredGroup)
                AppButton(
                  onPressed: () {
                    Navigator.pop(sheet);
                    retry(ids: {f.id});
                  },
                  label: HealthStrings.retry,
                ),
              AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: () {
                  Navigator.pop(sheet);
                  ignore(ids: {f.id});
                },
                label: ignoredGroup ? 'Stop ignoring' : HealthStrings.ignore,
              ),
            ],
          ),
        ],
      ),
    ),
  );
}
