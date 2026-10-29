// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'settings_page.dart';

/// Settings › Downloads: when and how much the engine downloads in the background.
/// Opening a photo is never limited by these, except mobile data set to Never.
class DownloadSettings extends StatefulWidget {
  const DownloadSettings({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  static const limitChoicesGb = [10, 25, 50];

  @override
  State<DownloadSettings> createState() => _DownloadSettingsState();
}

class _DownloadSettingsState extends State<DownloadSettings> {
  Future<void> _setLimit(int gb) async {
    if (await widget.api.setDailyBudget(gb * 1000000000) == SetBudgetOutcome.invalidBudget && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Choose a limit above zero.')));
    }
  }

  Future<void> _askCustomLimit() async {
    final controller = TextEditingController(text: '${widget.status.dailyBudgetBytes ~/ 1000000000}');
    final gb = await showDialog<int>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Daily download limit'),
        content: TextField(
          controller: controller,
          autofocus: true,
          keyboardType: TextInputType.number,
          decoration: const InputDecoration(suffixText: 'GB'),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context), child: const Text('Cancel')),
          FilledButton(
            onPressed: () => Navigator.pop(context, int.tryParse(controller.text)),
            child: const Text('Set'),
          ),
        ],
      ),
    );
    controller.dispose();
    if (gb != null) await _setLimit(gb);
  }

  Future<void> _pause(_Pause choice) {
    final now = DateTime.now();
    return switch (choice) {
      _Pause.hour => widget.api.pauseDownloadsUntil(now.add(const Duration(hours: 1)).millisecondsSinceEpoch),
      _Pause.tomorrow => widget.api.pauseDownloadsUntil(
        DateTime(now.year, now.month, now.day + 1).millisecondsSinceEpoch,
      ),
      _Pause.untilResumed => widget.api.setDownloadsPaused(true),
    };
  }

  @override
  Widget build(BuildContext context) {
    final status = widget.status;
    final limitGb = status.dailyBudgetBytes ~/ 1000000000;
    final limits = {...DownloadSettings.limitChoicesGb, limitGb}.toList()..sort();
    final next = status.nextDailyRunAtMillis;
    final until = status.pausedUntilMillis;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const SettingGroupTitle(icon: Icons.speed_outlined, title: 'Limits'),
        if (status.downloadsPaused)
          ListTile(
            title: Text(until == null ? 'Paused until you resume' : 'Paused until ${formatMoment(context, until)}'),
            subtitle: const Text('Opening a photo still downloads it'),
            trailing: FilledButton.tonal(
              onPressed: () => widget.api.setDownloadsPaused(false),
              child: const Text('Resume'),
            ),
          )
        else
          ListTile(
            title: const Text('Pause downloads'),
            subtitle: const Text('Opening a photo still downloads it'),
            trailing: PopupMenuButton<_Pause>(
              tooltip: 'Pause',
              onSelected: _pause,
              itemBuilder: (context) => [for (final p in _Pause.values) PopupMenuItem(value: p, child: Text(p.label))],
              child: const Padding(padding: EdgeInsets.all(8), child: Text('Pause…')),
            ),
          ),
        ListTile(
          title: const Text('Daily download limit'),
          subtitle: Text(
            'Today: ${formatBytes(status.downloadedTodayBytes)} of ${formatBytes(status.dailyBudgetBytes)}',
          ),
          trailing: DropdownButton<int>(
            value: limitGb,
            items: [
              for (final gb in limits) DropdownMenuItem(value: gb, child: Text('$gb GB')),
              const DropdownMenuItem(value: -1, child: Text('Custom…')),
            ],
            onChanged: (gb) => switch (gb) {
              null => null,
              -1 => _askCustomLimit(),
              final gb => _setLimit(gb),
            },
          ),
        ),
        const SettingGroupTitle(icon: Icons.cell_tower, title: 'Network'),
        ListTile(
          title: const Text('Mobile data'),
          subtitle: Text(_mobileDataHelp(status.mobileData)),
          trailing: DropdownButton<MobileDataChoice>(
            value: status.mobileData,
            items: [
              for (final c in MobileDataChoice.values) DropdownMenuItem(value: c, child: Text(_mobileDataLabel(c))),
            ],
            onChanged: (c) => c == null ? null : widget.api.setMobileData(c),
          ),
        ),
        const SettingGroupTitle(icon: Icons.charging_station_rounded, title: 'In the background'),
        SwitchListTile(
          title: const Text('Download previews only while charging'),
          subtitle: const Text('Charging also lifts Android\'s limits on background work'),
          value: status.mastersWhileChargingOnly,
          onChanged: widget.api.setMastersWhileChargingOnly,
        ),
        SwitchListTile(
          title: const Text('Keep working with the app closed'),
          subtitle: const Text(
            'Shows a notification while downloading. Works when battery optimisation is off for Light View.',
          ),
          value: status.workInForeground,
          onChanged: widget.api.setWorkInForeground,
        ),
        ListTile(
          title: const Text('Next check for new photos'),
          subtitle: Text(
            next == null ? 'Not scheduled yet' : 'After ${formatMoment(context, next)}, when conditions allow',
          ),
        ),
      ],
    );
  }
}

