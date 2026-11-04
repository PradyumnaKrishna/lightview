// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/library_day.dart';
import '../../domain/models/media_item.dart';

/// Everything the UI asks of the engine. The real implementation speaks the Pigeon
/// contract; [FakeEngine] serves generated data until then, and in tests.
///
/// It grows one screen at a time, with only what a built screen needs, in the shape of
/// contract v2: queries, commands with typed outcomes,
/// change streams, and tickets for cancellable reads.
abstract interface class EngineClient {
  /// Days that have items, newest first.
  Future<List<LibraryDay>> days();

  /// Items captured on days from [from] (included) to [until] (excluded), newest first.
  /// Days are wall-clock dates in UTC fields.
  Future<List<MediaItem>> itemsBetween(DateTime from, DateTime until);
}
