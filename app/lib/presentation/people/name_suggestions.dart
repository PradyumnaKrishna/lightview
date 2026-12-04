// SPDX-License-Identifier: GPL-3.0-or-later

import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/section_header.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'faces.dart';

class NameSuggestions extends ConsumerStatefulWidget {
  const NameSuggestions({
    super.key,
    required this.typed,
    required this.onPerson,
    required this.onContact,
    this.exclude = const {},
    this.personSubtitle,
    this.padding = Space.xl,
  });

  final String typed;

  /// People left out of the list, their names still kept from the contacts.
  final Set<String> exclude;
  final ValueChanged<Person> onPerson;
  final ValueChanged<String> onContact;

  final String? personSubtitle;

  final double padding;

  @override
  ConsumerState<NameSuggestions> createState() => _NameSuggestionsState();
}

class _NameSuggestionsState extends ConsumerState<NameSuggestions> {
  late final _people = ref.read(peopleClientProvider);
  late final AppLifecycleListener _lifecycle;
  ContactsAccess? _access;

  var _contacts = const <String>[];

  @override
  void initState() {
    super.initState();
    // Back from the app's settings page, where contacts may have been allowed.
    _lifecycle = AppLifecycleListener(onResume: () => _setAccess(_people.contactsAccess()));
    _setAccess(_people.contactsAccess());
  }

  @override
  void didUpdateWidget(NameSuggestions old) {
    super.didUpdateWidget(old);
    if (old.typed != widget.typed) _findContacts();
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  Future<void> _setAccess(Future<ContactsAccess> asked) async {
    final access = await asked;
    if (!mounted || access == _access) return;
    setState(() => _access = access);
    await _findContacts();
  }

  Future<void> _findContacts() async {
    final typed = widget.typed;
    if (_access != ContactsAccess.allowed || typed.isEmpty) return;
    // Names someone has are left out of the list, so ask for enough to still show 5.
    final names = await _people.contactNames(typed, min(5 + ref.read(namedPeopleProvider).length, 20));
    if (mounted && widget.typed == typed) setState(() => _contacts = names);
  }

  @override
  Widget build(BuildContext context) {
    final everyone = ref.watch(namedPeopleProvider);
    final words = widget.typed.toLowerCase();
    // Contacts with a name someone has are left out: that person is listed above, unless the
    // list leaves them out, when the name can't be anyone else's either.
    final taken = {for (final p in everyone) p.name!.toLowerCase()};
    // With the keyboard up, fewer, so what comes after stays in view.
    final shown = MediaQuery.viewInsetsOf(context).bottom > 0 ? 3 : 5;
    final contacts = switch (_access) {
      null => const <Widget>[],
      ContactsAccess.allowed => [
        // The names last found, narrowed to the text as it is now until its own come.
        for (final n
            in _contacts
                .where((n) => words.isNotEmpty && n.toLowerCase().contains(words) && !taken.contains(n.toLowerCase()))
                .take(shown))
          _row(
            leading: CircleAvatar(
              radius: nameRowLeading / 2,
              backgroundColor: context.palette.placeholder,
              foregroundColor: context.palette.muted,
              child: Text(n.characters.first.toUpperCase()),
            ),
            title: n,
            onTap: () => widget.onContact(n),
          ),
      ],
      ContactsAccess.ask || ContactsAccess.settings => [
        _row(
          leading: nameRowIcon(Icons.contacts_outlined),
          title: context.l10n.peopleSuggestFromContacts,
          onTap: () => _setAccess(_people.askForContacts()),
        ),
      ],
    };
    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (words.isNotEmpty)
          for (final p in everyone)
            if (!widget.exclude.contains(p.id) && p.name!.toLowerCase().contains(words))
              _row(
                leading: PersonFace(face: p.cover, size: nameRowLeading),
                title: p.name!,
                subtitle: widget.personSubtitle,
                onTap: () => widget.onPerson(p),
              ),
        if (contacts.isNotEmpty) ...[
          Divider(height: Space.s, indent: widget.padding, endIndent: widget.padding),
          SectionHeader(
            context.l10n.peopleFromContacts,
            padding: EdgeInsets.fromLTRB(widget.padding, Space.s, widget.padding, Space.xs),
          ),
          ...contacts,
        ],
      ],
    );
  }

  Widget _row({required Widget leading, required String title, String? subtitle, required VoidCallback onTap}) =>
      nameRow(leading: leading, title: title, subtitle: subtitle, onTap: onTap, padding: widget.padding);
}

const nameRowLeading = 40.0;

Widget nameRowIcon(IconData icon) => SizedBox.square(dimension: nameRowLeading, child: Icon(icon));

Widget nameRow({
  required Widget leading,
  required String title,
  String? subtitle,
  required VoidCallback onTap,
  double padding = Space.xl,
}) => ListTile(
  contentPadding: EdgeInsets.symmetric(horizontal: padding),
  leading: leading,
  title: Text(title),
  subtitle: subtitle == null ? null : Text(subtitle),
  onTap: onTap,
);