/// Settings › Previews: which items get a preview without being opened, with what
/// each choice costs, and a button to download them now.
class PreviewSettings extends StatefulWidget {
  const PreviewSettings({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  @override
  State<PreviewSettings> createState() => _PreviewSettingsState();
}

class _PreviewSettingsState extends State<PreviewSettings> {
  Map<PreviewScopeChoice, PreviewEstimateMessage>? _estimates;
  int? _estimatedAtPending;

  int get _pendingMasters => widget.status.folders.fold(0, (sum, f) => sum + f.pendingMasters);

  @override
  void initState() {
    super.initState();
    _loadEstimates();
  }

  @override
  void didUpdateWidget(PreviewSettings old) {
    super.didUpdateWidget(old);
    // Estimates shrink as previews arrive; reload when the count moved.
    if (_pendingMasters != _estimatedAtPending) _loadEstimates();
  }

  Future<void> _loadEstimates() async {
    _estimatedAtPending = _pendingMasters;
    final estimates = await widget.api.previewEstimates();
    if (mounted) setState(() => _estimates = {for (final e in estimates) e.scope: e});
  }

  @override
  Widget build(BuildContext context) {
    final status = widget.status;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const SettingGroupTitle(
          icon: Icons.photo_size_select_large,
          title: 'Previews on this phone',
          subtitle: 'A preview makes the grid sharp and the viewer instant, offline too. Making one downloads the photo once.',
        ),
        RadioGroup<PreviewScopeChoice>(
          groupValue: status.previewScope,
          onChanged: (scope) => scope == null ? null : widget.api.setPreviewScope(scope),
          child: Column(
            children: [
              for (final scope in PreviewScopeChoice.values)
                RadioListTile<PreviewScopeChoice>(
                  value: scope,
                  title: Text(_scopeLabel(scope)),
                  subtitle: Text(_estimateLine(scope, _estimates?[scope], status.dailyBudgetBytes)),
                ),
            ],
          ),
        ),
        if (_pendingMasters > 0)
          Padding(
            padding: const EdgeInsets.all(16),
            child: FilledButton.tonalIcon(
              onPressed: widget.api.downloadPreviewsNow,
              icon: const Icon(Icons.download_outlined),
              label: Text('Download $_pendingMasters previews now'),
            ),
          ),
      ],
    );
  }
}

