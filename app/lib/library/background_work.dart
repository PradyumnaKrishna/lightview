// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:share_plus/share_plus.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'activity_page.dart';
import 'settings_page.dart';

/// Says when something holds background work back (battery optimisation, a rare
/// standby bucket, no run for a day and a half, ...), with Android's exemption prompt
/// at hand and a way to the [ReliabilityPage]. Hidden while every check passes or
/// the user ignored the ones that fail.
///
/// The checks change outside the app (power saving, system settings), so they are
/// asked again whenever the app comes back to the foreground.
class BackgroundWorkCard extends StatefulWidget {
  const BackgroundWorkCard({super.key, required this.api});

  final EngineHostApi api;

  @override
  State<BackgroundWorkCard> createState() => _BackgroundWorkCardState();
}

class _BackgroundWorkCardState extends State<BackgroundWorkCard> {
  late final AppLifecycleListener _lifecycle;
  List<HealthCheckMessage>? _failing;

  @override
  void initState() {
    super.initState();
    _lifecycle = AppLifecycleListener(onResume: _refresh);
    _refresh();
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final reliability = await widget.api.reliability();
    if (mounted) setState(() => _failing = reliability.checks.where((c) => c.ok == false && !c.ignored).toList());
  }

  Future<void> _allow() async {
    await widget.api.allowBackgroundWork();
    await _refresh();
  }

