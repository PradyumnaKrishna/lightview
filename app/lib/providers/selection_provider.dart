// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/scope.dart';
import '../domain/models/selection_summary.dart';
import 'engine_providers.dart';

/// By ID, which survives the layout changing. Gone with its grid, except the timeline's, which
/// the shell watches too.
final selectionProvider = NotifierProvider.autoDispose.family<Selection, Set<String>, Scope>(Selection.new);

class Selection extends Notifier<Set<String>> {
  Selection(this.scope);

  final Scope scope;

  @override
  Set<String> build() => const {};

  void toggle(String id) => state = state.contains(id) ? ({...state}..remove(id)) : {...state, id};

  /// Selects [ids], or deselects them when [select] is false, on top of [base]: a drag
  /// recomputes its whole range from the selection it started with.
  void apply(Set<String> base, Iterable<String> ids, {required bool select}) =>
      state = select ? {...base, ...ids} : ({...base}..removeAll(ids));

  /// Drops [ids], which have left the grid: a selection holds only items it shows.
  void drop(Set<String> ids) => state = state.difference(ids);

  void clear() => state = const {};
}

/// Asked once the selection is still for [summaryAfter]: a drag changes it every frame.
final selectionSummaryProvider = FutureProvider.autoDispose.family<SelectionSummary?, Scope>((ref, scope) async {
  final libraryClient = ref.watch(libraryClientProvider);
  final ids = ref.watch(selectionProvider(scope));
  await Future<void>.delayed(summaryAfter);
  if (!ref.mounted) return null;
  return libraryClient.summary(ids);
});

const summaryAfter = Duration(milliseconds: 300);
