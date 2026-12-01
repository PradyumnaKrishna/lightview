// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/library_index.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../providers/viewer_providers.dart';

/// The item whose motion clip plays over its still, at most one; cleared when the viewer
/// moves to another page, so coming back shows the still again.
final motionPlayingProvider = NotifierProvider.autoDispose<MotionPlaying, String?>(MotionPlaying.new);

class MotionPlaying extends Notifier<String?> {
  @override
  String? build() => null;

  void play(String id) => state = id;

  void stop() => state = null;
}

/// Items whose original the user asked to see while the viewer is open. Kept by the
/// viewer rather than its pages, so a page swiped away and back still shows it.
final originalAskedProvider = NotifierProvider.autoDispose<OriginalAsked, Set<String>>(OriginalAsked.new);

class OriginalAsked extends Notifier<Set<String>> {
  @override
  Set<String> build() => const {};

  void ask(String id) => state = {...state, id};
}

final singleItemProvider = FutureProvider.autoDispose.family<MediaItem?, String>(
  (ref, id) async => (await ref.watch(viewerItemProvider(id).future)).details?.toMediaItem(id),
);

/// Item [number] of [index] in [scope], once its month has loaded; null until then.
MediaItem? viewerItemAt(WidgetRef ref, Scope scope, LibraryIndex index, int number) {
  final (day, at) = index.locate(number);
  final items = ref.watch(chunkProvider((scope, index.chunks[index.chunkOfDay[day]]))).value?[index.days[day].day];
  return items != null && at < items.length ? items[at] : null;
}
