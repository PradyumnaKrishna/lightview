// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/export.dart';
import '../../../providers/engine_providers.dart';
import '../../../ui/components/toast.dart';
import '../../../ui/format.dart';
import '../../../ui/tokens.dart';

/// A thin bar under the top bar while the engine downloads something the user opened
/// for [itemId] (its preview, its original, or a share); nothing otherwise. Only built
/// while one of those is under way, so the engine pushes no activity the rest of the
/// time.
class DownloadBar extends ConsumerWidget {
  const DownloadBar({super.key, required this.itemId});

  final String itemId;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final progress = ref.watch(readProgressProvider(itemId));
    if (progress == null) return const SizedBox(height: 3);
    return Semantics(
      label: 'Downloading ${_bytes(progress)}',
      child: LinearProgressIndicator(minHeight: 3, value: _fraction(progress)),
    );
  }
}

/// A small pill at the bottom of the photo, in the toast's look: the original's offer,
/// its download with a ring, or why it failed. Tappable when [onTap] is set.
class ViewerPill extends StatelessWidget {
  const ViewerPill({super.key, required this.icon, required this.label, this.onTap});

  final Widget icon;
  final String label;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) => ToastBox(icon: icon, onTap: onTap, child: Text(label));
}

/// [ViewerPill] while [itemId]'s original downloads: [label] from its progress, with a
/// ring that fills as the bytes arrive.
class DownloadPill extends ConsumerWidget {
  const DownloadPill({super.key, required this.itemId, required this.label, this.onTap});

  final String itemId;
  final String Function(ReadProgress? progress) label;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final progress = ref.watch(readProgressProvider(itemId));
    return ViewerPill(
      icon: SizedBox.square(
        dimension: IconSizes.small - 2,
        child: CircularProgressIndicator(strokeWidth: 2, value: progress == null ? null : _fraction(progress)),
      ),
      label: label(progress),
      onTap: onTap,
    );
  }
}

double? _fraction(ReadProgress p) => switch (p.total) {
  final total? when total > 0 => (p.bytes / total).clamp(0.0, 1.0),
  _ => null,
};

String _bytes(ReadProgress p) =>
    p.total == null ? formatBytes(p.bytes) : '${formatBytes(p.bytes)} of ${formatBytes(p.total!)}';
