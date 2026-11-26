// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/people_providers.dart';
import '../../ui/face_avatar.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'people_text.dart';

class PersonFace extends ConsumerWidget {
  const PersonFace({super.key, required this.face, required this.size, this.ringed = false});

  final Face face;
  final double size;
  final bool ringed;

  @override
  Widget build(BuildContext context, WidgetRef ref) =>
      FaceAvatar(path: ref.watch(faceImageProvider(face)).value, size: size, ringed: ringed);
}

extension FaceBox on Face {
  /// Where the face is on its photo, in thousandths of the upright photo.
  Rect get box => Rect.fromLTRB(x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble());
}

/// How a face among others is marked: [picked] ringed and ticked, [off] faded under a crossed-out
/// eye (hidden, or not the person), [unknown] with a "?" (no one yet; not a tap target).
enum FaceMark { none, picked, off, unknown }

/// A face with its [caption] under it, or none; without a caption a screen reader says
/// [label]. One semantics node, so a screen reader announces the face and can tap it.
/// [onHold] is told when a touch holds the face (true) and when it lets go (false).
class FaceTile extends StatelessWidget {
  const FaceTile({
    super.key,
    required this.face,
    required this.size,
    this.caption,
    this.label = aFace,
    this.mark = FaceMark.none,
    this.onTap,
    this.onHold,
  });

  final Face face;
  final double size;
  final String? caption;
  final String label;
  final FaceMark mark;
  final VoidCallback? onTap;
  final ValueChanged<bool>? onHold;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final caption = this.caption;
    final avatar = PersonFace(face: face, size: size, ringed: mark == FaceMark.picked);
    final marked = switch (mark) {
      FaceMark.none => avatar,
      FaceMark.picked => Stack(
        clipBehavior: Clip.none,
        children: [
          avatar,
          Positioned(
            right: 0,
            top: 0,
            child: _Badge(Icons.check, size: size * 0.28, color: palette.accent, onColor: palette.onAccent),
          ),
        ],
      ),
      FaceMark.unknown => Stack(
        clipBehavior: Clip.none,
        children: [
          avatar,
          Positioned(
            right: 0,
            top: 0,
            child: _Badge(Icons.question_mark, size: size * 0.28, color: palette.muted, onColor: palette.background),
          ),
        ],
      ),
      FaceMark.off => Stack(
        alignment: Alignment.center,
        children: [
          Opacity(opacity: Opacities.disabled, child: avatar),
          _Badge(Icons.visibility_off_outlined, size: size * 0.4, color: palette.scrim, onColor: palette.onMedia),
        ],
      ),
    };
    final tile = Column(
      mainAxisSize: MainAxisSize.min,
      spacing: Space.xs,
      children: [
        marked,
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
    final onHold = this.onHold;
    final touchable = onTap == null
        ? tile
        : InkWell(onTap: onTap, borderRadius: BorderRadius.circular(Radii.m), child: tile);
    return MergeSemantics(
      child: Semantics(
        button: onTap != null,
        selected: mark == FaceMark.picked || mark == FaceMark.off,
        label: caption == null ? label : null,
        child: onHold == null
            ? touchable
            : GestureDetector(
                onLongPressStart: (_) => onHold(true),
                onLongPressEnd: (_) => onHold(false),
                onLongPressCancel: () => onHold(false),
                child: touchable,
              ),
      ),
    );
  }
}

/// The round mark on a face: [icon] in [onColor] on [color], edged in the page's colour.
class _Badge extends StatelessWidget {
  const _Badge(this.icon, {required this.size, required this.color, required this.onColor});

  final IconData icon;
  final double size;
  final Color color;
  final Color onColor;

  @override
  Widget build(BuildContext context) => Container(
    width: size,
    height: size,
    decoration: BoxDecoration(
      color: color,
      shape: BoxShape.circle,
      border: Border.all(color: context.palette.background, width: 2),
    ),
    child: Icon(icon, size: size * 0.64, color: onColor),
  );
}

double _captionHeight(BuildContext context) => Space.xs + MediaQuery.textScalerOf(context).scale(20);

/// [items]' faces [columns] across, as a sliver: People, Hide people, Merge, Choose cover,
/// Review's Some of them. With [caption], every cell keeps a caption's room.
class FaceGrid<T> extends StatelessWidget {
  const FaceGrid({
    super.key,
    required this.items,
    required this.face,
    required this.onTap,
    this.caption,
    this.label = aFace,
    this.mark,
    this.onHold,
    this.columns = 3,
  });

  final List<T> items;
  final Face Function(T item) face;
  final ValueChanged<T> onTap;
  final String? Function(T item)? caption;
  final String label;
  final FaceMark Function(T item)? mark;
  final void Function(T item, bool held)? onHold;
  final int columns;

  @override
  Widget build(BuildContext context) {
    final onHold = this.onHold;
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
                  onHold: onHold == null ? null : (held) => onHold(item, held),
                ),
              );
            },
          );
        },
      ),
    );
  }
}

/// [items]' faces in a row that scrolls sideways, built as they show: Review, the details
/// sheet, Search and the Library tile. With [caption], each face is named under it ("Not named
/// yet" for a screen reader when it has none) and the row keeps a caption's room. [end] closes
/// the row.
class FaceStrip<T> extends StatelessWidget {
  const FaceStrip({
    super.key,
    required this.items,
    required this.face,
    required this.size,
    this.caption,
    this.onTap,
    this.onHold,
    this.padding = EdgeInsets.zero,
    this.end,
  });

  final List<T> items;
  final Face Function(T item) face;
  final double size;
  final String? Function(T item)? caption;
  final ValueChanged<T>? onTap;
  final void Function(T item, bool held)? onHold;
  final EdgeInsets padding;
  final Widget? end;

  @override
  Widget build(BuildContext context) {
    final onTap = this.onTap;
    final onHold = this.onHold;
    final captioned = caption != null;
    return SizedBox(
      height: size + (captioned ? _captionHeight(context) : 0),
      child: ListView.separated(
        scrollDirection: Axis.horizontal,
        padding: padding,
        itemCount: items.length + (end == null ? 0 : 1),
        separatorBuilder: (_, _) => SizedBox(width: captioned ? Space.l : Space.s),
        itemBuilder: (context, i) {
          if (i == items.length) return Align(alignment: Alignment.topCenter, child: end);
          final item = items[i];
          return Align(
            alignment: Alignment.topCenter,
            child: FaceTile(
              face: face(item),
              size: size,
              caption: caption?.call(item),
              label: captioned ? notNamedYet : aFace,
              onTap: onTap == null ? null : () => onTap(item),
              onHold: onHold == null ? null : (held) => onHold(item, held),
            ),
          );
        },
      ),
    );
  }
}
