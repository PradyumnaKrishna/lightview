// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import '../../domain/models/people.dart';
import 'clients.dart';

class FakePeople implements PeopleClient {
  FakePeople(List<String> itemIds, {int named = 6, this.onChanged}) {
    const names = ['Asha', 'Ravi', 'Maa', 'Papa', 'Kabir', 'Meera', 'Dev', 'Nani'];
    final scale = max(1, itemIds.length ~/ 400);
    final sizes = [
      for (var p = 0; p < named; p++) [120, 80, 60, 45, 30, 20, 16, 12][p % 8] * scale,
      ...[40, 32, 25, 18, 14, 11],
      ...[9, 8, 6, 5, 4, 3, 3, 2, 2, 2],
    ];
    for (var p = 0; p < sizes.length; p++) {
      final count = min(sizes[p], itemIds.length);
      if (count < 2) continue;
      final every = itemIds.length / count;
      final id = p < named ? 'person-$p' : 'group:fake-$p';
      final items = {
        itemIds.first,
        for (var i = 1; i < count; i++) itemIds[(p * 3 + (i * every).floor()) % itemIds.length],
      };
      if (itemIds.length > 2 && p < named && items.remove(itemIds[1])) items.add(itemIds[2]);
      if (p >= named && p < named + 3) items.add(itemIds[1]);
      _people[id] = _FakePerson(
        id: id,
        name: p < named ? names[p % names.length] : null,
        items: items,
        cover: _faceOf(items.first, p),
        slot: p,
      );
    }
    _nextSlot = sizes.length;
  }

  final void Function()? onChanged;
  var _contacts = ContactsAccess.ask;
  final _people = <String, _FakePerson>{};
  final _changes = StreamController<PeopleShown>.broadcast();

  final _moves = <String, String>{};

  final _undos = <int, void Function()>{};

  final _refused = <String, Set<String>>{};
  final _ignored = <String>{};

  final _loose = <String, Face>{};
  var _nextId = 0;
  var _nextSlot = 0;

  bool holds(String id, String itemId) => _find(id)?.items.contains(itemId) ?? false;

  String _resolve(String id) => switch (_moves[id]) {
    final next? => _resolve(next),
    null => id,
  };

  _FakePerson? _find(String id) => _people[_resolve(id)];

  bool isHidden(String? personId) => personId != null && (_find(personId)?.hidden ?? false);

  List<Person> get now {
    final short = _shortNames([
      for (final p in _people.values)
        if (p.items.length >= 2 && !p.hidden) ?p.name,
    ]);
    final shown = [
      for (final p in _people.values)
        if (p.items.length >= 2)
          (
            id: p.id,
            name: p.name,
            shortName: short[p.name] ?? p.name,
            hidden: p.hidden,
            cover: p.cover,
            photos: p.items.length,
          ),
    ];
    shown.sort((a, b) {
      if ((a.name == null) != (b.name == null)) return a.name == null ? 1 : -1;
      return b.photos.compareTo(a.photos);
    });
    return shown;
  }

  /// The engine's rule, but for initials that clash too: the first word, with the last word's initial
  /// when another name starts with that word.
  static Map<String, String> _shortNames(List<String> names) {
    List<String> words(String name) => name.trim().split(RegExp(r'\s+'));
    final firsts = <String, Set<String>>{};
    for (final n in names) {
      (firsts[words(n).first.toLowerCase()] ??= {}).add(n.toLowerCase());
    }
    return {
      for (final n in names)
        if (words(n) case [final first, ..., final last])
          n: firsts[first.toLowerCase()]!.length > 1 ? '$first ${last[0]}.' : first,
    };
  }

  PeopleShown get _shown => (
    people: now,
    moves: {for (final id in _moves.keys) id: _resolve(id)},
    changes: _version,
    questionCount: _questionsNow().length,
  );

  var _version = 0;

  @override
  Stream<PeopleShown> people() async* {
    yield _shown;
    yield* _changes.stream;
  }

  List<Suggestion> _suggestionsNow(String personId) {
    final person = _find(personId);
    if (person == null) return [];
    final refused = _refused[personId] ?? const <String>{};
    final named = [
      for (final p in _people.values)
        if (p.name != null) p,
    ];
    List<Face> facesOf(_FakePerson g) => [
      for (final item in g.name == null ? g.items : g.items.take(20))
        if (!refused.contains(_faceOf(item, g.slot).key)) _faceOf(item, g.slot),
    ];
    final alike = named.length > 1 && person == named.first ? named.last : null;
    final every = max(1, named.length);
    return [
      for (final g in _people.values)
        if (g.name == null && g.id != personId && !g.hidden && g.slot % every == person.slot % every)
          if (facesOf(g) case final faces when faces.isNotEmpty)
            (group: g.id, faces: faces.reversed.toList(), person: false),
      if (alike != null && !alike.hidden)
        if (facesOf(alike) case final faces when faces.isNotEmpty) (group: alike.id, faces: faces, person: true),
    ];
  }

