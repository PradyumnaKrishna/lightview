// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// One of a few things to choose, any number of them: its icon in a circle over its name, filled once chosen.
class ChoiceCircle extends StatelessWidget {
  const ChoiceCircle({
    super.key,
    required this.icon,
    required this.label,
    required this.selected,
    required this.onChanged,
  });

  final IconData icon;
  final String label;
  final bool selected;
  final ValueChanged<bool> onChanged;

  static const double _size = 64;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    return Semantics(
      button: true,
      selected: selected,
      child: InkWell(
        onTap: () => onChanged(!selected),
        borderRadius: BorderRadius.circular(Radii.m),
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: Space.xs),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            spacing: Space.s,
            children: [
              AnimatedContainer(
                duration: Motion.fast,
                curve: Motion.standard,
                width: _size,
                height: _size,
                decoration: BoxDecoration(shape: BoxShape.circle, color: selected ? palette.text : palette.background),
                child: Icon(icon, color: selected ? palette.background : palette.text),
              ),
              Text(
                label,
                textAlign: TextAlign.center,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: selected ? text.labelMedium : text.bodySmall?.copyWith(color: palette.text),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// [ChoiceCircle]s in rows of as many as fit with their names whole, up to seven.
class ChoiceCircles extends StatelessWidget {
  const ChoiceCircles({super.key, required this.children});

  final List<ChoiceCircle> children;

  static const double _width = 80;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, space) {
      final least = _width * MediaQuery.textScalerOf(context).scale(1);
      final columns = (space.maxWidth / least).floor().clamp(2, 7);
      return Wrap(
        runSpacing: Space.s,
        children: [for (final child in children) SizedBox(width: space.maxWidth / columns, child: child)],
      );
    },
  );
}
