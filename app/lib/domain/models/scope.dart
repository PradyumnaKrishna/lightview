// SPDX-License-Identifier: GPL-3.0-or-later

/// What a grid shows. Equal by value, so two equal scopes are one key for providers. Hidden items
/// appear only in [HiddenScope]; archived ones leave only the timeline.
sealed class Scope {
  const Scope();
}

/// A scope the engine's library answers by itself.
sealed class LibraryScope extends Scope {
  const LibraryScope();
}

final class TimelineScope extends LibraryScope {
  const TimelineScope._();
}

final class FavoritesScope extends LibraryScope {
  const FavoritesScope._();
}

final class ArchivedScope extends LibraryScope {
  const ArchivedScope._();
}

final class HiddenScope extends LibraryScope {
  const HiddenScope._();
}

const timelineScope = TimelineScope._();
const favoritesScope = FavoritesScope._();
const archivedScope = ArchivedScope._();
const hiddenScope = HiddenScope._();

final class AlbumScope extends LibraryScope {
  const AlbumScope(this.id);

  final String id;

  @override
  bool operator ==(Object other) => other is AlbumScope && other.id == id;

  @override
  int get hashCode => Object.hash(AlbumScope, id);
}

/// [path] below the library folder; "" for the library folder itself.
final class FolderScope extends LibraryScope {
  const FolderScope(this.sourceId, this.path);

  final int sourceId;
  final String path;

  @override
  bool operator ==(Object other) => other is FolderScope && other.sourceId == sourceId && other.path == path;

  @override
  int get hashCode => Object.hash(FolderScope, sourceId, path);
}

final class PersonScope extends LibraryScope {
  const PersonScope(this.id);

  final String id;

  @override
  bool operator ==(Object other) => other is PersonScope && other.id == id;

  @override
  int get hashCode => Object.hash(PersonScope, id);
}

/// A search by date: [snapshot] names clauses the app keeps, which the engine's library knows
/// nothing of.
final class SearchScope extends Scope {
  const SearchScope(this.snapshot);

  final int snapshot;

  @override
  bool operator ==(Object other) => other is SearchScope && other.snapshot == snapshot;

  @override
  int get hashCode => Object.hash(SearchScope, snapshot);
}

/// A Photo search result in its own order: [snapshot] names the list the app keeps.
final class RankedScope extends Scope {
  const RankedScope(this.snapshot);

  final int snapshot;

  @override
  bool operator ==(Object other) => other is RankedScope && other.snapshot == snapshot;

  @override
  int get hashCode => Object.hash(RankedScope, snapshot);
}

String encodeScope(Scope scope) => switch (scope) {
  TimelineScope() => 'timeline',
  FavoritesScope() => 'favorites',
  ArchivedScope() => 'archived',
  HiddenScope() => 'hidden',
  AlbumScope(:final id) => 'album:$id',
  FolderScope(:final sourceId, :final path) => 'folder:$sourceId:$path',
  PersonScope(:final id) => 'person:$id',
  SearchScope(:final snapshot) => 'search:$snapshot',
  RankedScope(:final snapshot) => 'ranked:$snapshot',
};

/// The timeline for text that names no scope.
Scope decodeScope(String? text) {
  final colon = text?.indexOf(':') ?? -1;
  final name = colon < 0 ? text : text!.substring(0, colon);
  final key = colon < 0 ? null : text!.substring(colon + 1);
  return switch ((name, key)) {
    ('favorites', null) => favoritesScope,
    ('archived', null) => archivedScope,
    ('hidden', null) => hiddenScope,
    ('album', final id?) => AlbumScope(id),
    ('folder', final key?) => switch (int.tryParse(key.split(':').first)) {
      final sourceId? when key.contains(':') => FolderScope(sourceId, key.substring(key.indexOf(':') + 1)),
      _ => timelineScope,
    },
    ('person', final id?) => PersonScope(id),
    ('search', final n?) => switch (int.tryParse(n)) {
      final snapshot? => SearchScope(snapshot),
      null => timelineScope,
    },
    ('ranked', final n?) => switch (int.tryParse(n)) {
      final snapshot? => RankedScope(snapshot),
      null => timelineScope,
    },
    _ => timelineScope,
  };
}
