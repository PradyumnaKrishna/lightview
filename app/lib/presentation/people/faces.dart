// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/people_providers.dart';
import '../../ui/face_avatar.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'people_text.dart';

class PersonFace extends ConsumerWidget {
  const PersonFace({super.key, required this.face, required this.size, this.selected = false});

  final Face face;
  final double size;
  final bool selected;

  @override
  Widget build(BuildContext context, WidgetRef ref) =>
      FaceAvatar(path: ref.watch(faceImageProvider(face)).value, size: size, selected: selected);
}

/// How a face among others is marked: [picked] ticked, [excluded] faded under a cross (not
/// the person), [hidden] faded under a crossed-out eye (a hidden person).
enum FaceMark { none, picked, excluded, hidden }

/// A face with its [caption] under it, or none; without a caption a screen reader says
/// [label]. One semantics node, so a screen reader announces the face and can tap it.
class FaceTile extends StatelessWidget {
  const FaceTile({
    super.key,
    required this.face,
    required this.size,
    this.caption,
    this.label = aFace,
    this.mark = FaceMark.none,
    this.onTap,
  });

  final Face face;
  final double size;
  final String? caption;
  final String label;
  final FaceMark mark;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final caption = this.caption;
    final avatar = switch (mark) {
      FaceMark.none || FaceMark.picked => PersonFace(face: face, size: size, selected: mark == FaceMark.picked),
      FaceMark.excluded || FaceMark.hidden => Stack(
        clipBehavior: Clip.none,
        alignment: Alignment.center,
        children: [
          Opacity(
            opacity: Opacities.disabled,
            child: PersonFace(face: face, size: size),
          ),
          if (mark == FaceMark.hidden)
            Icon(Icons.visibility_off_outlined, size: IconSizes.regular, color: palette.text)
          else
            Positioned(
              right: 0,
              top: 0,
              child: Container(
                decoration: BoxDecoration(
                  color: palette.danger,
                  shape: BoxShape.circle,
                  border: Border.all(color: palette.background, width: 2),
                ),
                child: Icon(Icons.close, size: IconSizes.badge, color: palette.onAccent),
              ),
            ),
        ],
      ),
    };
    final tile = Column(
      mainAxisSize: MainAxisSize.min,
      spacing: Space.xs,
      children: [
        avatar,
        if (caption != null)
          SizedBox(
            width: size,
            child: Text(
              caption,
              textAlign: TextAlign.center,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.bodyMedium,
            ),
          ),
      ],
    );
    return MergeSemantics(
      child: Semantics(
        button: onTap != null,
        selected: mark != FaceMark.none,
        label: caption == null ? label : null,
        child: onTap == null ? tile : InkWell(onTap: onTap, borderRadius: BorderRadius.circular(Radii.m), child: tile),
      ),
    );
  }
}

double _captionHeight(BuildContext context) => Space.xs + MediaQuery.textScalerOf(context).scale(20);

/// [items]' faces [columns] across, as a sliver: People, Hide people, Merge, Choose cover,
/// Split and Review's Some of them. With [caption], every cell keeps a caption's room.
class FaceGrid<T> extends StatelessWidget {
  const FaceGrid({
    super.key,
    required this.items,
    required this.face,
    required this.onTap,
    this.caption,
    this.label = aFace,
    this.mark,
    this.columns = 3,
  });

  final List<T> items;
  final Face Function(T item) face;
  final ValueChanged<T> onTap;
  final String? Function(T item)? caption;
  final String label;
  final FaceMark Function(T item)? mark;
  final int columns;

  @override
  Widget build(BuildContext context) {
    final captionHeight = caption == null ? 0.0 : _captionHeight(context);
    return SliverPadding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      sliver: SliverLayoutBuilder(
        builder: (context, constraints) {
          final cell = (constraints.crossAxisExtent - (columns - 1) * Space.s) / columns;
          final size = cell * 0.86;
          return SliverGrid.builder(
            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: columns,
              crossAxisSpacing: Space.s,
              mainAxisSpacing: Space.l,
              mainAxisExtent: size + captionHeight,
            ),
            itemCount: items.length,
            itemBuilder: (context, i) {
              final item = items[i];
              return Align(
                alignment: Alignment.topCenter,
                child: FaceTile(
                  face: face(item),
                  size: size,
                  caption: caption?.call(item),
                  label: label,
                  mark: mark?.call(item) ?? FaceMark.none,
                  onTap: () => onTap(item),
                ),
              );
            },
          );
        },
      ),
    );
  }
}

