// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// One tile of the Library's grid: an icon, a [label] and an optional [detail]. With no
/// [onTap] it is muted, for a page still to come.
class LibraryTile extends StatelessWidget {
  const LibraryTile({super.key, required this.icon, required this.label, this.detail, required this.onTap});

  final IconData icon;
  final String label;
  final String? detail;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final detail = this.detail;
    return Semantics(
      button: true,
      enabled: onTap != null,
      child: Opacity(
        opacity: onTap == null ? 0.38 : 1,
        child: Material(
          color: palette.raised,
          borderRadius: BorderRadius.circular(Radii.m),
          clipBehavior: Clip.antiAlias,
          child: InkWell(
            onTap: onTap,
            child: Padding(
              padding: const EdgeInsets.all(Space.l),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisAlignment: MainAxisAlignment.end,
                children: [
                  Icon(icon, size: IconSizes.regular, color: palette.accent),
                  const SizedBox(height: Space.s),
                  Text(label, style: text.titleSmall, maxLines: 1, overflow: TextOverflow.ellipsis),
                  if (detail != null)
                    Text(
                      detail,
                      style: text.bodySmall?.copyWith(color: palette.muted),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
