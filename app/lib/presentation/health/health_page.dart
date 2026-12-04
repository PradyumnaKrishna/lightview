// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
import '../../providers/device_providers.dart';
import '../../providers/engine_providers.dart';
import '../../providers/health_providers.dart';
import '../../providers/sync_providers.dart';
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
import '../settings/backup_text.dart';
import 'health_text.dart';

class HealthPage extends ConsumerWidget {
  const HealthPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final health = ref.watch(healthProvider);
    final l10n = context.l10n;
    final syncProblem = ref.watch(syncProblemProvider);
    final needsOwner =
        ref.watch(statusProvider.select((s) => s.value?.needsOwner ?? 0)) + (syncProblem == null ? 0 : 1);
    final shown = health.value;
    return PageScaffold(
      title: l10n.healthTitle,
      actions: [
        IconButton(
          icon: const Icon(Icons.share_outlined),
          tooltip: l10n.healthShareReport,
          onPressed: shown == null
              ? null
              : () => ref.read(deviceProvider.notifier).shareDiagnostics(_report(l10n, shown)),
        ),
      ],
      body: AsyncBody(
        values: [health],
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
                        needsYou ? l10n.healthNeedCount(needsOwner) : l10n.healthHealthy,
                        style: Theme.of(context).textTheme.titleLarge,
                      ),
                    ),
                  ],
                ),
              ),
              if (needsYou) ...[
                SectionHeader(l10n.healthNeedsYou),
                if (syncProblem != null)
                  ListRow(
                    title: syncProblemText(l10n, syncProblem.problem, syncProblem.device),
                    onTap: () => context.push(Routes.settingsBackup),
                  ),
                for (final c in failing)
                  ListRow(
                    title: checkName(l10n, c),
                    subtitle: checkFactsText(l10n, c.facts),
                    trailing: switch (c.action) {
                      final action? => AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => _fix(context, ref, c.kind, action),
                        label: l10n.healthCheckAction(action.name),
                      ),
                      null => null,
                    },
                    onTap: () => _choose(context, checkName(l10n, c), {
                      if (c.action case final action?)
                        l10n.healthCheckAction(action.name): () => _fix(context, ref, c.kind, action),
                      l10n.healthIgnore: () => ref.read(healthProvider.notifier).ignoreCheck(c.kind, ignored: true),
                    }),
                  ),
                for (final s in report.heldSweeps)
                  ListRow(
                    title: l10n.healthSweep(s.missing, s.name),
                    subtitle: l10n.healthSweepQuestion,
                    trailing: AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _choose(context, l10n.healthSweep(s.missing, s.name), {
                        l10n.commonHide: () =>
                            ref.read(healthProvider.notifier).resolveHeldSweep(s.folderId, hide: true),
                        l10n.healthKeep: () =>
                            ref.read(healthProvider.notifier).resolveHeldSweep(s.folderId, hide: false),
                      }),
                      label: l10n.healthReview,
                    ),
                  ),
                for (final u in report.unlisted)
                  ListRow(
                    title: u.path,
                    subtitle: l10n.healthCause(u.cause.name),
                    trailing: AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () {
                        final health = ref.read(healthProvider.notifier);
                        _runNow(
                          context,
                          ref,
                          NowAction.check,
                          (onMobileData) => health.indexFolder(u.folderId, onMobileData: onMobileData),
                        );
                      },
                      label: l10n.healthRetry,
                    ),
                  ),
              ],
              if (groups.isNotEmpty || gone > 0) ...[
                SectionHeader(l10n.healthFiles),
                for (final e in groups)
                  ListRow(
                    icon: _icon(e.key),
                    title: l10n.healthProblemGroup(e.key.name),
                    trailing: Text('${e.value.files + e.value.hidden}'),
                    onTap: () => context.push(Routes.healthGroup(e.key)),
                  ),
                if (gone > 0)
                  ListRow(
                    icon: Icons.cloud_off_outlined,
                    title: l10n.healthGoneTitle,
                    trailing: Text('$gone'),
                    onTap: () => context.push(Routes.gone()),
                  ),
              ],
              const Divider(),
              ListRow(
                title: l10n.healthBackgroundChecks,
                subtitle: l10n.healthChecksFine(
                  report.checks.where((c) => c.severity == Severity.fine).length,
                  report.checks.length,
                ),
                onTap: () => context.push(Routes.healthChecks),
              ),
            ],
          );
        },
      ),
    );
  }

  static Future<void> _fix(BuildContext context, WidgetRef ref, CheckKind kind, CheckAction action) {
    final health = ref.read(healthProvider.notifier);
    Future<Outcome<void>> start(bool onMobileData) => health.fixCheck(kind, onMobileData: onMobileData);
    return switch (action) {
      CheckAction.indexNow => _runNow(context, ref, NowAction.check, start),
      CheckAction.readNow => _runNow(context, ref, NowAction.readDetails, start),
      CheckAction.allow || CheckAction.openSettings => _said(context, start(false)),
    };
  }

  static Future<void> _runNow(
    BuildContext context,
    WidgetRef ref,
    NowAction action,
    Future<Outcome<void>> Function(bool onMobileData) start,
  ) async {
    final onMobileData = await askMobileData(context, ref, action);
    if (onMobileData == null) return;
    final started = start(onMobileData);
    if (context.mounted) await _said(context, started);
  }

  static Future<void> _said(BuildContext context, Future<Outcome<void>> started) async {
    final outcome = await started;
    if (outcome case Failed(:final cause) when context.mounted) {
      final l10n = context.l10n;
      // Signed out or offline passes; anything else has no settings screen on this phone.
      showToast(
        context,
        cause == Cause.offline || cause == Cause.signedOut ? l10n.commonNotNow : l10n.healthCause(cause.name),
        kind: ToastKind.error,
      );
    }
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

/// Names no file or folder, like the diagnostics report: only counts, states and causes.
String _report(AppLocalizations l10n, HealthReport r) {
  String count(String name, int files, int hidden) =>
      hidden > 0 ? l10n.healthReportCountHidden(name, files + hidden, hidden) : l10n.healthReportCount(name, files);
  final text = StringBuffer('${l10n.healthTitle}\n\n${l10n.healthBackgroundChecks}\n');
  for (final c in r.checks) {
    final (name, state) = (checkName(l10n, c), l10n.healthSeverity(c.severity.name));
    text.writeln('  ${c.ignored ? l10n.healthReportCheckIgnored(name, state) : l10n.healthReportCheck(name, state)}');
  }
  final missing = r.heldSweeps.fold(0, (n, s) => n + s.missing);
  text
    ..writeln('\n${l10n.healthReportHeld(missing, r.heldSweeps.length)}')
    ..writeln('\n${l10n.healthReportUnlisted(r.unlisted.length)}');
  final byCause = <Cause, int>{};
  for (final u in r.unlisted) {
    byCause.update(u.cause, (n) => n + 1, ifAbsent: () => 1);
  }
  for (final MapEntry(key: c, value: n) in byCause.entries) {
    text.writeln('  ${l10n.healthReportCount(l10n.healthCause(c.name), n)}');
  }
  text.writeln('\n${count(l10n.healthGoneTitle, r.gone.files, r.gone.hidden)}');
  text.writeln('\n${l10n.healthReportProblems}');
  for (final MapEntry(key: g, value: n) in r.groups.entries) {
    text.writeln('  ${count(l10n.healthProblemGroup(g.name), n.files, n.hidden)}');
  }
  return text.toString();
}
