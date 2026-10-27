// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../engine/engine_api.g.dart';

/// Emits whenever indexing has changed what browsing pages show (files added,
/// removed or moved, metadata read, thumbnails made) or the user changed marks or
/// albums. Indexing changes are batched so pages reload at most once per
/// [quietPeriod], and still reload during a long index pass; the user's own changes
/// reload at once.
Stream<void> catalogChanges(Stream<StatusMessage> status, {Duration quietPeriod = const Duration(seconds: 2)}) {
  String? last;
  int? lastChoices;
  Timer? pending;
  late StreamController<void> controller;
  StreamSubscription<StatusMessage>? subscription;
  controller = StreamController<void>(
    onListen: () {
      subscription = status.listen((message) {
        final choices = message.choicesGeneration;
        if (lastChoices != null && choices != lastChoices) {
          pending?.cancel();
          pending = null;
          controller.add(null);
        }
        lastChoices = choices;
        final signature = message.folders
            .map(
              (f) =>
                  '${f.id}:${f.presentFiles}:${f.pendingMetadata}:${f.pendingThumbnails}'
                  ':${f.lastScan?.startedAtMillis}',
            )
            .join(',');
        if (signature == last) return;
        final first = last == null;
        last = signature;
        if (first) return; // pages load once on their own when first shown
        // Throttle, not debounce: a steady stream of changes must not postpone the reload.
        pending ??= Timer(quietPeriod, () {
          pending = null;
          controller.add(null);
        });
      });
    },
    onCancel: () async {
      pending?.cancel();
      await subscription?.cancel();
    },
  );
  return controller.stream;
}
