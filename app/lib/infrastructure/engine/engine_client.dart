// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/album.dart';
import '../../domain/models/folder_entry.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/selection_summary.dart';

/// Everything the UI asks of the engine. The real implementation speaks the Pigeon
/// contract; [FakeEngine] serves generated data until then, and in tests.
///
/// It grows one screen at a time, with only what a built screen needs, in the shape of
/// contract v2: queries, commands with typed outcomes,
/// change streams, and tickets for cancellable reads.
abstract interface class EngineClient {
  /// Days that have items in [scope], newest first.
  Future<List<LibraryDay>> days(Scope scope);

  /// [scope]'s items captured on days from [from] (included) to [until] (excluded),
  /// newest first. Days are wall-clock dates in UTC fields.
  Future<List<MediaItem>> itemsBetween(Scope scope, DateTime from, DateTime until);

  /// Albums, most recently changed first.
  Future<List<AlbumSummary>> albums();

  /// The folders directly inside [path] ("" for the library folder), by name.
  Future<List<FolderEntry>> folders(String path);

  /// Creates an empty album named [name] (1–100 characters); returns its ID.
  Future<String> createAlbum(String name);

  Future<void> renameAlbum(String id, String name);

  /// Deletes the album; its photos stay in the library.
  Future<void> deleteAlbum(String id);

  /// Shows [itemId] on the album's cover, or with null its newest item again.
  Future<void> setAlbumCover(String id, String? itemId);

  /// Asks for the device credential (biometrics or the screen lock), explaining [reason].
  Future<AuthOutcome> authenticate(String reason);

  /// Blocks screenshots and the recent-apps preview while [on].
  Future<void> setSecureScreen({required bool on});

  /// What the items [ids] hold, for the selection sheet; null for none.
  Future<SelectionSummary?> summary(Set<String> ids);
}

/// What asking for the device credential gave.
enum AuthOutcome { passed, failed, unavailable }