/// [items]' faces in a row that scrolls sideways, built as they show: Review, Who's who,
/// Split's parts, the details sheet, Search and the Library tile. With [caption], the row
/// keeps a caption's room. [centered] centres a row narrower than its space.
class FaceStrip<T> extends StatelessWidget {
  const FaceStrip({
    super.key,
    required this.items,
    required this.face,
    required this.size,
    this.caption,
    this.label = aFace,
    this.onTap,
    this.spacing = Space.s,
    this.padding = EdgeInsets.zero,
    this.centered = false,
  });

  final List<T> items;
  final Face Function(T item) face;
  final double size;
  final String? Function(T item)? caption;
  final String label;
  final ValueChanged<T>? onTap;
  final double spacing;
  final EdgeInsets padding;
  final bool centered;

  @override
  Widget build(BuildContext context) {
    final onTap = this.onTap;
    final strip = ListView.separated(
      scrollDirection: Axis.horizontal,
      shrinkWrap: centered,
      padding: padding,
      itemCount: items.length,
      separatorBuilder: (_, _) => SizedBox(width: spacing),
      itemBuilder: (context, i) {
        final item = items[i];
        return Align(
          alignment: Alignment.topCenter,
          child: FaceTile(
            face: face(item),
            size: size,
            caption: caption?.call(item),
            label: label,
            onTap: onTap == null ? null : () => onTap(item),
          ),
        );
      },
    );
    return SizedBox(
      height: size + (caption == null ? 0 : _captionHeight(context)),
      child: centered ? Center(child: strip) : strip,
    );
  }
}

/// A question about someone, as Review and Who's who ask it: [header] (who it is about),
/// [caption], a [strip] of faces, the [question], then the [answers].
class QuestionCard extends StatelessWidget {
  const QuestionCard({
    super.key,
    required this.header,
    required this.caption,
    required this.strip,
    required this.question,
    required this.answers,
  });

  final Widget header;
  final String caption;
  final Widget strip;
  final String question;
  final List<Widget> answers;

  @override
  Widget build(BuildContext context) => Center(
    child: SingleChildScrollView(
      padding: const EdgeInsets.all(Space.l),
      child: Card(
        color: context.palette.surface,
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: Space.xl),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            spacing: Space.l,
            children: [
              header,
              Text(caption, style: context.textStyles.muted),
              strip,
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                child: Text(question, style: Theme.of(context).textTheme.titleLarge, textAlign: TextAlign.center),
              ),
              for (final answer in answers)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                  child: answer,
                ),
            ],
          ),
        ),
      ),
    ),
  );
}

/// A box on each of [items]' faces over a photo filling the space, labelled under it; a tap
/// on the box is [onTap]. Each box and its label are one semantics node.
class FaceBoxes<T> extends StatelessWidget {
  const FaceBoxes({super.key, required this.items, required this.face, required this.label, required this.onTap});

  final List<T> items;
  final Face Function(T item) face;
  final String Function(T item) label;
  final ValueChanged<T> onTap;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, box) {
      Widget place(T item) {
        final f = face(item);
        return Positioned(
          // Thousandths of the upright photo.
          left: f.x0 / 1000 * box.maxWidth,
          top: f.y0 / 1000 * box.maxHeight,
          width: (f.x1 - f.x0) / 1000 * box.maxWidth,
          height: (f.y1 - f.y0) / 1000 * box.maxHeight,
          child: _FaceBox(label: label(item), onTap: () => onTap(item)),
        );
      }

      return Stack(fit: StackFit.expand, children: [for (final item in items) place(item)]);
    },
  );
}

class _FaceBox extends StatelessWidget {
  const _FaceBox({required this.label, required this.onTap});

  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return MergeSemantics(
      child: Semantics(
        button: true,
        child: GestureDetector(
          onTap: onTap,
          behavior: HitTestBehavior.opaque,
          child: Stack(
            clipBehavior: Clip.none,
            children: [
              Positioned.fill(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    border: Border.all(color: palette.onMedia, width: 1.5),
                    borderRadius: BorderRadius.circular(Radii.s / 2),
                    boxShadow: Shadows.tight,
                  ),
                ),
              ),
              // Just under the box; taps reach the box itself.
              Positioned(
                left: 0,
                bottom: 0,
                child: FractionalTranslation(
                  translation: const Offset(0, 1),
                  child: Padding(
                    padding: const EdgeInsets.only(top: Space.xs),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: Space.xs, vertical: 1),
                      decoration: BoxDecoration(color: palette.scrim, borderRadius: BorderRadius.circular(Radii.s / 2)),
                      child: Text(
                        label,
                        maxLines: 1,
                        softWrap: false,
                        style: Theme.of(context).textTheme.labelMedium?.copyWith(color: palette.onMedia),
                      ),
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
