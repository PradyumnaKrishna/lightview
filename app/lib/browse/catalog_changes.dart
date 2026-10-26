// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../engine/engine_api.g.dart';

/// Emits whenever indexing has changed what browsing pages show: files added,
/// removed or moved, metadata read, or thumbnails made. Bursts of status updates during an index
/// pass are coalesced so pages reload at most once per [quietPeriod].
Stream<void> catalogChanges(Stream<StatusMessage> status, {Duration quietPeriod = const Duration(seconds: 2)}) {
  String? last;
  Timer? pending;
  late StreamController<void> controller;
  StreamSubscription<StatusMessage>? subscription;
  controller = StreamController<void>(
    onListen: () {
      subscription = status.listen((message) {
        final signature = message.folders
            .map(
              (f) =>
                  '${f.id}:${f.presentFiles}:${f.pendingMetadata}:${f.pendingThumbnails}:${f.pendingMasters}'
                  ':${f.lastScan?.startedAtMillis}',
            )
            .join(',');
        if (signature == last) return;
        final first = last == null;
        last = signature;
        if (first) return; // pages load once on their own when first shown
        pending?.cancel();
        pending = Timer(quietPeriod, () => controller.add(null));
      });
    },
    onCancel: () async {
      pending?.cancel();
      await subscription?.cancel();
    },
  );
  return controller.stream;
}
