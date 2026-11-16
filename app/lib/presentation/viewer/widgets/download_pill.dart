// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/export.dart';
import '../../../providers/engine_providers.dart';
import '../../../ui/components/spinner.dart';
import 'download_bar.dart';
import 'viewer_pill.dart';

class DownloadPill extends ConsumerWidget {
  const DownloadPill({super.key, required this.itemId, required this.label, this.onTap});

  final String itemId;
  final String Function(ReadProgress? progress) label;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final progress = ref.watch(readProgressProvider(itemId));
    return ViewerPill(
      icon: Spinner(value: progress?.fraction),
      label: label(progress),
      onTap: onTap,
    );
  }
}