  /// Stops alerting about what fails now; a check that fails later still alerts.
  Future<void> _ignore(List<HealthCheckMessage> failing) async {
    for (final check in failing) {
      await widget.api.setHealthIgnored(check.kind, true);
    }
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final failing = _failing;
    if (failing == null || failing.isEmpty) return const SizedBox.shrink();
    final colors = Theme.of(context).colorScheme;
    final exemptMissing = failing.any((c) => c.kind == HealthKind.batteryExempt);
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Card(
        color: colors.tertiaryContainer,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 8, 4),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Icon(Icons.battery_alert_outlined, color: colors.onTertiaryContainer),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Text(
                      failing.length == 1
                          ? healthTitle(failing.single.kind, ok: false)
                          : '${failing.length} things may hold indexing back while Light View is closed.',
                      style: TextStyle(color: colors.onTertiaryContainer),
                    ),
                  ),
                ],
              ),
              OverflowBar(
                alignment: MainAxisAlignment.end,
                children: [
                  TextButton(onPressed: () => _ignore(failing), child: const Text('Ignore')),
                  TextButton(
                    onPressed: () async {
                      await Navigator.of(context)
                          .push(MaterialPageRoute<void>(builder: (_) => ReliabilityPage(api: widget.api)));
                      await _refresh();
                    },
                    child: const Text('Review'),
                  ),
                  if (exemptMissing) TextButton(onPressed: _allow, child: const Text('Allow background work')),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Every health check with what to do about it, then recent background runs and how
/// the app's process ended, so "Android never ran it" can be told from "it was stopped";
/// and a diagnostics report, with no file or folder names, to share.
class ReliabilityPage extends StatefulWidget {
  const ReliabilityPage({super.key, required this.api, this.statusStream});

  final EngineHostApi api;

  /// When given, the page opens with the background settings ([BackgroundSettings]).
  final Stream<StatusMessage>? statusStream;

  @override
  State<ReliabilityPage> createState() => _ReliabilityPageState();
}

class _ReliabilityPageState extends State<ReliabilityPage> {
  late final AppLifecycleListener _lifecycle;
  ReliabilityMessage? _reliability;

  @override
  void initState() {
    super.initState();
    _lifecycle = AppLifecycleListener(onResume: _refresh);
    _refresh();
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final reliability = await widget.api.reliability();
    if (mounted) setState(() => _reliability = reliability);
  }

  Future<void> _open(SystemSettingsPage page) async {
    if (!await widget.api.openSystemSettings(page) && mounted) {
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('That settings page is not on this phone.')));
    }
  }

  /// Opens a page titled [title] listing [rows].
  void _page(String title, List<Widget> rows) => Navigator.of(context).push(
    MaterialPageRoute<void>(
      builder: (_) => Scaffold(
        appBar: AppBar(title: Text(title)),
        body: ListView(padding: const EdgeInsets.only(bottom: 32), children: rows),
      ),
    ),
  );

  Future<void> _shareDiagnostics() async {
    final report = await widget.api.diagnosticsReport();
    await SharePlus.instance.share(ShareParams(text: report, subject: 'Light View diagnostics'));
  }

  Widget? _action(HealthCheckMessage check) => switch (check.kind) {
    HealthKind.batteryExempt when check.ok == false => TextButton(
      onPressed: () async {
        await widget.api.allowBackgroundWork();
        await _refresh();
      },
      child: const Text('Allow'),
    ),
    HealthKind.samsungSleeping || HealthKind.standbyBucket when check.ok != true => TextButton(
      onPressed: () => _open(SystemSettingsPage.neverSleeping),
      child: const Text('Open'),
    ),
    HealthKind.backgroundRestricted when check.ok == false => TextButton(
      onPressed: () => _open(SystemSettingsPage.appDetails),
      child: const Text('Open'),
    ),
    // Listing again would only delay files that are listed already.
    HealthKind.details when check.ok == false => TextButton(
      onPressed: widget.api.readDetailsNow,
      child: const Text('Read now'),
    ),
    HealthKind.listing || HealthKind.lastRun when check.ok == false => TextButton(
      onPressed: widget.api.indexNow,
      child: const Text('Index now'),
    ),
    _ => null,
  };

  Widget _checkRow(HealthCheckMessage check, ColorScheme colors) => ListTile(
    leading: switch (check.ok) {
      true => Icon(Icons.check_circle_outline, color: colors.primary),
      false => Icon(Icons.warning_amber, color: colors.error),
      null => Icon(Icons.help_outline, color: colors.tertiary),
    },
    title: Text(healthTitle(check.kind, ok: check.ok)),
    subtitle: Text([healthHelp(check.kind, ok: check.ok), check.detail].where((t) => t.isNotEmpty).join('\n')),
    trailing: _action(check),
  );

  @override
  Widget build(BuildContext context) {
    final reliability = _reliability;
    final colors = Theme.of(context).colorScheme;
    if (reliability == null) {
      return Scaffold(
        appBar: AppBar(title: const Text('Background')),
        body: const Center(child: CircularProgressIndicator()),
      );
    }
    // Three checks say whether the library keeps up; the rest are what may hold it
    // back. The page shows what to act on; everything else is one tap away.
    const freshness = {HealthKind.listing, HealthKind.details, HealthKind.lastRun};
    final failing = [
      ...reliability.checks.where((c) => freshness.contains(c.kind) && c.ok == false),
      ...reliability.checks.where((c) => !freshness.contains(c.kind) && c.ok != true),
    ];
    final attention = failing.where((c) => !c.ignored).toList();
    final ignored = failing.where((c) => c.ignored).toList();
    final latest = reliability.runs.firstOrNull;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Background'),
        actions: [
          IconButton(tooltip: 'Share diagnostics', icon: const Icon(Icons.ios_share), onPressed: _shareDiagnostics),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.only(bottom: 32),
        children: [
          _StatusHeader(
            ok: attention.isEmpty,
            title: attention.isEmpty
                ? 'Background work is running well'
                : attention.length == 1
                ? '1 thing holds background work back'
                : '${attention.length} things hold background work back',
            line: latest == null ? 'No background run yet' : _lastRunLine(context, latest),
          ),
          if (widget.statusStream case final statusStream?)
            StreamBuilder<StatusMessage>(
              stream: statusStream,
              builder: (context, snapshot) => switch (snapshot.data) {
                null => const SizedBox.shrink(),
                final status => BackgroundSettings(api: widget.api, status: status),
              },
            ),
          if (attention.isNotEmpty) ...[
            const SettingGroupTitle(title: 'Needs attention'),
            for (final check in attention) _checkRow(check, colors),
          ],
          if (ignored.isNotEmpty) ...[
            const SettingGroupTitle(title: 'Ignored'),
            for (final check in ignored)
              ListTile(
                title: Text(healthTitle(check.kind, ok: check.ok)),
                subtitle: const Text('Not shown on Library'),
                trailing: TextButton(
                  onPressed: () async {
                    await widget.api.setHealthIgnored(check.kind, false);
                    await _refresh();
                  },
                  child: const Text('Alert again'),
                ),
              ),
          ],
          const Divider(height: 32),
          if (widget.statusStream case final statusStream?)
            ListTile(
              title: const Text('Activity'),
              subtitle: const Text('What is being listed, read and downloaded now'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => ActivityPage(api: widget.api, statusStream: statusStream),
                ),
              ),
            ),
          ListTile(
            title: const Text('Checks'),
            subtitle: Text(
              '${reliability.checks.where((c) => c.ok == true).length} of ${reliability.checks.length} fine',
            ),
            trailing: const Icon(Icons.chevron_right),
            onTap: () => _page('Checks', [for (final check in reliability.checks) _checkRow(check, colors)]),
          ),
          ListTile(
            title: const Text('Recent runs'),
            subtitle: Text(latest == null ? 'None yet' : _lastRunLine(context, latest)),
            trailing: const Icon(Icons.chevron_right),
            onTap: () => _page('Recent runs', [
              if (reliability.runs.isEmpty) const ListTile(title: Text('None yet')),
              for (final group in _grouped(reliability.runs)) _RunRow(run: group.$1, repeats: group.$2),
            ]),
          ),
        ],
      ),
    );
  }

  static String _lastRunLine(BuildContext context, RunMessage run) =>
      'Latest: ${run.work == 'exit' ? 'app ended (${run.trigger})' : '${run.work} (${run.trigger})'}'
      ' · ${formatMoment(context, run.startedAtMillis)}';

  /// Consecutive runs alike (same work, trigger and outcome) as one row with a count,
  /// so a backlog's dozens of "time up, continuing" passes read as one line.
  static List<(RunMessage, int)> _grouped(List<RunMessage> runs) {
    final groups = <(RunMessage, int)>[];
    for (final run in runs) {
      final last = groups.lastOrNull;
      if (last != null &&
          last.$1.work == run.work &&
          last.$1.trigger == run.trigger &&
          last.$1.outcome == run.outcome) {
        groups[groups.length - 1] = (last.$1, last.$2 + 1);
      } else {
        groups.add((run, 1));
      }
    }
    return groups;
  }
}

