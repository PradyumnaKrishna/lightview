// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/people.dart';
import '../../domain/models/photo_search.dart';
import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../ui/tokens.dart';
import '../people/faces.dart';
import 'search_filters.dart';

/// One chip, whatever it holds and wherever it came from. A chip in force is filled, a guess only
/// outlined, words naming several alike dashed; one leaving photos out says "Not".
class ChipView extends StatelessWidget {
  const ChipView({super.key, required this.chip, required this.people, required this.onRemove, this.onPressed});

  final SearchChip chip;

  /// For people's names and faces as they are now.
  final Map<String, Person> people;
  final VoidCallback? onPressed;
  final VoidCallback onRemove;

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final held = chip.held;
    final (:icon, short: label, full: fullLabel) = chip.look(l10n, people);
    final (guessed, candidates) = switch (chip) {
      TypedChip(state: ChipState.undecided, :final candidates) => (false, candidates),
      TypedChip(:final state) => (state == ChipState.guessed, null),
      _ => (false, null),
    };
    final undecided = candidates != null;
    final faces = [
      for (final p in candidates ?? held.picks)
        if (p.value case PersonFilter(:final id)) ?people[id]?.cover,
    ].take(3).toList();
    final colors = Theme.of(context).colorScheme;
    // Filled by colour rather than `selected`, which a screen reader would announce as chosen.
    final none = held.mode == SearchMode.none;
    final removeTooltip = l10n.searchChipRemove(fullLabel, chip is ChosenChip ? 'hand' : 'words');
    final text = Text(label, semanticsLabel: fullLabel);
    // Faces go in the label, which sets the chip's height; the avatar's box is a square of it.
    final withFaces = !none && faces.isNotEmpty;
    return InputChip(
      avatar: none
          ? Icon(Icons.remove_circle_outline, size: IconSizes.small, color: colors.onErrorContainer)
          : withFaces
          ? null
          : Icon(icon, size: IconSizes.small),
      label: withFaces
          ? Row(
              mainAxisSize: MainAxisSize.min,
              spacing: Space.s,
              children: [
                _Faces(faces),
                Flexible(child: text),
              ],
            )
          : text,
      labelStyle: none ? TextStyle(color: colors.onErrorContainer) : null,
      tooltip: guessed
          ? l10n.searchGuessedAs((chip as TypedChip).key, label)
          : candidates != null
          ? [for (final c in candidates) c.fullLook(l10n, people)].join('\n')
          : held.kind == SearchKind.person
          ? [
              for (final p in held.picks)
                if (p.value case PersonFilter(:final id)) ?people[id]?.fullLook(l10n),
            ].join('\n')
          : null,
      backgroundColor: guessed || undecided
          ? null
          : none
          ? colors.errorContainer
          : colors.secondaryContainer,
      side: guessed || undecided ? BorderSide(color: colors.primary) : null,
      showCheckmark: false,
      shape: undecided ? const _DashedStadiumBorder() : const StadiumBorder(),
      onPressed: onPressed,
      onDeleted: onRemove,
      deleteButtonTooltipMessage: removeTooltip,
    );
  }
}

/// A stadium drawn in dashes: a chip whose words name several things, none chosen yet.
class _DashedStadiumBorder extends StadiumBorder {
  const _DashedStadiumBorder({super.side});

  @override
  _DashedStadiumBorder copyWith({BorderSide? side}) => _DashedStadiumBorder(side: side ?? this.side);

  @override
  void paint(Canvas canvas, Rect rect, {TextDirection? textDirection}) {
    if (side.style == BorderStyle.none) return;
    final paint = side.toPaint();
    const dash = 4.0;
    for (final metric in getOuterPath(rect.deflate(side.width / 2)).computeMetrics()) {
      for (var d = 0.0; d < metric.length; d += 2 * dash) {
        canvas.drawPath(metric.extractPath(d, d + dash), paint);
      }
    }
  }
}

extension on Person {
  /// Its full name and photos, shown on a long press of its chip; null for no one named.
  String? fullLook(AppLocalizations l10n) => switch (name) {
    final name? => l10n.peopleNameAndPhotos(name, photos),
    null => null,
  };
}

extension on SearchChip {
  /// The first value's icon, and every value worded and joined as the clause holds them: [short]
  /// names two at most and people by their short names, [full] all of them by their full names.
  /// For words naming several alike, the words and how many they name, and in [full], each of them.
  ({IconData icon, String short, String full}) look(AppLocalizations l10n, Map<String, Person> people) {
    final icon = held.picks.first.value.look(l10n, null).icon;
    if (this case TypedChip(undecided: true, :final candidates, :final key)) {
      final kinds = {for (final c in candidates) c.value.kind};
      final summary = l10n.searchUndecided(
        key.split(' ').map((w) => w.isEmpty ? w : w[0].toUpperCase() + w.substring(1)).join(' '),
        kinds.length == 1 ? kinds.single.name : 'other',
        candidates.length,
      );
      final named = [for (final c in candidates) c.fullLook(l10n, people)];
      return (icon: icon, short: summary, full: l10n.searchUndecidedFull(summary, named.reduce(l10n.searchAnyOf)));
    }
    String join(Iterable<String> names) =>
        names.reduce((a, b) => held.mode == SearchMode.all ? l10n.searchAllOf(a, b) : l10n.searchAnyOf(a, b));
    String worded(String joined) => switch (held.clause) {
      Clause(mode: SearchMode.none, values: [MarkFilter(mark: SearchMark.archived)]) => l10n.searchNotArchived,
      Clause(mode: SearchMode.none) => l10n.searchNoneOf(joined),
      _ => joined,
    };
    final short = [
      for (final (:value, :label) in held.picks)
        value.look(l10n, switch (value) {
          PersonFilter(:final id) => people[id]?.shortName ?? label,
          _ => label,
        }).name,
    ];
    final shortJoined = join(short.take(2));
    return (
      icon: icon,
      short: worded(short.length <= 2 ? shortJoined : l10n.searchMoreOf(shortJoined, short.length - 2)),
      full: worded(join([for (final p in held.picks) p.fullLook(l10n, people)])),
    );
  }
}

extension on Pick {
  /// As a full name or a qualified place says it.
  String fullLook(AppLocalizations l10n, Map<String, Person> people) => value.look(l10n, switch (value) {
    PersonFilter(:final id) => people[id]?.name ?? label,
    _ => label,
  }).name;
}

const _chipFace = 22.0;

/// Up to three faces, each overlapping the one before.
class _Faces extends StatelessWidget {
  const _Faces(this.faces);

  final List<Face> faces;

  @override
  Widget build(BuildContext context) {
    const step = _chipFace * 0.6;
    return SizedBox(
      width: _chipFace + step * (faces.length - 1),
      height: _chipFace,
      child: Stack(
        children: [
          for (var i = faces.length - 1; i >= 0; i--)
            Positioned(
              left: i * step,
              child: DecoratedBox(
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  border: Border.all(color: Theme.of(context).colorScheme.secondaryContainer),
                ),
                child: PersonFace(face: faces[i], size: _chipFace),
              ),
            ),
        ],
      ),
    );
  }
}
