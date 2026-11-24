// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../ask_mobile_data.dart';
import '../common_text.dart';
import '../repair/repair_sheet.dart';
import 'settings_text.dart';

/// Settings › Storage: what Light View keeps on the phone, with Free
/// space; which photos keep a preview ahead of being opened (with what each choice costs,
/// as the engine reckons it) and downloading the missing ones now; and the original cache.
class StoragePage extends ConsumerWidget {
  const StoragePage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final device = ref.read(deviceClientProvider);
    final settingsClient = ref.read(settingsClientProvider);
    // Kept for after awaits, when this page may be gone.
    final container = ProviderScope.containerOf(context);
    final settings = ref.watch(settingsProvider);
    final storage = ref.watch(storageProvider);
    final estimates = ref.watch(previewEstimatesProvider);
    return PageScaffold(
      title: 'Storage',
      body: AsyncBody(
        values: [settings, storage, estimates],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref
          ..invalidate(storageProvider)
          ..invalidate(previewEstimatesProvider),
        builder: (context) {
          final use = storage.requireValue;
          final s = settings.requireValue;
          final cacheBytes = s.originalCacheBytes;
          final pending = estimates.requireValue.where((e) => e.scope == s.previewScope).firstOrNull;
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xxl),
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.m),
                child: Center(child: _Ring(use: use)),
              ),
              Center(
                child: AppButton(
                  emphasis: ButtonEmphasis.tonal,
                  onPressed: () async {
                    await showRepairSheet(context, target: const LibraryTarget(), title: 'Free space');
                    container.invalidate(storageProvider);
                  },
                  label: 'Free space',
                ),
              ),
              const SizedBox(height: Space.s),
              // The ring's key: each part with its colour and its size; smart features' parts
              // only while a feature's models are on the phone.
              for (final (i, part) in StoragePart.values.indexed)
                if (!_smart.contains(part) || (use[StoragePart.models] ?? 0) > 0)
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
                    leading: _Dot(color: _color(context, i)),
                    minLeadingWidth: Space.m,
                    title: Text(_part(part)),
                    trailing: Text(formatBytes(use[part] ?? 0), style: Theme.of(context).textTheme.bodyLarge),
                  ),
              const GroupTitle('Previews', subtitle: 'So photos open fast, without the original.'),
              ListRow(
                title: 'Keep previews for',
                subtitle: _scope(s.previewScope),
                onTap: () => _choosePreviews(context, ref, estimates.requireValue, s.previewScope),
              ),
              if (pending case final p? when p.toDownload > 0) _DownloadNow(pending: p),
              const GroupTitle('Originals'),
              ListRow(
                title: 'Cache size',
                subtitle: cacheBytes == 0 ? 'Off' : gbText(cacheBytes),
                onTap: () async {
                  final picked = await chooseOne<int>(
                    context,
                    title: 'Original cache',
                    options: {0, AppSettings.gb, 2 * AppSettings.gb, 5 * AppSettings.gb, cacheBytes}.toList()..sort(),
                    current: cacheBytes,
                    label: (bytes) => bytes == 0 ? 'Off' : gbText(bytes),
                  );
                  if (picked != null) await settingsClient.updateSettings(SetOriginalCache(picked));
                },
              ),
              ListRow(
                title: 'Clear original cache',
                onTap: () async {
                  final freed = await device.clearOriginalCache();
                  container.invalidate(storageProvider);
                  if (context.mounted) showToast(context, 'Cleared ${formatBytes(freed)}');
                },
              ),
            ],
          );
        },
      ),
    );
  }

  /// The preview scopes with what each would download and keep, the kept one marked.
  Future<void> _choosePreviews(
    BuildContext context,
    WidgetRef ref,
    List<PreviewEstimate> estimates,
    PreviewScope current,
  ) async {
    final picked = await chooseOne<PreviewEstimate>(
      context,
      title: 'Keep previews for',
      options: estimates,
      current: estimates.where((e) => e.scope == current).firstOrNull,
      label: (e) => _scope(e.scope),
      detail: (e) => e.toDownload == 0
          ? '${formatBytes(e.onPhoneBytes)} on this phone'
          : '${formatCount(e.toDownload)} to download · ${formatBytes(e.onPhoneBytes)} when done',
    );
    if (picked == null || picked.scope == current) return;
    await ref.read(settingsClientProvider).updateSettings(SetPreviewScope(picked.scope));
    ref.invalidate(previewEstimatesProvider);
  }
}

