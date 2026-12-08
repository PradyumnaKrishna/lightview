// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/photo_search.dart';
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../providers/smart_features_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'licence_dialog.dart';
import 'smart_features_text.dart';

class SmartFeaturePage extends ConsumerWidget {
  const SmartFeaturePage({super.key, required this.feature});

  final Feature feature;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.watch(smartFeaturesProvider);
    final l10n = context.l10n;
    final title = l10n.smartFeaturesName(feature.name);
    return PageScaffold(
      title: title,
      body: AsyncBody(
        values: [features],
        onRetry: () => ref.invalidate(smartFeaturesProvider),
        builder: (context) {
          final f = features.requireValue.firstWhere((f) => f.feature == feature);
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xxl),
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.m),
                child: Text(
                  l10n.smartFeaturesAbout(
                    feature.name,
                    l10n.searchExample(SearchExample.dog.name),
                    l10n.searchExample(SearchExample.cake.name),
                    l10n.searchExample(SearchExample.snow.name),
                  ),
                  style: context.textStyles.muted,
                ),
              ),
              _Analysis(f),
              if (f.offered) ...[GroupTitle(l10n.smartFeaturesAccuracy), _Accuracy(f)],
              GroupTitle(l10n.smartFeaturesOnThisPhone),
              _Models(f),
              ListRow(title: l10n.smartFeaturesRemove(title), destructive: true, onTap: () => _remove(context, ref, f)),
              for (final licence in f.licences)
                Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, 0),
                  child: Text(
                    licence.text,
                    style: Theme.of(context).textTheme.bodySmall?.merge(context.textStyles.muted),
                  ),
                ),
            ],
          );
        },
      ),
    );
  }

  Future<void> _remove(BuildContext context, WidgetRef ref, SmartFeature f) async {
    final l10n = context.l10n;
    final title = l10n.smartFeaturesName(feature.name);
    final sure = await confirm(
      context,
      title: l10n.smartFeaturesRemoveTitle(title),
      message: switch (feature) {
        Feature.people => l10n.smartFeaturesRemovePeopleMessage(formatBytes(l10n, f.installedBytes)),
        Feature.photoSearch => l10n.smartFeaturesRemoveSearchMessage(formatBytes(l10n, f.installedBytes)),
      },
      action: l10n.commonRemove,
      destructive: true,
    );
    if (!sure || !context.mounted) return;
    final removed = await ref.read(smartFeaturesProvider.notifier).remove(feature);
    if (!context.mounted) return;
    if (!removed) {
      showToast(context, l10n.smartFeaturesStillDownloading(title));
      return;
    }
    showToast(context, l10n.smartFeaturesRemoved(title));
    context.pop();
  }
}

class _Analysis extends StatelessWidget {
  const _Analysis(this.f);

  final SmartFeature f;

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final paused = f.state is FeatureCantLoad || f.missingBytes > 0 && f.firstPassDone && f.left > 0;
    final (String subtitle, double? progress) = switch (f.modeChange) {
      _ when paused => (l10n.smartFeaturesPausedForFile, null),
      ModeSwitching(:final to, :final facesLeft, :final faces, :final updating) => (
        '${updating ? l10n.smartFeaturesModeUpdating(_modeName(l10n, to)) : l10n.smartFeaturesSwitchingTo(_modeName(l10n, to))} · '
            '${percentText(l10n, fractionDone(facesLeft, faces))}',
        fractionDone(facesLeft, faces),
      ),
      _ when f.left > 0 => (analysisLine(l10n, f), fractionDone(f.left, f.total)),
      _ => (l10n.smartFeaturesAllAnalysed, null),
    };
    return ListRow(title: l10n.smartFeaturesAnalysisTitle, subtitle: subtitle, progress: progress, failed: paused);
  }
}

class _Accuracy extends ConsumerStatefulWidget {
  const _Accuracy(this.f);

  final SmartFeature f;

  @override
  ConsumerState<_Accuracy> createState() => _AccuracyState();
}

class _AccuracyState extends ConsumerState<_Accuracy> {
  // Until the engine shows the download, a second tap would be answered busy.
  var _choosing = false;

