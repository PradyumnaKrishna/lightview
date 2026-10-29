// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'background_work.dart';

/// Every choice about downloading: pause, the daily limit, mobile data, which items
/// get previews (with what each choice costs), and whether previews wait for charging.
class DownloadsCard extends StatefulWidget {
  const DownloadsCard({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  static const limitChoicesGb = [10, 25, 50];

  @override
  State<DownloadsCard> createState() => _DownloadsCardState();
}

class _DownloadsCardState extends State<DownloadsCard> {
  Map<PreviewScopeChoice, PreviewEstimateMessage>? _estimates;
  int? _estimatedAtPending;

  int get _pendingMasters => widget.status.folders.fold(0, (sum, f) => sum + f.pendingMasters);

  @override
  void initState() {
    super.initState();
    _loadEstimates();
  }

  @override
  void didUpdateWidget(DownloadsCard old) {
    super.didUpdateWidget(old);
    // Estimates shrink as previews arrive; reload when the count moved.
    if (_pendingMasters != _estimatedAtPending) _loadEstimates();
  }

  Future<void> _loadEstimates() async {
    _estimatedAtPending = _pendingMasters;
    final estimates = await widget.api.previewEstimates();
    if (mounted) setState(() => _estimates = {for (final e in estimates) e.scope: e});
  }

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
    final limits = {...DownloadsCard.limitChoicesGb, limitGb}.toList()..sort();
    final next = status.nextDailyRunAtMillis;
    return Card.outlined(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ListTile(
            title: const Text('Downloads'),
            subtitle: Text(
              next == null
                  ? 'Daily check not scheduled yet'
                  : 'Next daily check after ${formatMoment(context, next)}, when conditions allow',
            ),
          ),
          // While paused, the card at the top of the page says until when, with Resume.
          if (!status.downloadsPaused)
            ListTile(
              leading: const Icon(Icons.pause_outlined),
              title: const Text('Pause downloads'),
              subtitle: const Text('Opening a photo still downloads it'),
              trailing: PopupMenuButton<_Pause>(
                tooltip: 'Pause',
                onSelected: _pause,
                itemBuilder: (context) => [
                  for (final p in _Pause.values) PopupMenuItem(value: p, child: Text(p.label)),
                ],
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
          const Padding(padding: EdgeInsets.fromLTRB(16, 8, 16, 0), child: Text('Previews on this phone')),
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
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: OutlinedButton.icon(
                onPressed: widget.api.downloadPreviewsNow,
                icon: const Icon(Icons.download_outlined),
                label: Text('Download $_pendingMasters previews now'),
              ),
            ),
          SwitchListTile(
            title: const Text('Download previews only while charging'),
            subtitle: Text(
              '${formatBytes(status.keptMasterBytes)} of previews on this phone. '
              'Photos on screen and opened photos are always fetched.',
            ),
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
            title: const Text('Original cache'),
            subtitle: const Text('Originals you view or zoom into stay here; the oldest go first'),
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
            leading: const Icon(Icons.health_and_safety_outlined),
            title: const Text('Background reliability'),
            subtitle: const Text('What Android allows, and how recent runs went'),
            trailing: const Icon(Icons.chevron_right),
            onTap: () =>
                Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => ReliabilityPage(api: widget.api))),
          ),
        ],
      ),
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