class _RunRow extends StatelessWidget {
  const _RunRow({required this.run, this.repeats = 1});

  /// The newest of [repeats] runs alike in a row.
  final RunMessage run;
  final int repeats;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final finished = run.finishedAtMillis;
    if (run.work == 'exit') {
      return ListTile(
        dense: true,
        leading: Icon(Icons.power_settings_new, color: colors.tertiary),
        title: Text('App process ended: ${run.trigger}${repeats > 1 ? ' ×$repeats' : ''}'),
        subtitle: Text(formatMoment(context, run.startedAtMillis)),
      );
    }
    final took = finished == null ? null : formatDuration(Duration(milliseconds: finished - run.startedAtMillis));
    final state = [
      if (run.foreground == true) 'foreground',
      if (run.charging == true) 'charging',
      if (run.batteryExempt == false) 'battery optimised',
      if (run.standbyBucket case final bucket?) 'bucket $bucket',
    ].join(', ');
    return ListTile(
      dense: true,
      leading: switch (run.outcome) {
        'done' || 'more' => Icon(Icons.check_circle_outline, color: colors.primary),
        'stopped' || 'waiting' => Icon(Icons.pause_circle_outline, color: colors.tertiary),
        'failed' => Icon(Icons.error_outline, color: colors.error),
        _ => Icon(Icons.help_outline, color: colors.outline),
      },
      title: Text(
        '${run.work == 'index' ? 'Index' : 'Previews'} (${run.trigger}) · '
        '${switch (run.outcome) {
          'done' => 'finished',
          'more' => 'time up, continuing',
          'waiting' => 'cloud unavailable',
          'stopped' => 'stopped',
          'failed' => 'failed',
          _ => finished == null ? 'running, or the app was killed' : 'ended',
        }}'
        '${repeats > 1 ? ' ×$repeats' : ''}',
      ),
      subtitle: Text(
        [formatMoment(context, run.startedAtMillis), ?took, if (state.isNotEmpty) state, ?run.detail].join(' · '),
      ),
    );
  }
}