/// Settings › Storage: what the app takes on the phone, and the original cache.
class StorageSettings extends StatefulWidget {
  const StorageSettings({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  @override
  State<StorageSettings> createState() => _StorageSettingsState();
}

class _StorageSettingsState extends State<StorageSettings> {
  StorageMessage? _storage;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final storage = await widget.api.storage();
    if (mounted) setState(() => _storage = storage);
  }

  Future<void> _clearOriginals() async {
    final messenger = ScaffoldMessenger.of(context);
    final freed = await widget.api.clearOriginalCache();
    messenger.showSnackBar(SnackBar(content: Text('Cleared ${formatBytes(freed)}')));
    await _load();
  }

  @override
  Widget build(BuildContext context) {
    final storage = _storage;
    final status = widget.status;
    String size(int? bytes) => bytes == null ? '…' : formatBytes(bytes);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const SettingGroupTitle(icon: Icons.sd_storage_outlined, title: 'On this phone'),
        ListTile(
          title: const Text('Previews'),
          subtitle: const Text('Kept: removing them would cost their downloads again'),
          trailing: Text(size(storage?.previewBytes)),
        ),
        ListTile(
          title: const Text('Library data'),
          subtitle: const Text('Catalog, photo details and thumbnails'),
          trailing: Text(size(storage?.keptDataBytes)),
        ),
        ListTile(
          title: const Text('Original cache'),
          subtitle: const Text('Originals you viewed or zoomed into'),
          trailing: Text(size(storage?.originalCacheBytes)),
        ),
        const SettingGroupTitle(icon: Icons.cleaning_services_outlined, title: 'Original cache'),
        ListTile(
          title: const Text('Size'),
          subtitle: const Text('The oldest originals go first'),
          trailing: DropdownButton<int>(
            value: status.originalCacheBytes,
            items: [
              for (final gb in {0, 1, 2, 5, status.originalCacheBytes ~/ 1000000000}.toList()..sort())
                DropdownMenuItem(value: gb * 1000000000, child: Text(gb == 0 ? 'Off' : '$gb GB')),
            ],
            onChanged: (bytes) => bytes == null ? null : widget.api.setOriginalCacheBytes(bytes),
          ),
        ),
        ListTile(
          title: const Text('Clear original cache'),
          subtitle: const Text('Viewing an original again downloads it again'),
          onTap: _clearOriginals,
        ),
      ],
    );
  }
}

enum _Pause {
  hour('For 1 hour'),
  tomorrow('Until tomorrow'),
  untilResumed('Until I resume');

  const _Pause(this.label);

  final String label;
}

String _mobileDataLabel(MobileDataChoice c) => switch (c) {
  MobileDataChoice.never => 'Never',
  MobileDataChoice.openedOnly => 'Items I open',
  MobileDataChoice.everything => 'Everything',
};

String _mobileDataHelp(MobileDataChoice c) => switch (c) {
  MobileDataChoice.never => 'Nothing downloads without Wi-Fi, not even opening a photo',
  MobileDataChoice.openedOnly => 'Opening a photo works anywhere; the rest waits for Wi-Fi',
  MobileDataChoice.everything => 'Background downloads use mobile data too, within the daily limit',
};

String _scopeLabel(PreviewScopeChoice scope) => switch (scope) {
  PreviewScopeChoice.all => 'All photos',
  PreviewScopeChoice.lastYear => 'Last 12 months',
  PreviewScopeChoice.opened => 'Only ones I open',
};

/// "312 to download · about 1.4 GB once, 5 days at your limit · 31 MB on this phone".
String _estimateLine(PreviewScopeChoice scope, PreviewEstimateMessage? e, int dailyLimitBytes) {
  if (scope == PreviewScopeChoice.opened) return 'Downloads only what you open; older tiles stay blurry until then';
  if (e == null) return '…';
  if (e.items == 0) return 'All downloaded';
  final days = (e.downloadBytes / dailyLimitBytes).ceil();
  return '${e.items} to download · about ${formatBytes(e.downloadBytes)} once, '
      '${days <= 1 ? 'within a day' : '$days days'} at your limit · ${formatBytes(e.storageBytes)} on this phone';
}
