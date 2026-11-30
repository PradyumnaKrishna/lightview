// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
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
import '../common_text.dart';
import 'download_dialog.dart';
import 'licence_dialog.dart';
import 'smart_features_text.dart';

/// One smart feature's page: what its analysis is doing, People's
/// Accuracy as two radio rows, its models with any download they need, and Remove.
class SmartFeaturePage extends ConsumerWidget {
  const SmartFeaturePage({super.key, required this.feature});

  final Feature feature;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.watch(smartFeaturesProvider);
    final title = featureText(feature).title;
    return PageScaffold(
      title: title,
      body: AsyncBody(
        values: [features],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(smartFeaturesProvider),
        builder: (context) {
          final f = features.requireValue.firstWhere((f) => f.feature == feature);
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xxl),
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.m),
                child: Text(switch (feature) {
                  Feature.people => 'Finds and groups the faces in your photos, on this phone.',
                  Feature.photoSearch => 'Finds photos by what\'s in them, on this phone.',
                }, style: context.textStyles.muted),
              ),
              _Analysis(f),
              if (f.offered) ...[const GroupTitle('Accuracy'), _Accuracy(f)],
              const GroupTitle('On this phone'),
              _Models(f),
              ListRow(title: 'Remove $title', destructive: true, onTap: () => _remove(context, ref, f)),
            ],
          );
        },
      ),
    );
  }

  Future<void> _remove(BuildContext context, WidgetRef ref, SmartFeature f) async {
    final title = featureText(feature).title;
    final sure = await confirm(
      context,
      title: 'Remove $title?',
      message: switch (feature) {
        Feature.people =>
          'This removes its face models (${formatBytes(f.installedBytes)}) and the faces it found. Names you gave stay.',
        Feature.photoSearch => 'This removes the model and what it found in your photos. Names you gave stay.',
      },
      action: 'Remove',
      destructive: true,
    );
    if (!sure || !context.mounted) return;
    final removed = await ref.read(smartFeaturesClientProvider).remove(feature);
    if (!context.mounted) return;
    if (!removed) {
      showToast(context, '$title is downloading: cancel it first');
      return;
    }
    showToast(context, '$title removed');
    context.pop();
  }
}

class _Analysis extends StatelessWidget {
  const _Analysis(this.f);

  final SmartFeature f;

  @override
  Widget build(BuildContext context) {
    // Without a file analysis waits; a lacking add-on holds the deeper passes alone.
    final paused = f.state is FeatureCantLoad || f.missingBytes > 0 && f.firstPassDone && f.left > 0;
    final (String subtitle, double? progress) = switch (f.modeChange) {
      _ when paused => ('Paused until the file is back', null),
      ModeSwitching(:final to, :final facesLeft, :final faces, :final updating) => (
        '${updating ? '${modeName(to)} · updating' : 'Switching to ${modeName(to)}'} · '
            '${formatCount(facesLeft)} ${facesLeft == 1 ? 'face' : 'faces'} left',
        _fractionDone(facesLeft, faces),
      ),
      _ when f.left > 0 => (
        '${formatCount(f.left)} ${f.left == 1 ? 'photo' : 'photos'} left',
        _fractionDone(f.left, f.total),
      ),
      _ => ('All photos analysed', null),
    };
    return ListRow(title: 'Analysis', subtitle: subtitle, progress: progress, failed: paused);
  }
}

