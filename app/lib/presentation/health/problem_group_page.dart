// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/health.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';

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
    final l10n = context.l10n;

    Future<void> retry({Set<String>? ids}) async {
      final retried = await healthClient.retryProblems(group, ids: ids);
      container
        ..invalidate(problemsProvider(group))
        ..invalidate(healthProvider);
      if (context.mounted) showToast(context, retried > 0 ? l10n.healthTryingAgain : l10n.healthNothingToRetry);
    }

    Future<void> ignore({Set<String>? ids}) async {
      await healthClient.ignoreProblems(group, ids: ids, ignored: !ignoredGroup);
      container
        ..invalidate(problemsProvider(group))
        ..invalidate(healthProvider);
    }

    return PageScaffold(
      title: l10n.healthProblemGroup(group.name),
      actions: [
        if (!ignoredGroup) AppButton(emphasis: ButtonEmphasis.plain, onPressed: retry, label: l10n.healthRetryAll),
        AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: ignore,
          label: ignoredGroup ? l10n.healthStopIgnoring : l10n.healthIgnoreAll,
        ),
      ],
      body: AsyncBody(
        values: [files],
        onRetry: () => ref.invalidate(problemsProvider(group)),
        builder: (context) {
          final list = files.requireValue;
          if (list.isEmpty && hidden == 0) {
            return StateView.empty(icon: Icons.check_circle_outline, title: l10n.healthNothingHere);
          }
          return ListView(
            children: [
              for (final f in list)
                ListRow(
                  icon: Icons.insert_drive_file_outlined,
                  title: f.name,
                  subtitle: '${_problem(l10n, f)}\n${_where(l10n, f)}',
                  onTap: () => _fileSheet(context, f, ignoredGroup, retry: retry, ignore: ignore),
                ),
              if (hidden > 0) ListRow(icon: Icons.visibility_off_outlined, title: l10n.healthHiddenItems(hidden)),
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
  }) {
    final l10n = context.l10n;
    return showSheet<void>(
      context,
      builder: (sheet) => Padding(
        padding: const EdgeInsets.symmetric(horizontal: Space.l),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.s,
          children: [
            Text(f.name, style: Theme.of(sheet).textTheme.titleMedium),
            Text(_where(l10n, f)),
            Text(_problem(l10n, f)),
            Text(_tries(l10n, f), style: Theme.of(sheet).textTheme.bodySmall),
            ExpansionTile(
              title: Text(l10n.healthTechnicalDetails),
              tilePadding: EdgeInsets.zero,
              children: [SelectableText(_technical(l10n, f))],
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
                  label: l10n.commonOpen,
                ),
                if (!ignoredGroup)
                  AppButton(
                    onPressed: () {
                      Navigator.pop(sheet);
                      retry(ids: {f.id});
                    },
                    label: l10n.healthRetry,
                  ),
                AppButton(
                  emphasis: ButtonEmphasis.plain,
                  onPressed: () {
                    Navigator.pop(sheet);
                    ignore(ids: {f.id});
                  },
                  label: ignoredGroup ? l10n.healthStopIgnoring : l10n.healthIgnore,
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

String _tries(AppLocalizations l10n, ProblemFile f) => [
  l10n.healthTries(f.attempts, f.maxAttempts),
  if (f.lastTry case final at?) l10n.healthTriesLast(formatWhen(l10n, at)),
  if (f.nextTry case final at?) l10n.healthTriesNext(formatWhen(l10n, at)),
].join(' · ');

String _where(AppLocalizations l10n, ProblemFile f) => '${f.folder} · ${formatBytes(l10n, f.bytes)}';

String _problem(AppLocalizations l10n, ProblemFile f) => switch (f.failure) {
  ProblemFailure.notFound => l10n.healthProblemNotFound,
  ProblemFailure.changed => l10n.healthProblemChanged,
  ProblemFailure.interrupted => l10n.healthProblemInterrupted,
  ProblemFailure.readFailed || ProblemFailure.other || null => switch (f.kind) {
    ProblemKind.unreadable => l10n.healthProblemUnreadable,
    ProblemKind.undecodable => l10n.healthProblemUndecodable,
    ProblemKind.waiting || ProblemKind.setAside => l10n.healthCause(f.cause.name),
  },
};

String _technical(AppLocalizations l10n, ProblemFile f) => [
  l10n.healthTechnicalFile('${f.folder}/${f.name}', f.bytes),
  f.attempts > 0
      ? l10n.healthTechnicalStageAttempt(f.kind.name, f.stage.name, f.attempts, f.maxAttempts)
      : l10n.healthTechnicalStage(f.kind.name, f.stage.name),
  if (f.failure case final failure?) l10n.healthTechnicalCause(failure.name),
  ?f.detail,
].join('\n');