  List<Question> _questionsNow() {
    final asked = <Question>[];
    for (final p in now) {
      if (p.name == null || p.hidden) continue;
      for (final s in _suggestionsNow(p.id)) {
        asked.add((personId: p.id, suggestion: s));
      }
    }
    final seen = <String>{};
    return [
      for (final q in asked)
        if (seen.add(q.suggestion.person ? ([q.personId, q.suggestion.group]..sort()).join('|') : q.suggestion.group))
          q,
    ];
  }

  @override
  Future<List<Suggestion>> suggestions(String personId) async => _suggestionsNow(personId);

  @override
  Future<List<Question>> questions() async => _questionsNow();

  Completer<void>? holdAnswer;

  @override
  Future<PersonOutcome> answer(String id, {required List<Face> yes, required List<Face> no}) async {
    await holdAnswer?.future;
    final person = _find(id);
    if (person == null) return const PersonNotFound();
    _own(person);
    final moved = <(_FakePerson?, String, bool)>[];
    for (final f in yes) {
      final from = _owner(f);
      if (from == person) continue;
      from?.items.remove(f.itemId);
      moved.add((from, f.itemId, person.items.add(f.itemId)));
    }
    final refused = _refused.putIfAbsent(person.id, () => {});
    final added = {for (final f in no) f.key}.difference(refused);
    refused.addAll(added);
    final left = [
      for (final f in no)
        if (_owner(f) == person && person.items.remove(f.itemId)) f,
    ];
    for (final f in left) {
      _loose[f.key] = f;
    }
    final undo = _nextId++;
    _undos[undo] = () {
      for (final (from, item, added) in moved) {
        if (added) person.items.remove(item);
        from?.items.add(item);
      }
      for (final f in left) {
        person.items.add(f.itemId);
        _loose.remove(f.key);
      }
      refused.removeAll(added);
    };
    _changed();
    return PersonDone(person.id, undo: undo, change: _version);
  }

  @override
  Future<List<String>> candidates(Face face) async {
    final owner = _owner(face);
    final named = [
      for (final p in _people.values)
        if (p.name != null && !p.hidden && p != owner) p,
    ];
    final slot = owner?.slot ?? 0;
    named.sort((a, b) => (a.slot - slot).abs().compareTo((b.slot - slot).abs()));
    return [if (owner != null && owner.name != null && !owner.hidden) owner.id, for (final p in named.take(4)) p.id];
  }

  @override
  Future<List<Face>> personFaces(String personId) async {
    final p = _find(personId);
    if (p == null) return [];
    return [for (final item in p.items.take(12)) _faceOf(item, p.slot)];
  }

  /// As the engine's, with no pixels to measure: a face nobody named is at the back when less
  /// than half as wide as the widest.
  @override
  Future<List<FaceInItem>> facesIn(String itemId) async {
    final found = [
      for (final p in _people.values)
        if (p.items.contains(itemId) && !_ignored.contains(_faceOf(itemId, p.slot).key))
          (face: _faceOf(itemId, p.slot), id: p.id, name: p.name),
      for (final f in _loose.values)
        if (f.itemId == itemId && _owner(f) == null && !_ignored.contains(f.key)) (face: f, id: null, name: null),
    ];
    final widest = found.fold(0, (w, f) => max(w, f.face.x1 - f.face.x0));
    return [
      for (final f in found)
        (face: f.face, personId: f.id, name: f.name, atBack: f.name == null && (f.face.x1 - f.face.x0) * 2 < widest),
    ];
  }

  @override
  Future<String?> faceImage(Face face) async => null;

  @override
  Future<PersonOutcome> rename(String id, String name) async {
    final trimmed = name.trim();
    if (trimmed.length > 100) return const PersonBadName();
    final person = _find(id);
    if (person == null) return const PersonNotFound();
    final group = _isGroupId(person.id) ? person.id : null;
    final before = person.name;
    final owner = _own(person);
    owner.name = trimmed.isEmpty ? null : trimmed;
    final undo = _nextId++;
    _undos[undo] = () {
      owner.name = before;
      if (group != null) {
        final entries = [for (final e in _people.entries) e.value == owner ? MapEntry(group, owner) : e];
        _people
          ..clear()
          ..addEntries(entries);
        owner.id = group;
        _moves.remove(group);
      }
    };
    _changed();
    return PersonDone(owner.id, undo: undo, change: _version);
  }

  @override
  Future<PersonOutcome> setHidden(String id, bool hidden) async => _edit(id, (p) => p.hidden = hidden);

  @override
  Future<PersonOutcome> setCover(String id, Face face) async {
    final person = _find(id);
    if (person == null) return const PersonNotFound();
    final owner = _own(person);
    final before = owner.cover;
    owner.cover = face;
    final undo = _nextId++;
    _undos[undo] = () => owner.cover = before;
    _changed();
    return PersonDone(owner.id, undo: undo, change: _version);
  }

