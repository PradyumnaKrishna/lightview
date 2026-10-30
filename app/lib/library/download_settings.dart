// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'activity_page.dart';
import 'settings_page.dart';

/// Settings › Sync: whether the library is up to date with the cloud, pausing, how
/// much it downloads a day and over which networks. Opening a photo is never
/// limited by these, except mobile data set to Never.
class DownloadSettings extends StatefulWidget {
  const DownloadSettings({super.key, required this.api, required this.status, required this.statusStream});

  final EngineHostApi api;
  final StatusMessage status;

  /// For the Activity page, which follows the engine's status itself.
  final Stream<StatusMessage> statusStream;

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

  /// How long to pause, from a sheet of the choices.
  Future<void> _askPause() async {
    final choice = await showModalBottomSheet<_Pause>(
      context: context,
      showDragHandle: true,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final p in _Pause.values) ListTile(title: Text(p.label), onTap: () => Navigator.of(context).pop(p)),
          ],
        ),
      ),
    );
    if (choice != null) await _pause(choice);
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
    final until = status.pausedUntilMillis;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        LibraryCheck(api: widget.api, status: status, statusStream: widget.statusStream),
        const SettingGroupTitle(title: 'Limits'),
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
            title: const Text('Pause syncing'),
            subtitle: const Text('Opening a photo still downloads it'),
            onTap: _askPause,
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
        const SettingGroupTitle(title: 'Network'),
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
      ],
    );
  }
}

/// Whether the library is up to date with the cloud, laid out as a phone's software
/// update screen: the state in plain words, when it last checked and checks next,
/// and a button to check now ([EngineHostApi.indexNow]).
class LibraryCheck extends StatelessWidget {
  const LibraryCheck({super.key, required this.api, required this.status, required this.statusStream});

  /// For the Activity page, opened beside Check now.
  final Stream<StatusMessage> statusStream;