/// A check's title, e.g. "Battery optimisation is on".
String healthTitle(HealthKind kind, {required bool? ok}) => switch (kind) {
  HealthKind.listing => ok == true ? 'Folders listed recently' : 'A folder has not been fully listed for 2 days',
  HealthKind.details => ok == true ? 'Photo details are up to date' : 'Some files have waited over a day for details',
  HealthKind.lastRun => ok == true ? 'Background work ran recently' : 'No background run has finished for 36 hours',
  HealthKind.batteryExempt => ok == true ? 'Battery optimisation is off' : 'Battery optimisation is on',
  HealthKind.standbyBucket => ok == true ? 'Android lets background work run' : 'Android rations background work',
  HealthKind.powerSave => ok == true ? 'Power saving is off' : 'Power saving is on',
  HealthKind.backgroundRestricted => ok == true ? 'Background use is allowed' : 'Background use is restricted',
  HealthKind.samsungSleeping => 'Samsung sleeping apps',
  HealthKind.storage => ok == true ? 'Enough free space' : 'The phone is nearly full',
  HealthKind.driveClient => 'Drive is not using your own Google client',
};

/// What a check means, and what to do when it fails.
String healthHelp(HealthKind kind, {required bool? ok}) => switch (kind) {
  HealthKind.listing => 'Deletions are noticed only by a complete listing.',
  HealthKind.details => '',
  HealthKind.lastRun => ok == true ? '' : 'Android may be holding the app back; see the checks below.',
  HealthKind.batteryExempt =>
    ok == true
        ? 'Passes may run longer, as a foreground service.'
        : 'Android may hold background work for hours and stop the app between passes.',
  HealthKind.standbyBucket =>
    ok == true ? '' : 'Opening the app now and then raises it; so does Samsung\'s Never sleeping list.',
  HealthKind.powerSave => ok == true ? '' : 'Background work waits until power saving is off.',
  HealthKind.backgroundRestricted => ok == true ? '' : 'Set battery use to Unrestricted in the app\'s settings.',
  HealthKind.samsungSleeping =>
    'Add Light View to Never sleeping apps (tap +), and turn off "Put unused apps to sleep". '
        'Samsung otherwise stops apps not opened for a few days.',
  HealthKind.storage => '',
  HealthKind.driveClient =>
    'Without a client ID, Drive goes through rclone\'s shared one, which Google throttles (downloads stall '
        'about a minute at a time) and rclone is retiring during 2026; with an ID but no secret, Google '
        'refuses to renew the sign-in. Create your own client (rclone.org/drive/#making-your-own-client-id), '
        'add its client_id and client_secret to the Drive remote, run rclone config reconnect, and import '
        'the config here. Remotes:',
};

/// The user's choices about work while the app is closed: previews only on the
/// charger, and running as a foreground service when the app is battery-exempt.
class BackgroundSettings extends StatelessWidget {
  const BackgroundSettings({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      const SettingGroupTitle(title: 'With the app closed'),
      SwitchListTile(
        title: const Text('Download previews only while charging'),
        subtitle: const Text('Charging also lifts Android\'s limits on background work'),
        value: status.mastersWhileChargingOnly,
        onChanged: api.setMastersWhileChargingOnly,
      ),
      SwitchListTile(
        title: const Text('Keep working with the app closed'),
        subtitle: const Text(
          'Shows a notification while downloading. Works when battery optimisation is off for Light View.',
        ),
        value: status.workInForeground,
        onChanged: api.setWorkInForeground,
      ),
    ],
  );
}

/// The page's answer at a glance, as the Sync page opens: an icon and a sentence, and
/// when background work last ran.
class _StatusHeader extends StatelessWidget {
  const _StatusHeader({required this.ok, required this.title, required this.line});

  final bool ok;
  final String title;
  final String line;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 4),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(
            ok ? Icons.check_circle_outline_rounded : Icons.warning_amber_rounded,
            size: 36,
            color: ok ? colors.primary : colors.error,
          ),
          const SizedBox(height: 12),
          Text(title, style: theme.textTheme.titleLarge),
          const SizedBox(height: 6),
          Text(line, style: theme.textTheme.bodyMedium?.copyWith(color: colors.onSurfaceVariant)),
        ],
      ),
    );
  }
}
