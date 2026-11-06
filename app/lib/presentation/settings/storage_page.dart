// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/repair.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import '../repair/repair_sheet.dart';
import 'settings_strings.dart';

/// Settings › Storage: what Light View keeps on the phone, the original cache, and
/// Free space.
class StoragePage extends ConsumerWidget {
  const StoragePage({super.key});

  static const cacheSizes = [0, AppSettings.gb, 2 * AppSettings.gb, 5 * AppSettings.gb];

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final device = ref.read(deviceClientProvider);
    final settingsClient = ref.read(settingsClientProvider);
    // Kept for after awaits, when this page may be gone.
    final container = ProviderScope.containerOf(context);
    final settings = ref.watch(settingsProvider);
    final storage = ref.watch(storageProvider);
    return PageScaffold(
      title: SettingsStrings.storage,
      body: AsyncBody(
        values: [settings, storage],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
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
                child: FilledButton.tonalIcon(
                  icon: const Icon(Icons.cleaning_services_outlined),
                  label: const Text(SettingsStrings.freeSpace),
                  onPressed: () async {
                    await showRepairSheet(context, target: const LibraryTarget(), title: SettingsStrings.freeSpace);
                    container.invalidate(storageProvider);
                  },
                ),
              ),
              const SizedBox(height: Space.s),
              // The ring's key: each part with its colour, what it holds and its size.
              for (final (i, part) in StoragePart.values.indexed)
                ListTile(
                  contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
                  leading: _Dot(color: _color(context, i)),
                  minLeadingWidth: Space.m,
                  title: Text(SettingsStrings.part(part)),
                  subtitle: Text(SettingsStrings.partDetail(part), style: TextStyle(color: context.palette.muted)),
                  trailing: Text(formatBytes(use[part] ?? 0), style: Theme.of(context).textTheme.bodyLarge),
                ),
              const GroupTitle(SettingsStrings.originalCache, subtitle: SettingsStrings.originalCacheDetail),
              ListRow(
                title: SettingsStrings.cacheSize,
                subtitle: SettingsStrings.cacheSizeDetail,
                trailing: DropdownButton<int>(
                  value: cacheBytes,
                  underline: const SizedBox.shrink(),
                  items: [
                    for (final bytes in {...cacheSizes, cacheBytes}.toList()..sort())
                      DropdownMenuItem(
                        value: bytes,
                        child: Text(bytes == 0 ? SettingsStrings.off : SettingsStrings.gb(bytes)),
                      ),
                  ],
                  onChanged: (bytes) => settingsClient.updateSettings(SetOriginalCache(bytes!)),
                ),
              ),
              ListRow(
                title: SettingsStrings.clearCache,
                subtitle: SettingsStrings.clearCacheDetail,
                onTap: () async {
                  final freed = await device.clearOriginalCache();
                  container.invalidate(storageProvider);
                  if (context.mounted) showToast(context, SettingsStrings.cleared(freed));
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

  static const size = 176.0;

  @override
  Widget build(BuildContext context) {
    final total = use.values.fold(0, (a, b) => a + b);
    final text = Theme.of(context).textTheme;
    return Semantics(
      label: SettingsStrings.usedBy(total),
      excludeSemantics: true,
      child: SizedBox.square(
        dimension: size,
        child: TweenAnimationBuilder<double>(
          tween: Tween(begin: 0, end: 1),
          duration: Motion.slow * 2,
          curve: Curves.easeOutCubic,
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
                Text(formatBytes(total), style: text.headlineSmall?.copyWith(fontWeight: FontWeight.w600)),
                Text(SettingsStrings.usedByLabel, style: text.labelMedium?.copyWith(color: context.palette.muted)),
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

  static const width = 18.0;

  /// Segments touch with flat ends: round caps overlap their neighbours and leave uneven gaps.
  @override
  void paint(Canvas canvas, Size size) {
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
