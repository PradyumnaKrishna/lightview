// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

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

/// What a screen reader says for a face shown without a name, where no person is meant.
const aFace = 'Face';

extension FaceBox on Face {
  /// Where the face is on its photo, in thousandths of the upright photo.
  Rect get box => Rect.fromLTRB(x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble());
}

enum FaceMark { none, picked, notThem, off, unknown }

/// A face with its [caption] under it, or none; without a caption a screen reader says
/// [label]. One semantics node, so a screen reader announces the face and can tap it.
/// A [selected] face is ringed, as one picked for the photo's actions.
class FaceTile extends StatelessWidget {
  const FaceTile({
    super.key,
    required this.face,
    required this.size,
    this.caption,
    this.label = aFace,
    this.mark = FaceMark.none,
    this.selected = false,
    this.onTap,
    this.onLongPress,
  });

  final Face face;
  final double size;
  final String? caption;
  final String label;
  final FaceMark mark;
  final bool selected;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final caption = this.caption;
    final ringed = selected || mark == FaceMark.picked || mark == FaceMark.notThem;
    final avatar = PersonFace(face: face, size: size, ringed: ringed);
    final marked = switch (mark) {
      FaceMark.none => avatar,
      FaceMark.picked || FaceMark.notThem => Stack(
        clipBehavior: Clip.none,
        children: [
          avatar,
          Positioned(
            right: 0,
            top: 0,
            child: _Badge(
              mark == FaceMark.picked ? Icons.check : Icons.close,
              size: size * 0.28,
              color: palette.accent,
              onColor: palette.onAccent,
            ),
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
            child: _Badge(
              Icons.question_mark,
              size: size * 0.28,
              color: palette.background,
              onColor: palette.text,
              edge: palette.divider,
            ),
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
    final pressable = onTap == null
        ? marked
        : Stack(
            clipBehavior: Clip.none,
            children: [
              marked,
              Positioned(
                left: 0,
                top: 0,
                width: size,
                height: size,
                child: Material(
                  type: MaterialType.transparency,
                  shape: const CircleBorder(),
                  clipBehavior: Clip.antiAlias,
                  child: InkWell(onTap: onTap, onLongPress: onLongPress, customBorder: const CircleBorder()),
                ),
              ),
            ],
          );
    final tile = Column(
      mainAxisSize: MainAxisSize.min,
      spacing: Space.xs,
      children: [
        pressable,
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
    final touchable = onTap == null
        ? tile
        : GestureDetector(behavior: HitTestBehavior.opaque, onTap: onTap, onLongPress: onLongPress, child: tile);
    return MergeSemantics(
      child: Semantics(
        button: onTap != null,
        selected: ringed || mark == FaceMark.off,
        label: caption == null ? label : null,
        child: touchable,
      ),
    );
  }
}

class _Badge extends StatelessWidget {
  const _Badge(this.icon, {required this.size, required this.color, required this.onColor, this.edge});

  final IconData icon;
  final double size;
  final Color color;
  final Color onColor;

  final Color? edge;

  @override
  Widget build(BuildContext context) => Container(
    width: size,
    height: size,
    decoration: BoxDecoration(
      color: color,
      shape: BoxShape.circle,
      border: edge == null ? Border.all(color: context.palette.background, width: 2) : Border.all(color: edge!),
    ),
    child: Icon(icon, size: size * 0.64, color: onColor),
  );
}

double _captionHeight(BuildContext context) => Space.xs + MediaQuery.textScalerOf(context).scale(20);

class FaceGrid<T> extends StatelessWidget {
  const FaceGrid({
    super.key,
    required this.items,
    required this.face,
    required this.onTap,
    this.caption,
    this.label = aFace,
    this.mark,
    this.maxSize,
    this.onLongPress,
  });

  final List<T> items;
  final Face Function(T item) face;
  final ValueChanged<T> onTap;
  final ValueChanged<T>? onLongPress;
  final double? maxSize;
  final String? Function(T item)? caption;
  final String label;
  final FaceMark Function(T item)? mark;

  @override
  Widget build(BuildContext context) {
    final captionHeight = caption == null ? 0.0 : _captionHeight(context);
    return SliverPadding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      sliver: SliverLayoutBuilder(
        builder: (context, constraints) {
          final maxSize = this.maxSize;
          final columns = maxSize == null ? 3 : max(2, (constraints.crossAxisExtent / maxSize).ceil());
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
                  onLongPress: switch (onLongPress) {
                    final hold? => () => hold(item),
                    null => null,
                  },
                ),
              );
            },
          );
        },
      ),
    );
  }
}

class FaceStrip<T> extends StatelessWidget {
  const FaceStrip({
    super.key,
    required this.items,
    required this.face,
    required this.size,
    this.caption,
    this.onTap,
    this.padding = EdgeInsets.zero,
  });

  final List<T> items;
  final Face Function(T item) face;
  final double size;
  final String? Function(T item)? caption;
  final ValueChanged<T>? onTap;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) {
    final onTap = this.onTap;
    final captioned = caption != null;
    return SizedBox(
      height: size + (captioned ? _captionHeight(context) : 0),
      child: ListView.separated(
        scrollDirection: Axis.horizontal,
        padding: padding,
        itemCount: items.length,
        separatorBuilder: (_, _) => SizedBox(width: captioned ? Space.l : Space.s),
        itemBuilder: (context, i) {
          final item = items[i];
          return Align(
            alignment: Alignment.topCenter,
            child: FaceTile(
              face: face(item),
              size: size,
              caption: caption?.call(item),
              label: captioned ? notNamedYet : aFace,
              onTap: onTap == null ? null : () => onTap(item),
            ),
          );
        },
      ),
    );
  }
}
