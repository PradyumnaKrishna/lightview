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
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_note.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'download_dialog.dart';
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
          // Nothing of it is on the phone yet: no analysis to show, nothing to remove.
          final off = f.state is FeatureOff || f.state is FeatureDownloading && f.missingBytes == 0;
          return ListView(
            padding: Insets.list,
            children: [
              PageNote(
                l10n.smartFeaturesAbout(
                  feature.name,
                  l10n.searchExample(SearchExample.dog.name),
                  l10n.searchExample(SearchExample.cake.name),
                  l10n.searchExample(SearchExample.snow.name),
                ),
              ),
              if (off)
                _Models(f)
              else ...[
                _Analysis(f),
                if (f.offered) ...[GroupTitle(l10n.smartFeaturesAccuracy), _Accuracy(f)],
                GroupTitle(l10n.smartFeaturesOnThisPhone),
                _Models(f),
                ListRow(
                  title: l10n.smartFeaturesRemove(title),
                  destructive: true,
                  onTap: () => _remove(context, ref, f),
                ),
              ],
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
    Widget row(PeopleMode option, String subtitle, {double? progress, bool failed = false, Widget? action}) =>
        ListRow.radio(
          title: _modeName(l10n, option),
          subtitle: subtitle,
          progress: progress,
          failed: failed,
          trailing: action,
          checked: option == mode,
          onTap: () {
            if (option != mode && change is! ModeDownloading) unawaited(_choose(option));
          },
        );
    return Column(
      children: [
        row(PeopleMode.standard, switch (change) {
          ModeSwitching(to: PeopleMode.mostAccurate, updating: false) => l10n.smartFeaturesStandardWhileSwitching,
          _ => l10n.smartFeaturesStandardAbout,
        }),
        switch (change) {
          ModeDownloading(:final done, :final total, :final fraction) => row(
            PeopleMode.mostAccurate,
            l10n.smartFeaturesDownloadingProgress(_doneOf(l10n, done, total)),
            progress: fraction,
            action: AppButton(
              emphasis: ButtonEmphasis.plain,
              label: MaterialLocalizations.of(context).cancelButtonLabel,
              onPressed: () => unawaited(features.cancelDownload(Feature.people)),
            ),
          ),
          ModeFailed(:final failure) => row(
            PeopleMode.mostAccurate,
            failureText(
              l10n,
              Feature.people,
              failure,
              f.accurateBytes,
              title: _modeName(l10n, PeopleMode.mostAccurate),
            ),
            failed: true,
            action: AppButton(
              emphasis: ButtonEmphasis.tonal,
              label: l10n.commonTryAgain,
              onPressed: () => unawaited(_choose(PeopleMode.mostAccurate)),
            ),
          ),
          _ when mode == PeopleMode.mostAccurate => row(PeopleMode.mostAccurate, l10n.smartFeaturesAccurateAbout),
          _ => row(
            PeopleMode.mostAccurate,
            f.accurateSeconds > 0
                ? l10n.smartFeaturesAccurateOfferTimed(
                    formatBytes(l10n, f.accurateBytes),
                    analysisHours(f.accurateSeconds) ?? 0,
                  )
                : l10n.smartFeaturesAccurateOffer(formatBytes(l10n, f.accurateBytes)),
          ),
        },
      ],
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
      FeatureOff() => (l10n.smartFeaturesStatusOff(formatBytes(l10n, f.downloadBytes)), false),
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
        FeatureDownloading() => AppButton(
          emphasis: ButtonEmphasis.plain,
          label: MaterialLocalizations.of(context).cancelButtonLabel,
          onPressed: () => unawaited(features.cancelDownload(f.feature)),
        ),
        FeatureOff() => AppButton(
          emphasis: ButtonEmphasis.tonal,
          label: l10n.commonTurnOn,
          onPressed: () => unawaited(turnOn(context, f.feature)),
        ),
        _ => null,
      },
      value: switch (f.state) {
        FeatureDownloading() || FeatureOff() => null,
        _ when lacking => null,
        _ => formatBytes(l10n, f.installedBytes),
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
