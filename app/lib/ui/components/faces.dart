// SPDX-License-Identifier: GPL-3.0-or-later

import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../face_avatar.dart';
import '../palette.dart';
import '../tokens.dart';
import 'corner_badge.dart';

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

enum FaceMark { none, picked, notThem, off, unknown }

/// One semantics node, so a screen reader announces the face and can tap it.
class FaceTile extends StatelessWidget {
  const FaceTile({
    super.key,
    required this.face,
    required this.size,
    this.caption,
    this.label,
    this.mark = FaceMark.none,
    this.selected = false,
    this.onTap,
    this.onLongPress,
  });

  final Face face;
  final double size;
  final String? caption;
  final String? label;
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
            child: CornerBadge(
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
            child: CornerBadge(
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
          CornerBadge(Icons.visibility_off_outlined, size: size * 0.4, color: palette.scrim, onColor: palette.onMedia),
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
        label: caption == null ? label ?? context.l10n.peopleFace : null,
        child: touchable,
      ),
    );
  }
}

/// The cell after a row of faces that opens the rest: an arrow, with "More" under it as a [FaceTile] has its caption.
class MoreFaces extends StatelessWidget {
  const MoreFaces({super.key, required this.size, required this.label, required this.onTap});

  final double size;
  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Semantics(
      button: true,
      container: true,
      label: label,
      onTap: onTap,
      excludeSemantics: true,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          spacing: Space.xs,
          children: [
            Material(
              color: context.palette.raised,
              shape: const CircleBorder(),
              clipBehavior: Clip.antiAlias,
              child: InkWell(
                onTap: onTap,
                customBorder: const CircleBorder(),
                child: SizedBox.square(
                  dimension: size,
                  child: Icon(Icons.arrow_forward, color: context.palette.text),
                ),
              ),
            ),
            SizedBox(
              width: size,
              child: Text(
                context.l10n.commonMore,
                textAlign: TextAlign.center,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: text.bodyMedium,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Up to three faces, each overlapping the one before, edged in [edge] so they stay apart.
class FaceStack extends StatelessWidget {
  const FaceStack({super.key, required this.faces, required this.size, required this.edge});

  final List<Face> faces;
  final double size;
  final Color edge;

  static const _edge = 1.5;

  @override
  Widget build(BuildContext context) {
    final shown = faces.take(3).toList();
    final step = size * 0.6;
    return SizedBox(
      width: size + step * (shown.length - 1),
      height: size,
      child: Stack(
        children: [
          for (final (i, f) in shown.indexed)
            Positioned(
              left: i * step,
              child: Container(
                padding: const EdgeInsets.all(_edge),
                decoration: BoxDecoration(color: edge, shape: BoxShape.circle),
                child: PersonFace(face: f, size: size - 2 * _edge),
              ),
            ),
        ],
      ),
    );
  }
}

double _captionHeight(BuildContext context) => Space.xs + MediaQuery.textScalerOf(context).scale(20);

class FaceGrid<T> extends StatelessWidget {
  const FaceGrid({
    super.key,
    required this.items,
    required this.face,
    required this.onTap,
    this.caption,
    this.label,
    this.mark,
    this.maxSize = FaceSizes.grid,
    this.onLongPress,
  });

  final List<T> items;
  final Face Function(T item) face;
  final ValueChanged<T> onTap;
  final ValueChanged<T>? onLongPress;

  /// Fits as many columns as cells of at most this size, so wider screens show more faces.
  final double maxSize;
  final String? Function(T item)? caption;
  final String? label;
  final FaceMark Function(T item)? mark;

  @override
  Widget build(BuildContext context) {
    final captionHeight = caption == null ? 0.0 : _captionHeight(context);
    return SliverPadding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      sliver: SliverLayoutBuilder(
        builder: (context, constraints) {
          final columns = max(2, (constraints.crossAxisExtent / maxSize).ceil());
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
    this.mark,
    this.onTap,
    this.more,
    this.padding = EdgeInsets.zero,
  });

  final List<T> items;
  final Face Function(T item) face;
  final double size;
  final String? Function(T item)? caption;
  final FaceMark Function(T item)? mark;
  final ValueChanged<T>? onTap;

  /// After the first [most], when not all fit.
  final Widget? more;
  final EdgeInsets padding;

  static const most = 7;

  /// How wide a captioned strip of [count] faces is.
  static double widthOf(int count, double size) => count * (size + Space.l) - Space.l;

  @override
  Widget build(BuildContext context) {
    final onTap = this.onTap;
    final captioned = caption != null;
    return SizedBox(
      height: size + (captioned ? _captionHeight(context) : 0),
      child: LayoutBuilder(
        builder: (context, space) {
          final cut =
              more != null && items.length > most && widthOf(items.length, size) > space.maxWidth - padding.horizontal;
          final shown = cut ? most : items.length;
          return ListView.separated(
            scrollDirection: Axis.horizontal,
            padding: padding,
            itemCount: shown + (cut ? 1 : 0),
            separatorBuilder: (_, _) => SizedBox(width: captioned ? Space.l : Space.s),
            itemBuilder: (context, i) {
              if (i == shown) return Align(alignment: Alignment.topCenter, child: more);
              final item = items[i];
              return Align(
                alignment: Alignment.topCenter,
                child: FaceTile(
                  face: face(item),
                  size: size,
                  caption: caption?.call(item),
                  label: captioned ? context.l10n.peopleNotNamedYet : context.l10n.peopleFace,
                  mark: mark?.call(item) ?? FaceMark.none,
                  onTap: onTap == null ? null : () => onTap(item),
                ),
              );
            },
          );
        },
      ),
    );
  }
}

/// Steady-height stand-in for [FaceStrip] while people are still arriving, so the page below never jumps.
class FaceStripPlaceholder extends StatelessWidget {
  const FaceStripPlaceholder({
    super.key,
    required this.size,
    this.captioned = false,
    this.count = 5,
    this.padding = EdgeInsets.zero,
  });

  final double size;
  final bool captioned;
  final int count;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) => ExcludeSemantics(
    child: SizedBox(
      height: size + (captioned ? _captionHeight(context) : 0),
      child: ListView.separated(
        physics: const NeverScrollableScrollPhysics(),
        scrollDirection: Axis.horizontal,
        padding: padding,
        itemCount: count,
        separatorBuilder: (_, _) => SizedBox(width: captioned ? Space.l : Space.s),
        itemBuilder: (_, _) => Align(
          alignment: Alignment.topCenter,
          child: FaceAvatar(path: null, size: size),
        ),
      ),
    ),
  );
}

/// As many of [items] as fit in one row of [size] faces; when some are left out, the last cell
/// is [more] with how many. [hidden] counts others that only that cell stands for.
class FaceRow<T> extends StatelessWidget {
  const FaceRow({
    super.key,
    required this.items,
    required this.size,
    required this.tile,
    required this.more,
    this.hidden = 0,
  });

  final List<T> items;
  final double size;
  final Widget Function(T item) tile;
  final Widget Function(int more) more;
  final int hidden;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, space) {
      final fit = max<int>(1, ((space.maxWidth + Space.m) / (size + Space.m)).floor());
      final shown = items.length + (hidden > 0 ? 1 : 0) <= fit ? items.length : fit - 1;
      final left = items.length + hidden - shown;
      return Wrap(
        spacing: Space.m,
        runSpacing: Space.m,
        children: [for (final item in items.take(shown)) tile(item), if (left > 0) more(left)],
      );
    },
  );
}
