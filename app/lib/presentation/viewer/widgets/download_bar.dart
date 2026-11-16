// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/export.dart';
import '../../../providers/engine_providers.dart';
import '../../../ui/components/progress_line.dart';
import '../../../ui/format.dart';

/// Only built while a download is under way, so the engine pushes no activity the rest of the time.
class DownloadBar extends ConsumerWidget {
  const DownloadBar({super.key, required this.itemId});

  final String itemId;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final progress = ref.watch(readProgressProvider(itemId));
    if (progress == null) return const SizedBox(height: ProgressLine.thinHeight);
    return Semantics(
      label: 'Downloading ${_bytes(progress)}',
      child: ProgressLine(thin: true, value: progress.fraction),
    );
  }
}

extension ReadProgressFraction on ReadProgress {
  double? get fraction => switch (total) {
    final total? when total > 0 => (bytes / total).clamp(0.0, 1.0),
    _ => null,
  };
}

String _bytes(ReadProgress p) =>
    p.total == null ? formatBytes(p.bytes) : '${formatBytes(p.bytes)} of ${formatBytes(p.total!)}';
