// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/people.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'person_face.dart';

/// A person's name field, with the names in [named] that start
/// with what is typed suggested under it, until it is one of them exactly; tapping one
/// fills it in. Names are at most 100 characters.
class NameField extends StatelessWidget {
  const NameField({
    super.key,
    required this.controller,
    required this.named,
    required this.onSubmitted,
    this.errorText,
    this.autofocus = true,
  });

  final TextEditingController controller;
  final List<Person> named;
  final VoidCallback onSubmitted;
  final String? errorText;
  final bool autofocus;

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: controller,
    builder: (context, _) {
      final typed = controller.text.trim().toLowerCase();
      final suggested = typed.isEmpty
          ? const <Person>[]
          : [
              for (final p in named)
                if (p.name!.toLowerCase().startsWith(typed) && p.name!.toLowerCase() != typed) p,
            ].take(3);
      return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          TextField(
            controller: controller,
            autofocus: autofocus,
            maxLength: 100,
            textCapitalization: TextCapitalization.words,
            decoration: InputDecoration(labelText: 'Name', errorText: errorText),
            onSubmitted: (_) => onSubmitted(),
          ),
          for (final p in suggested)
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: PersonFace(face: p.cover, size: IconSizes.regular + Space.s),
              title: Text(p.name!),
              trailing: Text(formatCount(p.photos), style: context.textStyles.muted),
              onTap: () => controller.value = TextEditingValue(
                text: p.name!,
                selection: TextSelection.collapsed(offset: p.name!.length),
              ),
            ),
        ],
      );
    },
  );
}