/// Download N previews now: downloads [pending]'s previews, ignoring the charging rule but
/// keeping the daily limit, after asking whether they may use mobile data. It takes no tap
/// from the first until the engine answered, then counts what is left afresh.
class _DownloadNow extends ConsumerStatefulWidget {
  const _DownloadNow({required this.pending});

  final PreviewEstimate pending;

  @override
  ConsumerState<_DownloadNow> createState() => _DownloadNowState();
}

class _DownloadNowState extends ConsumerState<_DownloadNow> {
  bool _starting = false;

  @override
  Widget build(BuildContext context) => ListRow(
    title: 'Download ${formatCount(widget.pending.toDownload)} previews now',
    onTap: _starting ? null : _start,
  );

  Future<void> _start() async {
    // Set before the question, so a second tap can't ask or start again.
    setState(() => _starting = true);
    try {
      final onMobileData = await askMobileData(context, ref, NowAction.downloadPreviews);
      if (onMobileData == null || !mounted) return;
      final outcome = await ref.read(deviceClientProvider).downloadPreviewsNow(onMobileData: onMobileData);
      ref.invalidate(previewEstimatesProvider);
      if (outcome is Failed && mounted) showToast(context, notNow, kind: ToastKind.error);
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }
}

Color _color(BuildContext context, int i) =>
    i == StoragePart.values.length - 1 ? context.palette.muted : Palette.series[i];

class _Dot extends StatelessWidget {
  const _Dot({required this.color});

  final Color color;

  @override
  Widget build(BuildContext context) => Container(
    width: Space.m,
    height: Space.m,
    decoration: BoxDecoration(color: color, shape: BoxShape.circle),
  );
}

/// The parts as arcs of one ring, drawn in clockwise from the top when the page
/// opens, with the total inside, as phones' and messengers' storage screens show it.
class _Ring extends StatelessWidget {
  const _Ring({required this.use});

  final StorageUse use;

  @override
  Widget build(BuildContext context) {
    final total = use.values.fold(0, (a, b) => a + b);
    final text = Theme.of(context).textTheme;
    return Semantics(
      label: '${formatBytes(total)} used by Light View',
      excludeSemantics: true,
      child: SizedBox.square(
        dimension: 176,
        child: TweenAnimationBuilder<double>(
          tween: Tween(begin: 0, end: 1),
          duration: Motion.slow * 2,
          curve: Motion.enter,
          builder: (context, sweep, child) => CustomPaint(
            painter: _RingPainter(
              [
                for (final (i, part) in StoragePart.values.indexed)
                  (fraction: (use[part] ?? 0) / max(total, 1), color: _color(context, i)),
              ],
              track: context.palette.divider,
              sweep: sweep,
            ),
            child: child,
          ),
          child: Center(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(formatBytes(total), style: context.textStyles.figure),
                Text('used by Light View', style: text.labelMedium?.copyWith(color: context.palette.muted)),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _RingPainter extends CustomPainter {
  _RingPainter(this.parts, {required this.track, required this.sweep});

  final List<({double fraction, Color color})> parts;
  final Color track;
  final double sweep;

  /// Segments touch with flat ends: round caps overlap their neighbours and leave uneven gaps.
  @override
  void paint(Canvas canvas, Size size) {
    const width = 18.0;
    final rect = (Offset.zero & size).deflate(width / 2);
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = width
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
  bool shouldRepaint(_RingPainter old) => old.sweep != sweep || !listEquals(old.parts, parts) || old.track != track;
}

String _part(StoragePart p) => switch (p) {
  StoragePart.previews => 'Previews',
  StoragePart.thumbnails => 'Thumbnails',
  StoragePart.details => 'Photo details',
  StoragePart.catalog => 'Catalog',
  StoragePart.originalCache => 'Original cache',
  StoragePart.models => 'Models',
  StoragePart.analysis => 'Analysis',
  StoragePart.other => 'Other',
};

String _scope(PreviewScope s) => switch (s) {
  PreviewScope.all => 'All photos',
  PreviewScope.lastYear => 'Last 12 months',
  PreviewScope.openedOnly => 'Only ones I open',
};

/// Smart features' parts, kept off the key while no feature's models are on the phone.
const _smart = {StoragePart.models, StoragePart.analysis};
