// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:share_plus/share_plus.dart';

import '../engine/engine_api.g.dart';
import 'toast.dart';

/// Shares [items] through the system's share sheet: their previews at once, or their
/// whole originals after downloading them, as the user picks each time. Videos
/// have no preview to share, so a choice that holds any shares originals.
/// [preparingOriginals] is told while originals download, to show progress.
Future<void> shareItems(
  BuildContext context,
  EngineHostApi api,
  List<ItemMessage> items, {
  ValueChanged<bool>? preparingOriginals,
}) async {
  if (items.isEmpty) return;
  final original = items.any((item) => item.isVideo) ? true : await _askOriginal(context, items.length);
  if (original == null || !context.mounted) return;
  final params = original
      ? await _originals(context, api, items, preparingOriginals)
      : await _previews(context, api, items);
  if (params != null) await SharePlus.instance.share(params);
}

Future<bool?> _askOriginal(BuildContext context, int count) => showModalBottomSheet<bool>(
  context: context,
  showDragHandle: true,
  builder: (context) => SafeArea(
    child: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        ListTile(
          leading: const Icon(Icons.image_outlined),
          title: Text(count == 1 ? 'Share preview' : 'Share previews'),
          subtitle: const Text('The copies on this phone, up to 1440 px. Shares at once.'),
          onTap: () => Navigator.of(context).pop(false),
        ),
        ListTile(
          leading: const Icon(Icons.hd_outlined),
          title: Text(count == 1 ? 'Share original' : 'Share originals'),
          subtitle: const Text('The whole files, downloaded first.'),
          onTap: () => Navigator.of(context).pop(true),
        ),
      ],
    ),
  ),
);

/// The masters already on the phone, each under its photo's own name (masters are
/// WebP). Nothing is downloaded: items without a preview yet are left out, and the
/// user is told how many.
Future<ShareParams?> _previews(BuildContext context, EngineHostApi api, List<ItemMessage> items) async {
  final paths = await api.keptPreviews([for (final item in items) item.id]);
  final files = <XFile>[];
  final names = <String>[];
  for (final (i, item) in items.indexed) {
    final path = paths[i];
    if (path == null) continue;
    final dot = item.name.lastIndexOf('.');
    files.add(XFile(path, mimeType: 'image/webp'));
    names.add('${dot > 0 ? item.name.substring(0, dot) : item.name}.webp');
  }
  if (!context.mounted) return null;
  final missing = items.length - files.length;
  if (files.isEmpty) {
    showToast(context, 'The preview is not on this phone yet.', type: ToastType.error);
    return null;
  }
  if (missing > 0) showToast(context, '$missing without a preview yet were left out.');
  return ShareParams(files: files, fileNameOverrides: names);
}

/// The originals, downloaded into the share folder under their own names. Ones that
/// cannot be read now are left out, and the user is told why.
Future<ShareParams?> _originals(
  BuildContext context,
  EngineHostApi api,
  List<ItemMessage> items,
  ValueChanged<bool>? preparing,
) async {
  preparing?.call(true);
  if (items.length > 1) showToast(context, 'Downloading ${items.length} originals…');
  final results = await api.shareOriginals([for (final item in items) item.id]);
  preparing?.call(false);
  if (!context.mounted) return null;
  final files = [
    for (final result in results)
      if (result.outcome == SaveOutcome.saved) XFile(result.where!),
  ];
  final failed = results.where((r) => r.outcome != SaveOutcome.saved).toList();
  if (failed.isNotEmpty) {
    final first = failed.first;
    final why = first.outcome == SaveOutcome.unavailable
        ? 'cannot be read right now (${first.reason})'
        : 'could not be prepared: ${first.reason}';
    showToast(
      context,
      files.isEmpty ? 'The original $why.' : '${failed.length} left out: $why.',
      type: ToastType.error,
    );
  }
  return files.isEmpty ? null : ShareParams(files: files);
}