  @override
  Widget build(BuildContext context) {
    final f = widget.f;
    final change = f.modeChange;
    final features = ref.read(smartFeaturesProvider.notifier);
    final mode = f.mode ?? PeopleMode.standard;
    final l10n = context.l10n;
    return RadioGroup<PeopleMode>(
      groupValue: mode,
      onChanged: (picked) {
        if (picked != null && picked != mode && change is! ModeDownloading) unawaited(_choose(picked));
      },
      child: Column(
        children: [
          _ModeRow(
            mode: PeopleMode.standard,
            subtitle: switch (change) {
              ModeSwitching(to: PeopleMode.mostAccurate, updating: false) => l10n.smartFeaturesStandardWhileSwitching,
              _ => l10n.smartFeaturesStandardAbout,
            },
          ),
          switch (change) {
            ModeDownloading(:final done, :final total, :final fraction) => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: l10n.smartFeaturesDownloadingProgress(_doneOf(l10n, done, total)),
              progress: fraction,
              action: (
                MaterialLocalizations.of(context).cancelButtonLabel,
                () => unawaited(features.cancelDownload(Feature.people)),
              ),
            ),
            ModeFailed(:final failure) => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: failureText(
                l10n,
                Feature.people,
                failure,
                f.accurateBytes,
                title: _modeName(l10n, PeopleMode.mostAccurate),
              ),
              failed: true,
              action: (l10n.commonTryAgain, () => unawaited(_choose(PeopleMode.mostAccurate))),
            ),
            _ when mode == PeopleMode.mostAccurate => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: l10n.smartFeaturesAccurateAbout,
            ),
            _ => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: f.accurateSeconds > 0
                  ? l10n.smartFeaturesAccurateOfferTimed(
                      formatBytes(l10n, f.accurateBytes),
                      analysisHours(f.accurateSeconds) ?? 0,
                    )
                  : l10n.smartFeaturesAccurateOffer(formatBytes(l10n, f.accurateBytes)),
            ),
          },
        ],
      ),
    );
  }

  Future<void> _choose(PeopleMode mode) async {
    if (_choosing) return;
    _choosing = true;
    try {
      await _request(mode);
    } finally {
      _choosing = false;
    }
  }

  Future<void> _request(PeopleMode mode) async {
    final features = ref.read(smartFeaturesProvider.notifier);
    final ModeOutcome outcome;
    try {
      outcome = await features.setMode(mode);
    } on Object {
      if (mounted) {
        showToast(
          context,
          context.l10n.smartFeaturesCouldntSwitch(_modeName(context.l10n, mode)),
          kind: ToastKind.error,
        );
      }
      return;
    }
    if (!mounted) return;
    switch (outcome) {
      case ModeOutcome.done || ModeOutcome.failed || ModeOutcome.cancelled:
        break;
      case ModeOutcome.busy:
        showToast(context, context.l10n.smartFeaturesPeopleBusy);
      case ModeOutcome.notOffered:
        showToast(context, context.l10n.smartFeaturesAccurateNotOffered);
      case ModeOutcome.notOn:
        showToast(context, context.l10n.smartFeaturesAccurateNeedsPeople);
      case ModeOutcome.needsConsent:
        final people = ref.read(peopleFeatureProvider);
        if (people == null || !await showLicence(context, people)) return;
        await features.acceptLicence(Feature.people);
        if (mounted) await _request(mode);
    }
  }
}

class _ModeRow extends StatelessWidget {
  const _ModeRow({required this.mode, required this.subtitle, this.progress, this.failed = false, this.action});

  final PeopleMode mode;
  final String subtitle;
  final double? progress;
  final bool failed;
  final (String, VoidCallback)? action;

  @override
  Widget build(BuildContext context) {
    final progress = this.progress;
    final action = this.action;
    return RadioListTile<PeopleMode>(
      value: mode,
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
      title: Text(_modeName(context.l10n, mode)),
      subtitle: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.s,
        children: [
          Text(subtitle, style: failed ? context.textStyles.danger : context.textStyles.muted),
          if (progress != null) ProgressLine(value: progress),
        ],
      ),
      secondary: action == null ? null : TextButton(onPressed: action.$2, child: Text(action.$1)),
    );
  }
}

class _Models extends ConsumerWidget {
  const _Models(this.f);

  final SmartFeature f;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.read(smartFeaturesProvider.notifier);
    final l10n = context.l10n;
    // A call that failed outright leaves the row as it was, to tap again.
    void download() => unawaited(features.download(f.feature).catchError((Object _) {}));
    final lacking = f.state is FeatureCantLoad || f.missingBytes > 0;
    final (String subtitle, bool failed) = switch (f.state) {
      FeatureDownloading(:final done, :final total) => (
        l10n.smartFeaturesDownloadingProgress(_doneOf(l10n, done, total)),
        false,
      ),
      _ when lacking && f.lastFailure != null => (
        l10n.smartFeaturesTapToTryAgain(
          failureText(l10n, f.feature, f.lastFailure!, f.missingBytes > 0 ? f.missingBytes : f.downloadBytes),
        ),
        true,
      ),
      FeatureCantLoad() => (l10n.smartFeaturesCantLoad, true),
      _ when f.missingBytes > 0 => (
        l10n.smartFeaturesNeedsFiles(f.missingFiles, formatBytes(l10n, f.missingBytes)),
        true,
      ),
      _ => (
        switch (f.feature) {
          Feature.people => l10n.smartFeaturesPeopleLicence,
          Feature.photoSearch => {for (final l in f.licences) l10n.smartFeaturesSearchLicence(l.name)}.join('\n'),
        },
        false,
      ),
    };
    return ListRow(
      title: l10n.smartFeaturesModels,
      subtitle: subtitle,
      failed: failed,
      progress: switch (f.state) {
        FeatureDownloading(:final fraction) => fraction,
        _ => null,
      },
      trailing: switch (f.state) {
        FeatureDownloading() => TextButton(
          onPressed: () => unawaited(features.cancelDownload(f.feature)),
          child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
        ),
        _ when lacking => null,
        _ => Text(formatBytes(l10n, f.installedBytes), style: Theme.of(context).textTheme.bodyLarge),
      },
      onTap: lacking && f.state is! FeatureDownloading ? download : null,
    );
  }
}

String _doneOf(AppLocalizations l10n, int done, int total) {
  final d = formatBytes(l10n, done);
  final t = formatBytes(l10n, total);
  final unit = t.substring(t.lastIndexOf(' '));
  return l10n.smartFeaturesDoneOf(d.endsWith(unit) ? d.substring(0, d.length - unit.length) : d, t);
}

/// To the hour under 10 hours, to 5 above; null under an hour.
@visibleForTesting
int? analysisHours(int seconds) {
  final hours = seconds / Duration.secondsPerHour;
  if (hours < 1) return null;
  return hours < 10 ? hours.round() : (hours / 5).round() * 5;
}

String _modeName(AppLocalizations l10n, PeopleMode mode) => l10n.smartFeaturesModeName(mode.name);
