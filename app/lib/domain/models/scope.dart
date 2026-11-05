// SPDX-License-Identifier: GPL-3.0-or-later
import 'search_query.dart';

/// What a list of items comes from.
enum ScopeKind { timeline, favorites, archived, hidden, album, folder, search }

/// A list of items: the timeline, a mark's grid, an album ([key] its ID), a folder
/// ([key] its path) or a search ([key] its encoded [SearchQuery]). A record, so two equal scopes are one key for providers.
///
/// Hidden items appear only in [ScopeKind.hidden]; archived ones leave the timeline but
/// stay in folders and albums.
typedef Scope = ({ScopeKind kind, String? key});

const Scope timelineScope = (kind: ScopeKind.timeline, key: null);
const Scope favoritesScope = (kind: ScopeKind.favorites, key: null);
const Scope archivedScope = (kind: ScopeKind.archived, key: null);
const Scope hiddenScope = (kind: ScopeKind.hidden, key: null);
Scope albumScope(String id) => (kind: ScopeKind.album, key: id);
Scope folderScope(String path) => (kind: ScopeKind.folder, key: path);
Scope searchScope(SearchQuery query) => (kind: ScopeKind.search, key: query.encode());

/// A scope as text for a route: `timeline`, `album:ID`, `folder:PATH`.
String encodeScope(Scope scope) => scope.key == null ? scope.kind.name : '${scope.kind.name}:${scope.key}';

Scope decodeScope(String? text) {
  if (text == null) return timelineScope;
  final colon = text.indexOf(':');
  final name = colon < 0 ? text : text.substring(0, colon);
  final kind = ScopeKind.values.where((k) => k.name == name).firstOrNull;
  if (kind == null) return timelineScope;
  return (kind: kind, key: colon < 0 ? null : text.substring(colon + 1));
}
