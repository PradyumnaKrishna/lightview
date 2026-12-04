// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/people_providers.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import '../../people/people_actions.dart';
import 'viewer_top_bar.dart';

class FaceMenu extends ConsumerWidget {
  const FaceMenu({super.key, required this.face, required this.faces, required this.faceRect});

  final FaceInItem face;
  final List<FaceInItem> faces;
  final Rect faceRect;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final name = face.name;
    final openable = face.personId != null && ref.watch(personProvider(face.personId!)) != null;
    Widget row(IconData icon, String label, VoidCallback? onTap, {Color? color}) => InkWell(
      onTap: onTap,
      child: ConstrainedBox(
        constraints: const BoxConstraints(minHeight: minTouchTarget),
        child: Opacity(
          opacity: onTap == null ? Opacities.disabled : 1,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: Space.l),
            child: Row(
              spacing: Space.m,
              children: [
                Icon(icon, size: IconSizes.compact, color: color ?? palette.muted),
                Text(label, style: text.bodyLarge?.copyWith(color: color)),
              ],
            ),
          ),
        ),
      ),
    );
    return CustomSingleChildLayout(
      delegate: _Below(faceRect, MediaQuery.paddingOf(context).top + ViewerTopBar.height),
      child: IntrinsicWidth(
        child: Material(
          color: palette.background,
          elevation: Elevations.floating,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(Radii.m)),
          clipBehavior: Clip.antiAlias,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (name != null)
                Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.xs),
                  child: Text(
                    name,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: text.labelLarge?.merge(context.textStyles.muted),
                  ),
                ),
              row(Icons.person_outline, context.l10n.commonOpen, openable ? () => openFace(context, face) : null),
              row(
                name == null ? Icons.person_add_alt : Icons.swap_horiz,
                name == null ? context.l10n.viewerAssign : context.l10n.viewerSomeoneElse,
                () => pickWhoIs(context, face, faces),
              ),
              const Divider(height: 1),
              row(
                Icons.remove_circle_outline,
                context.l10n.commonRemove,
                () => removeFace(context, face),
                color: palette.danger,
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Under [face], else above it, clear of the top bar (which ends at [top]); with room for
/// neither, beside it, and failing that at the page's bottom edge. Always inside the page.
class _Below extends SingleChildLayoutDelegate {
  const _Below(this.face, this.top);

  final Rect face;
  final double top;

  @override
  BoxConstraints getConstraintsForChild(BoxConstraints constraints) =>
      constraints.loosen().deflate(const EdgeInsets.all(Space.s));

  @override
  Offset getPositionForChild(Size size, Size child) {
    const gap = Space.xs;
    final below = face.bottom + gap;
    final above = face.top - gap - child.height;
    final lowest = size.height - Space.s - child.height;
    double clamp(double v, double low, double high) => high < low ? low : v.clamp(low, high);
    final centred = clamp(face.center.dx - child.width / 2, Space.s, size.width - Space.s - child.width);
    if (below <= lowest) return Offset(centred, below);
    if (above >= top) return Offset(centred, above);
    final beside = clamp(face.center.dy - child.height / 2, top, lowest);
    if (face.right + gap + child.width <= size.width - Space.s) return Offset(face.right + gap, beside);
    if (face.left - gap - child.width >= Space.s) return Offset(face.left - gap - child.width, beside);
    return Offset(centred, lowest);
  }

  @override
  bool shouldRelayout(_Below old) => old.face != face || old.top != top;
}
