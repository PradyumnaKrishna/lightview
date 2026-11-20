// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/repair.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import '../repair/repair_sheet.dart';
import 'settings_text.dart';

/// Settings › Storage: what Light View keeps on the phone, the original cache, and
/// Free space.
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
    return PageScaffold(
      title: 'Storage',
      body: AsyncBody(
        values: [settings, storage],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(storageProvider),
        builder: (context) {
          final use = storage.requireValue;
          final cacheBytes = settings.requireValue.originalCacheBytes;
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
              // The ring's key: each part with its colour, what it holds and its size.
              for (final (i, part) in StoragePart.values.indexed)
                ListTile(
                  contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
                  leading: _Dot(color: _color(context, i)),
                  minLeadingWidth: Space.m,
                  title: Text(_part(part)),
                  subtitle: Text(_partDetail(part), style: context.textStyles.muted),
                  trailing: Text(formatBytes(use[part] ?? 0), style: Theme.of(context).textTheme.bodyLarge),
                ),
              ListRow(
                title: 'Cache size',
                subtitle: 'The oldest originals go first',
                trailing: DropdownButton<int>(
                  value: cacheBytes,
                  underline: const SizedBox.shrink(),
                  items: [
                    for (final bytes in {
                      0,
                      AppSettings.gb,
                      2 * AppSettings.gb,
                      5 * AppSettings.gb,
                      cacheBytes,
                    }.toList()..sort())
                      DropdownMenuItem(value: bytes, child: Text(bytes == 0 ? 'Off' : gbText(bytes))),
                  ],
                  onChanged: (bytes) => settingsClient.updateSettings(SetOriginalCache(bytes!)),
                ),
              ),
              ListRow(
                title: 'Clear original cache',
                subtitle: 'Viewing an original again downloads it again',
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
  StoragePart.other => 'Other',
};

String _partDetail(StoragePart p) => switch (p) {
  StoragePart.previews => 'Downloaded once, shown full screen',
  StoragePart.thumbnails => 'Made on the phone from previews',
  StoragePart.details => 'Dates, places and cameras, kept so nothing downloads again',
  StoragePart.catalog => 'The library\'s index; rebuilt from the rest',
  StoragePart.originalCache => 'Originals kept after viewing',
  StoragePart.other => 'Albums, favorites and settings: yours alone, so back them up',
};