  final EngineHostApi api;
  final StatusMessage status;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final details = status.folders.fold(0, (sum, f) => sum + f.pendingMetadata);
    final listing = status.folders.any((f) => f.lastScan?.status == ScanState.running);
    final checked = status.folders
        .map((f) => f.lastScan?.finishedAtMillis)
        .whereType<int>()
        .fold<int?>(null, (latest, at) => latest == null || at > latest ? at : latest);
    final next = status.nextDailyRunAtMillis;
    final (icon, title) = switch (status) {
      StatusMessage(downloadsPaused: true) => (Icons.pause_circle_outline_rounded, 'Checking is paused'),
      _ when listing => (Icons.sync_rounded, 'Checking for new photos…'),
      _ when details > 0 => (Icons.downloading_rounded, 'Reading photo details · $details left'),
      _ => (Icons.cloud_done_outlined, 'Your library is up to date'),
    };
    final busy = status.indexing || listing;
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 16, 20, 4),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(icon, size: 36, color: colors.primary),
          const SizedBox(height: 12),
          Text(title, style: theme.textTheme.titleLarge),
          const SizedBox(height: 8),
          Text(
            [
              checked == null ? 'Not checked yet' : 'Last checked: ${formatMoment(context, checked)}',
              if (next != null) 'Next check: after ${formatMoment(context, next)}',
            ].join('\n'),
            style: theme.textTheme.bodyMedium?.copyWith(color: colors.onSurfaceVariant),
          ),
          const SizedBox(height: 16),
          Row(
            children: [
              FilledButton.tonal(
                onPressed: busy || status.folders.isEmpty ? null : api.indexNow,
                child: Text(busy ? 'Checking…' : 'Check now'),
              ),
              const SizedBox(width: 8),
              // What the engine is doing, file by file: spinning while it works.
              TextButton.icon(
                onPressed: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(
                    builder: (_) => ActivityPage(api: api, statusStream: statusStream),
                  ),
                ),
                icon: status.indexing || status.downloadingPreviews
                    ? const SizedBox.square(dimension: 16, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.timeline_rounded),
                label: const Text('Activity'),
              ),
            ],
          ),
        ],
      ),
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
          divider: false,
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
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (storage == null)
          const Padding(
            padding: EdgeInsets.all(24),
            child: Center(child: CircularProgressIndicator()),
          )
        else
          StorageUsage(storage: storage),
        ListTile(
          title: const Text('Cache size'),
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

/// What the app keeps on the phone, as phones' and messengers' storage screens show
/// it: a ring split by category around the total, then each category with its size
/// and what it holds.
class StorageUsage extends StatelessWidget {
  const StorageUsage({super.key, required this.storage});

  final StorageMessage storage;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final palette = Theme.of(context).brightness == Brightness.dark ? _darkSlots : _lightSlots;
    final parts = [
      (
        label: 'Previews',
        detail: 'Full-screen images, downloaded once and kept on this phone',
        bytes: storage.previewBytes,
        color: palette[0],
      ),
      (
        label: 'Thumbnails',
        detail: 'Made on the phone from previews',
        bytes: storage.thumbnailBytes,
        color: palette[1],
      ),
      (
        label: 'Photo details',
        detail: 'Downloaded once from the cloud: dates, places, camera',
        bytes: storage.detailBytes,
        color: palette[2],
      ),
      (
        label: 'Catalog',
        detail: 'The index of your library, rebuilt from photo details',
        bytes: storage.catalogBytes,
        color: palette[3],
      ),
      (
        label: 'Original cache',
        detail: 'Originals you viewed or zoomed into',
        bytes: storage.originalCacheBytes,
        color: palette[4],
      ),
      // Neutral, as "other" is on every storage screen: not one of the kinds above.
      (label: 'Other', detail: 'Your albums and choices, settings', bytes: storage.otherBytes, color: colors.outline),
    ];
    final total = parts.fold(0, (sum, part) => sum + part.bytes);
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 16, 20, 8),
      child: Column(
        children: [
          SizedBox.square(
            dimension: 168,
            child: TweenAnimationBuilder<double>(
              tween: Tween(begin: 0, end: 1),
              duration: const Duration(milliseconds: 700),
              curve: Curves.easeOutCubic,
              builder: (context, sweep, child) => CustomPaint(
                painter: _RingPainter(
                  [for (final part in parts) (fraction: total == 0 ? 0.0 : part.bytes / total, color: part.color)],
                  track: colors.surfaceContainerHighest,
                  sweep: sweep,
                ),
                child: child,
              ),
              child: Center(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(formatBytes(total), style: text.headlineSmall?.copyWith(fontWeight: FontWeight.w600)),
                    Text('used by Light View', style: text.labelMedium?.copyWith(color: colors.onSurfaceVariant)),
                  ],
                ),
              ),
            ),
          ),
          const SizedBox(height: 12),
          for (final part in parts)
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: Container(
                width: 12,
                height: 12,
                decoration: BoxDecoration(color: part.color, shape: BoxShape.circle),
              ),
              minLeadingWidth: 12,
              title: Text(part.label),
              subtitle: Text(part.detail),
              trailing: Text(formatBytes(part.bytes), style: text.bodyLarge),
            ),
        ],
      ),
    );
  }
}

/// The ring's colours in fixed order: the first five slots of a categorical palette
/// checked for colour-blind separation between neighbours, in light and dark steps.
const _lightSlots = [Color(0xFF2A78D6), Color(0xFFEB6834), Color(0xFF1BAF7A), Color(0xFFEDA100), Color(0xFFE87BA4)];
const _darkSlots = [Color(0xFF3987E5), Color(0xFFD95926), Color(0xFF199E70), Color(0xFFC98500), Color(0xFFD55181)];

/// A ring of [parts], each an arc as long as its fraction of the whole, drawn
/// clockwise from the top over a [track]; [sweep] (0 to 1) draws it in.
class _RingPainter extends CustomPainter {
  _RingPainter(this.parts, {required this.track, required this.sweep});

  final List<({double fraction, Color color})> parts;
  final Color track;
  final double sweep;

  static const _stroke = 18.0;

  /// Segments touch, with flat ends, as Signal's storage bar's do: round caps
  /// overlapped their neighbours and left uneven gaps.
  @override
  void paint(Canvas canvas, Size size) {
    final rect = (Offset.zero & size).deflate(_stroke / 2);
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = _stroke
      ..strokeCap = StrokeCap.butt;
    canvas.drawArc(rect, 0, 2 * pi, false, paint..color = track);
    var start = -pi / 2;
    for (final part in parts) {
      final length = part.fraction * 2 * pi * sweep;
      if (length > 0) canvas.drawArc(rect, start, length, false, paint..color = part.color);
      start += length;
    }
  }

  @override
  bool shouldRepaint(_RingPainter old) => old.sweep != sweep || old.parts != parts || old.track != track;
}
