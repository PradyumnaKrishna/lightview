// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/mark.dart';
import 'clients.dart';
import 'pigeon/choices.g.dart' as pigeon;

class PigeonChoices implements ChoicesClient {
  PigeonChoices([pigeon.ChoicesApi? api]) : _choices = api ?? pigeon.ChoicesApi();

  final pigeon.ChoicesApi _choices;

  @override
  Future<({Set<String> changed, Set<String> notReady})> setMark(Set<String> ids, Mark mark, {required bool on}) async {
    final m = await _choices.setMark(ids.toList(), switch (mark) {
      Mark.favorite => pigeon.MarkMessage.favorite,
      Mark.archived => pigeon.MarkMessage.archived,
      Mark.hidden => pigeon.MarkMessage.hidden,
    }, on);
    return (changed: m.changed.toSet(), notReady: m.notReady.toSet());
  }
}
