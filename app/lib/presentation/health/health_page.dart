// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../ask_mobile_data.dart';
import '../common_text.dart';
import '../settings/backup_text.dart';
import 'health_text.dart';

class HealthPage extends ConsumerWidget {
  const HealthPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final healthClient = ref.read(healthClientProvider);
    final sources = ref.read(sourcesClientProvider);
    final container = ProviderScope.containerOf(context);
    final health = ref.watch(healthProvider);
    final syncProblem = ref.watch(syncProblemProvider);
    final needsOwner =
        ref.watch(statusProvider.select((s) => s.value?.needsOwner ?? 0)) + (syncProblem == null ? 0 : 1);
    Future<void> act(Future<Object?> action) async {
      final outcome = await action;
      container.invalidate(healthProvider);
      if (outcome case Failed(:final cause) when context.mounted) {
        // Signed out or offline passes; anything else (no settings screen for it on this phone) is said as it is.
        showToast(
          context,
          cause == Cause.offline || cause == Cause.signedOut ? notNow : problemCauseText(cause),
          kind: ToastKind.error,
        );
      }
    }

    Future<void> runNow(NowAction action, Future<Object?> Function(bool onMobileData) start) async {
      final onMobileData = await askMobileData(context, ref, action);
      if (onMobileData != null) await act(start(onMobileData));
    }

    Future<void> fix(CheckKind kind, CheckAction action) {
      Future<Object?> start(bool onMobileData) => healthClient.fixCheck(kind, onMobileData: onMobileData);
      return switch (action) {
        CheckAction.indexNow => runNow(NowAction.check, start),
        CheckAction.readNow => runNow(NowAction.readDetails, start),
        CheckAction.allow || CheckAction.openSettings => act(start(false)),
      };
    }

    final device = ref.read(deviceClientProvider);
    final shown = health.value;
    return PageScaffold(
      title: 'Library health',
      actions: [
        IconButton(
          icon: const Icon(Icons.share_outlined),
          tooltip: 'Share report',
          // The page's summary ahead of the diagnostics: neither names a file or folder.
          onPressed: shown == null ? null : () => device.shareDiagnostics(_report(shown)),
        ),
      ],
      body: AsyncBody(
        values: [health],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(healthProvider),
        builder: (context) {
          final report = health.requireValue;
          final failing = report.checks.where((c) => c.severity == Severity.needsYou && !c.ignored).toList();
          final groups = report.groups.entries.where((e) => e.value.files + e.value.hidden > 0).toList();
          final gone = report.gone.files + report.gone.hidden;
          final needsYou =
              syncProblem != null || failing.isNotEmpty || report.heldSweeps.isNotEmpty || report.unlisted.isNotEmpty;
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
                        needsYou ? _needCount(needsOwner) : 'Your library is healthy',
                        style: Theme.of(context).textTheme.titleLarge,
                      ),
                    ),
                  ],
                ),
              ),
              if (needsYou) ...[
                const SectionHeader('Needs you'),
                if (syncProblem != null)
                  ListRow(
                    title: syncProblemText(syncProblem.problem, syncProblem.device),
                    onTap: () => context.push(Routes.settingsBackup),
                  ),
                for (final c in failing)
                  ListRow(
                    title: checkName(c),
                    subtitle: checkFactsText(c.facts),
                    trailing: switch (c.action) {
                      final action? => AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => fix(c.kind, action),
                        label: _action(action),
                      ),
                      null => null,
                    },
                    onTap: () => _choose(context, checkName(c), {
                      if (c.action case final action?) _action(action): () => fix(c.kind, action),
                      'Ignore': () => act(healthClient.ignoreCheck(c.kind, ignored: true)),
                    }),
                  ),
                for (final s in report.heldSweeps)
                  ListRow(
                    title: _sweep(s.name, s.missing),
                    subtitle: 'Hide them? They come back if they turn up again.',
                    trailing: AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _choose(context, _sweep(s.name, s.missing), {
                        'Hide': () => act(sources.resolveHeldSweep(s.folderId, hide: true)),
                        'Keep': () => act(sources.resolveHeldSweep(s.folderId, hide: false)),
                      }),
                      label: 'Review',
                    ),
                  ),
                for (final u in report.unlisted)
                  ListRow(
                    title: u.path,
                    subtitle: problemCauseText(u.cause),
                    trailing: AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => runNow(
                        NowAction.check,
                        (onMobileData) => sources.indexFolder(u.folderId, onMobileData: onMobileData),
                      ),
                      label: 'Retry',
                    ),
                  ),
              ],
              if (groups.isNotEmpty || gone > 0) ...[
                const SectionHeader('Files'),
                for (final e in groups)
                  ListRow(
                    icon: _icon(e.key),
                    title: problemGroupName(e.key),
                    trailing: Text('${e.value.files + e.value.hidden}'),
                    onTap: () => context.push(Routes.healthGroup(e.key)),
                  ),
                if (gone > 0)
                  ListRow(
                    icon: Icons.cloud_off_outlined,
                    title: 'Gone from Drive',
                    trailing: Text('$gone'),
                    onTap: () => context.push(Routes.gone()),
                  ),
              ],
              const Divider(),
              ListRow(
                title: 'Background checks',
                subtitle:
                    '${report.checks.where((c) => c.severity == Severity.fine).length} of ${report.checks.length} fine',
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

String _needCount(int n) => n == 1 ? '1 thing needs you' : '$n things need you';

String _sweep(String folder, int n) => '$n file${n == 1 ? '' : 's'} not found in $folder';

String _action(CheckAction a) => switch (a) {
  CheckAction.allow => 'Allow',
  CheckAction.openSettings => 'Open',
  CheckAction.indexNow => 'Index now',
  CheckAction.readNow => 'Read now',
};

/// Library health as plain text, for Share report ahead of the diagnostics report:
/// every check's state, the missing files held, the folders that couldn't be listed
/// and each problem group's count.
///
/// Like the diagnostics report, it names no file or folder, so only counts, states
/// and causes appear: a held sweep's folder, an unlisted path and a check's detail
/// (the listing check names folders) are left out.
String _report(HealthReport r) {
  final text = StringBuffer('Library health\n\nBackground checks\n');
  for (final c in r.checks) {
    text.writeln('  ${checkName(c)}: ${severityText(c.severity)}${c.ignored ? ' (ignored)' : ''}');
  }
  final missing = r.heldSweeps.fold(0, (n, s) => n + s.missing);
  text
    ..writeln('\nNot found, waiting for you to hide or keep: $missing files in ${r.heldSweeps.length} folders')
    ..writeln('\nFolders that couldn\'t be listed: ${r.unlisted.length}');
  final byCause = <Cause, int>{};
  for (final u in r.unlisted) {
    byCause.update(u.cause, (n) => n + 1, ifAbsent: () => 1);
  }
  for (final MapEntry(key: c, value: n) in byCause.entries) {
    text.writeln('  ${problemCauseText(c)}: $n');
  }
  text.writeln(
    '\nGone from Drive: ${r.gone.files + r.gone.hidden}${r.gone.hidden > 0 ? ' (${r.gone.hidden} hidden)' : ''}',
  );
  text.writeln('\nFiles with problems');
  for (final MapEntry(key: g, value: n) in r.groups.entries) {
    text.writeln('  ${problemGroupName(g)}: ${n.files + n.hidden}${n.hidden > 0 ? ' (${n.hidden} hidden)' : ''}');
  }
  return text.toString();
}
