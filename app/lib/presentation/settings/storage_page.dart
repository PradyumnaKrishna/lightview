// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../l10n/l10n.dart';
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
import '../repair/repair_sheet.dart';
import 'settings_text.dart';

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
    final l10n = context.l10n;
    return PageScaffold(
      title: l10n.settingsStorage,
      body: AsyncBody(
        values: [settings, storage, estimates],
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
                    await showRepairSheet(context, target: const LibraryTarget(), title: l10n.settingsStorageFreeSpace);
                    container.invalidate(storageProvider);
                  },
                  label: l10n.settingsStorageFreeSpace,
                ),
              ),
              const SizedBox(height: Space.s),
              for (final (i, part) in StoragePart.values.indexed)
                if (!_smart.contains(part) || (use[StoragePart.models] ?? 0) > 0)
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
                    leading: _Dot(color: _color(context, i)),
                    minLeadingWidth: Space.m,
                    title: Text(l10n.settingsStoragePart(part.name)),
                    trailing: Text(formatBytes(l10n, use[part] ?? 0), style: Theme.of(context).textTheme.bodyLarge),
                  ),
              GroupTitle(l10n.settingsStoragePreviewsTitle, subtitle: l10n.settingsStoragePreviewsSubtitle),
              ListRow(
                title: l10n.settingsStorageKeepPreviews,
                subtitle: l10n.settingsStorageScope(s.previewScope.name),
                onTap: () => _choosePreviews(context, ref, estimates.requireValue, s.previewScope),
              ),
              if (pending case final p? when p.toDownload > 0) _DownloadNow(pending: p),
              GroupTitle(l10n.settingsStorageOriginals),
              ListRow(
                title: l10n.settingsStorageCacheSize,
                subtitle: cacheBytes == 0 ? l10n.settingsOff : gbText(l10n, cacheBytes),
                onTap: () async {
                  final picked = await chooseOne<int>(
                    context,
                    title: l10n.settingsStorageOriginalCache,
                    options: {0, AppSettings.gb, 2 * AppSettings.gb, 5 * AppSettings.gb, cacheBytes}.toList()..sort(),
                    current: cacheBytes,
                    label: (bytes) => bytes == 0 ? l10n.settingsOff : gbText(l10n, bytes),
                  );
                  if (picked != null) await settingsClient.updateSettings(SetOriginalCache(picked));
                },
              ),
              ListRow(
                title: l10n.settingsStorageClearCache,
                onTap: () async {
                  final freed = await device.clearOriginalCache();
                  container.invalidate(storageProvider);
                  if (context.mounted) showToast(context, l10n.settingsStorageCleared(formatBytes(l10n, freed)));
                },
              ),
            ],
          );
        },
      ),
    );
  }

  Future<void> _choosePreviews(
    BuildContext context,
    WidgetRef ref,
    List<PreviewEstimate> estimates,
    PreviewScope current,
  ) async {
    final l10n = context.l10n;
    final picked = await chooseOne<PreviewEstimate>(
      context,
      title: l10n.settingsStorageKeepPreviews,
      options: estimates,
      current: estimates.where((e) => e.scope == current).firstOrNull,
      label: (e) => l10n.settingsStorageScope(e.scope.name),
      detail: (e) => e.toDownload == 0
          ? l10n.settingsStorageOnPhone(formatBytes(l10n, e.onPhoneBytes))
          : l10n.settingsStorageToDownload(e.toDownload, formatBytes(l10n, e.onPhoneBytes)),
    );
    if (picked == null || picked.scope == current) return;
    await ref.read(settingsClientProvider).updateSettings(SetPreviewScope(picked.scope));
    ref.invalidate(previewEstimatesProvider);
  }
}

/// Downloads [pending]'s previews now, ignoring the charging rule but keeping the daily limit.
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
    title: context.l10n.settingsStorageDownloadNow(widget.pending.toDownload),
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
      if (outcome is Failed && mounted) showToast(context, context.l10n.commonNotNow, kind: ToastKind.error);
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

class _Ring extends StatelessWidget {
  const _Ring({required this.use});

  final StorageUse use;

  @override
  Widget build(BuildContext context) {
    final total = use.values.fold(0, (a, b) => a + b);
    final text = Theme.of(context).textTheme;
    final l10n = context.l10n;
    return Semantics(
      label: l10n.settingsStorageUsedLabel(formatBytes(l10n, total)),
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
                Text(formatBytes(l10n, total), style: context.textStyles.figure),
                Text(l10n.settingsStorageUsedBy, style: text.labelMedium?.copyWith(color: context.palette.muted)),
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

const _smart = {StoragePart.models, StoragePart.analysis};