double _fractionDone(int left, int of) => of > 0 ? ((of - left) / of).clamp(0.0, 1.0) : 0;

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
    final client = ref.read(smartFeaturesClientProvider);
    final mode = f.mode ?? PeopleMode.standard;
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
              ModeSwitching(to: PeopleMode.mostAccurate, updating: false) => 'In use until Most accurate is ready.',
              _ => 'Fast. Uses the files you have.',
            },
          ),
          switch (change) {
            ModeDownloading(:final done, :final total, :final fraction) => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: 'Downloading · ${_doneOf(done, total)}',
              progress: fraction,
              action: ('Cancel', () => unawaited(client.cancelDownload(Feature.people))),
            ),
            ModeFailed(:final failure) => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: failureText(Feature.people, failure, f.accurateBytes, title: 'Most accurate'),
              failed: true,
              action: ('Try again', () => unawaited(_choose(PeopleMode.mostAccurate))),
            ),
            _ when mode == PeopleMode.mostAccurate => const _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle: 'Finds more small faces and faces in group photos.',
            ),
            _ => _ModeRow(
              mode: PeopleMode.mostAccurate,
              subtitle:
                  'Finds more small faces and faces in group photos. ${formatBytes(f.accurateBytes)}'
                  '${f.accurateSeconds > 0 ? ', then ${_hoursText(analysisHours(f.accurateSeconds))} while charging' : ''}.',
            ),
          },
        ],
      ),
    );
  }

  /// Most accurate returns only once its download ends; taps are ignored until then.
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
    final client = ref.read(smartFeaturesClientProvider);
    final ModeOutcome outcome;
    try {
      outcome = await client.setMode(mode);
    } on Object {
      if (mounted) showToast(context, 'Couldn\'t switch to ${modeName(mode)}', kind: ToastKind.error);
      return;
    }
    if (!mounted) return;
    switch (outcome) {
      case ModeOutcome.done || ModeOutcome.failed || ModeOutcome.cancelled:
        break;
      case ModeOutcome.busy:
        showToast(context, 'People is downloading: wait for it to finish');
      case ModeOutcome.notOffered:
        showToast(context, 'Most accurate isn\'t offered on this phone');
      case ModeOutcome.notOn:
        showToast(context, 'Most accurate needs People on and working first');
      case ModeOutcome.needsConsent:
        final people = ref.read(peopleFeatureProvider);
        if (people == null || !await showLicence(context, people)) return;
        await client.acceptLicence(Feature.people);
        if (mounted) await _request(mode);
    }
  }
}

/// One mode's radio row, with a text button at the end for its download's [action].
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
      title: Text(modeName(mode)),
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

/// The feature's models and licence with what they take, or what they need downloaded: tapping
/// the row then downloads it, with its progress and Cancel in the row.
class _Models extends ConsumerWidget {
  const _Models(this.f);

  final SmartFeature f;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final client = ref.read(smartFeaturesClientProvider);
    // How it went shows in the stream the row follows; a call that failed outright leaves it to tap again.
    void download() => unawaited(client.download(f.feature).catchError((Object _) {}));
    final lacking = f.state is FeatureCantLoad || f.missingBytes > 0;
    final (String subtitle, bool failed) = switch (f.state) {
      FeatureDownloading(:final done, :final total) => ('Downloading · ${_doneOf(done, total)}', false),
      _ when lacking && f.lastFailure != null => (
        '${failureText(f.feature, f.lastFailure!, f.missingBytes > 0 ? f.missingBytes : f.downloadBytes)} '
            'Tap to try again.',
        true,
      ),
      FeatureCantLoad() => ('Can\'t load. Tap to download again.', true),
      _ when f.missingBytes > 0 => (
        'Needs ${f.missingFiles == 1 ? 'a file' : '${f.missingFiles} files'} (${formatBytes(f.missingBytes)}). '
            'Tap to download.',
        true,
      ),
      _ => (
        switch (f.feature) {
          Feature.people => 'InsightFace · non-commercial research only',
          Feature.photoSearch => 'SigLIP · ${f.licenceName}',
        },
        false,
      ),
    };
    return ListRow(
      title: 'Models',
      subtitle: subtitle,
      failed: failed,
      progress: switch (f.state) {
        FeatureDownloading(:final fraction) => fraction,
        _ => null,
      },
      trailing: switch (f.state) {
        FeatureDownloading() => TextButton(
          onPressed: () => unawaited(client.cancelDownload(f.feature)),
          child: const Text('Cancel'),
        ),
        _ when lacking => null,
        _ => Text(formatBytes(f.installedBytes), style: Theme.of(context).textTheme.bodyLarge),
      },
      onTap: lacking && f.state is! FeatureDownloading ? download : null,
    );
  }
}

/// "74.1 of 176 MB": [done] of [total] bytes, the unit once where both share it.
String _doneOf(int done, int total) {
  final d = formatBytes(done);
  final t = formatBytes(total);
  final unit = t.substring(t.lastIndexOf(' '));
  return d.endsWith(unit) ? '${d.substring(0, d.length - unit.length)} of $t' : '$d of $t';
}

/// To the hour under 10 hours, to 5 above; null under an hour.
@visibleForTesting
int? analysisHours(int seconds) {
  final hours = seconds / Duration.secondsPerHour;
  if (hours < 1) return null;
  return hours < 10 ? hours.round() : (hours / 5).round() * 5;
}

String _hoursText(int? hours) => switch (hours) {
  null => 'under an hour',
  1 => 'about 1 hour',
  _ => 'about $hours hours',
};
