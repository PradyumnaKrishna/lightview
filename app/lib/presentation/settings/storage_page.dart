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
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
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
          return ListView(
            children: [
              Padding(
                padding: const EdgeInsets.all(Space.xl),
                child: Center(child: _Ring(use: use)),
              ),
              ListRow(
                icon: Icons.cleaning_services_outlined,
                title: SettingsStrings.freeSpace,
                subtitle: SettingsStrings.freeSpaceDetail,
                onTap: () async {
                  await showRepairSheet(context, target: const LibraryTarget(), title: SettingsStrings.freeSpace);
                  container.invalidate(storageProvider);
                },
              ),
              const Divider(),
              for (final (i, part) in StoragePart.values.indexed)
                ListRow(
                  icon: Icons.circle,
                  iconColor: Palette.series[i],
                  title: SettingsStrings.part(part),
                  subtitle: SettingsStrings.partDetail(part),
                  trailing: Text(formatBytes(use[part] ?? 0)),
                ),
              const SectionHeader(SettingsStrings.originalCache),
              RadioGroup<int>(
                groupValue: settings.requireValue.originalCacheBytes,
                onChanged: (bytes) => settingsClient.updateSettings(SetOriginalCache(bytes!)),
                child: Column(
                  children: [
                    for (final bytes in cacheSizes)
                      RadioListTile(
                        value: bytes,
                        title: Text(bytes == 0 ? SettingsStrings.off : SettingsStrings.gb(bytes)),
                      ),
                  ],
                ),
              ),
              ListRow(
                icon: Icons.delete_outline,
                title: SettingsStrings.clearCache,
                subtitle: SettingsStrings.originalCacheDetail,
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

/// The parts as arcs of one ring, in [Palette.series] order, the total inside.
class _Ring extends StatelessWidget {
  const _Ring({required this.use});

  final StorageUse use;

  static const size = 180.0;

  @override
  Widget build(BuildContext context) {
    final total = use.values.fold(0, (a, b) => a + b);
    return Semantics(
      label: SettingsStrings.usedBy(total),
      excludeSemantics: true,
      child: SizedBox.square(
        dimension: size,
        child: CustomPaint(
          painter: _RingPainter([
            for (final part in StoragePart.values) (use[part] ?? 0) / max(total, 1),
          ], track: context.palette.divider),
          child: Center(
            child: Padding(
              padding: const EdgeInsets.all(Space.xxl),
              child: Text(
                SettingsStrings.usedBy(total),
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.titleMedium,
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _RingPainter extends CustomPainter {
  _RingPainter(this.fractions, {required this.track});

  final List<double> fractions;
  final Color track;

  static const width = 16.0;

  @override
  void paint(Canvas canvas, Size size) {
    final rect = (Offset.zero & size).deflate(width / 2);
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = width;
    canvas.drawArc(rect, 0, 2 * pi, false, paint..color = track);
    var start = -pi / 2;
    for (final (i, f) in fractions.indexed) {
      final sweep = f * 2 * pi;
      canvas.drawArc(rect, start, sweep, false, paint..color = Palette.series[i]);
      start += sweep;
    }
  }

  @override
  bool shouldRepaint(_RingPainter old) => !listEquals(old.fractions, fractions) || old.track != track;
}
