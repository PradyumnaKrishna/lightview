// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/media_item.dart';
import '../../providers/viewer_providers.dart';

/// Cleared when the viewer moves to another page, so coming back shows the still again.
final motionPlayingProvider = NotifierProvider.autoDispose<MotionPlaying, String?>(MotionPlaying.new);

class MotionPlaying extends Notifier<String?> {
  @override
  String? build() => null;

  void play(String id) => state = id;

  void stop() => state = null;
}

/// Kept by the viewer rather than its pages, so a page swiped away and back still shows the original.
final originalAskedProvider = NotifierProvider.autoDispose<OriginalAsked, Set<String>>(OriginalAsked.new);

class OriginalAsked extends Notifier<Set<String>> {
  @override
  Set<String> build() => const {};

  void ask(String id) => state = {...state, id};
}

final singleItemProvider = FutureProvider.autoDispose.family<MediaItem?, String>(
  (ref, id) async => (await ref.watch(viewerItemProvider(id).future)).details?.toMediaItem(id),
);