  @override
  Future<PersonOutcome> decide(String id, List<Face> faces, {required bool confirmed}) async => _edit(id, (p) {
    for (final f in faces) {
      if (confirmed) {
        // A face is one person's: confirmed here, it leaves whoever had it.
        if (_owner(f) case final from? when from != p) from.items.remove(f.itemId);
        _loose.remove(f.key);
        p.items.add(f.itemId);
      } else {
        p.items.remove(f.itemId);
      }
    }
  });

  @override
  Future<PersonOutcome> removeItems(String id, Set<String> itemIds) async =>
      _edit(id, (p) => p.items.removeAll(itemIds));

  @override
  Future<PersonOutcome> newPerson(List<Face> faces, String name) async {
    final trimmed = name.trim();
    if (trimmed.length > 100) return const PersonBadName();
    final id = 'person-new-${_nextId++}';
    for (final f in faces) {
      _owner(f)?.items.remove(f.itemId);
      _loose.remove(f.key);
    }
    _people[id] = _FakePerson(
      id: id,
      name: trimmed.isEmpty ? null : trimmed,
      items: {for (final f in faces) f.itemId},
      cover: faces.first,
      slot: _nextSlot++,
    );
    _changed();
    return PersonDone(id, change: _version);
  }

  @override
  Future<void> ignoreFace(Face face, {required bool ignored}) async {
    if (ignored) {
      _ignored.add(face.key);
    } else {
      _ignored.remove(face.key);
    }
    _changed();
  }

  @override
  Future<PersonOutcome> merge(String into, List<String> others) async {
    final target = _find(into);
    final gone = [for (final id in others) ?_find(id)];
    if (target == null || gone.length != others.length || gone.contains(target)) return const PersonNotFound();
    _own(target);
    final before = {...target.items};
    final beforeName = target.name;
    for (final p in gone) {
      target.items.addAll(p.items);
      target.name ??= p.name;
      _people.remove(p.id);
      _moves[p.id] = target.id;
    }
    final undo = _nextId++;
    _undos[undo] = () {
      target.items
        ..clear()
        ..addAll(before);
      target.name = beforeName;
      for (final p in gone) {
        _people[p.id] = p;
        _moves.remove(p.id);
      }
    };
    _changed();
    return PersonDone(target.id, undo: undo, change: _version);
  }

  @override
  Future<void> undo(int undo) async {
    _undos.remove(undo)?.call();
    _changed();
  }

  PersonOutcome _edit(String id, void Function(_FakePerson) change) {
    final p = _find(id);
    if (p == null) return const PersonNotFound();
    change(_own(p));
    _changed();
    return PersonDone(p.id, change: _version);
  }

  /// A group the user changes becomes a person with a new ID, as the engine's do.
  _FakePerson _own(_FakePerson p) {
    if (!_isGroupId(p.id)) return p;
    final id = 'person-new-${_nextId++}';
    final entries = [for (final e in _people.entries) e.key == p.id ? MapEntry(id, p) : e];
    _people
      ..clear()
      ..addEntries(entries);
    if (_refused.remove(p.id) case final refused?) _refused[id] = refused;
    _moves[p.id] = id;
    return p..id = id;
  }

  /// Analysis stored faces: the engine's stream sends People again, though no one changed.
  void analysed() => _changes.add(_shown);

  /// Analysis found the group or person [id] in another photo.
  void found(String id, String itemId) {
    _people[id]!.items.add(itemId);
    analysed();
  }

  /// Every change is a choice, which moves the library generation as the engine's do.
  void _changed() {
    _version++;
    _changes.add(_shown);
    onChanged?.call();
  }

  _FakePerson? _owner(Face face) {
    final slot = int.parse(face.key.split(':').last);
    for (final p in _people.values) {
      if (p.slot == slot && p.items.contains(face.itemId)) return p;
    }
    return null;
  }

  @override
  Future<ContactsAccess> contactsAccess() async => _contacts;

  @override
  Future<ContactsAccess> askForContacts() async => _contacts = ContactsAccess.allowed;

  @override
  Future<List<String>> contactNames(String query, int limit) async {
    if (_contacts != ContactsAccess.allowed) return [];
    const names = ['Kabir Singh', 'Meera Iyer', 'Rahul Sharma', 'Rani Masi', 'Ravi', 'Zoya Ali'];
    final words = query.trim().toLowerCase();
    return [
      for (final n in names)
        if (words.isNotEmpty && n.toLowerCase().contains(words)) n,
    ].take(limit).toList();
  }

  static Face _faceOf(String itemId, int slot) {
    final (y0, side) = [(760, 130), (520, 110), (330, 60), (190, 50)][(slot ~/ 6) % 4];
    final x0 = 40 + (slot % 6) * 155 + (130 - side) ~/ 2;
    return (itemId: itemId, key: 'fake:$itemId:$slot', x0: x0, y0: y0, x1: x0 + side, y1: y0 + side * 4 ~/ 3);
  }
}

class _FakePerson {
  _FakePerson({required this.id, required this.name, required this.items, required this.cover, required this.slot});

  String id;
  String? name;
  bool hidden = false;
  final Set<String> items;
  Face cover;
  final int slot;
}

bool _isGroupId(String id) => id.startsWith('group:');
