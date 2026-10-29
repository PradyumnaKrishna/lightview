// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';

/// Says when something holds background work back (battery optimisation, a rare
/// standby bucket, no run for a day and a half, ...), with Android's exemption prompt
/// at hand and a way to the [ReliabilityPage]. Hidden while every check passes.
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
    if (mounted) setState(() => _failing = reliability.checks.where((c) => c.ok == false).toList());
  }

  Future<void> _allow() async {
    await widget.api.allowBackgroundWork();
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
/// the app's process ended, so "Android never ran it" can be told from "it was stopped".
class ReliabilityPage extends StatefulWidget {
  const ReliabilityPage({super.key, required this.api});

  final EngineHostApi api;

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
    HealthKind.listing || HealthKind.details || HealthKind.lastRun when check.ok == false => TextButton(
      onPressed: widget.api.indexNow,
      child: const Text('Index now'),
    ),
    _ => null,
  };

  @override
  Widget build(BuildContext context) {
    final reliability = _reliability;
    final colors = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(title: const Text('Background reliability')),
      body: reliability == null
          ? const Center(child: CircularProgressIndicator())
          : ListView(
              padding: const EdgeInsets.only(bottom: 32),
              children: [
                for (final check in reliability.checks)
                  ListTile(
                    leading: switch (check.ok) {
                      true => Icon(Icons.check_circle_outline, color: colors.primary),
                      false => Icon(Icons.warning_amber, color: colors.error),
                      null => Icon(Icons.help_outline, color: colors.tertiary),
                    },
                    title: Text(healthTitle(check.kind, ok: check.ok)),
                    subtitle: Text(
                      [healthHelp(check.kind, ok: check.ok), check.detail].where((t) => t.isNotEmpty).join('\n'),
                    ),
                    trailing: _action(check),
                  ),
                const Divider(),
                ListTile(title: Text('Recent runs', style: Theme.of(context).textTheme.titleSmall)),
                if (reliability.runs.isEmpty) const ListTile(title: Text('No background run yet.')),
                for (final run in reliability.runs) _RunRow(run: run),
              ],
            ),
    );
  }
}

class _RunRow extends StatelessWidget {
  const _RunRow({required this.run});

  final RunMessage run;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final finished = run.finishedAtMillis;
    if (run.work == 'exit') {
      return ListTile(
        dense: true,
        leading: Icon(Icons.power_settings_new, color: colors.tertiary),
        title: Text('App process ended: ${run.trigger}'),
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
        }}',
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
  HealthKind.driveClient => 'Drive uses rclone\'s shared client ID',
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
    'Google throttles that shared ID, so downloads stall for about a minute at a time, and rclone '
        'is retiring it during 2026. Create your own client ID (rclone.org/drive/#making-your-own-client-id), '
        'add it to the Drive remote with rclone config, sign in again, and import the config here. Remotes:',
};
