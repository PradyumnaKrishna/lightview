// SPDX-License-Identifier: GPL-3.0-or-later

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/faces.dart';
import '../../../ui/components/section_header.dart';
import '../../../ui/tokens.dart';

/// [onOpen] gets null for "+N".
class DetailsPeople extends ConsumerWidget {
  const DetailsPeople({super.key, required this.itemId, required this.onOpen});

  final String itemId;
  final ValueChanged<FaceInItem?> onOpen;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final found = [...?ref.watch(itemFacesProvider(itemId))?.where((f) => !f.atBack)];
    if (found.isEmpty) return const SizedBox.shrink();
    final named = [
      for (final f in found)
        if (f.name != null) f,
    ];
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          SectionHeader(context.l10n.viewerPeople, padding: EdgeInsets.zero),
          FaceRow(
            items: named,
            hidden: found.length - named.length,
            size: FaceSizes.detail,
            tile: (f) => FaceTile(face: f.face, size: FaceSizes.detail, caption: f.name, onTap: () => onOpen(f)),
            more: (more) => MoreFaces(
              more: more,
              size: FaceSizes.detail,
              caption: context.l10n.commonMore,
              label: context.l10n.viewerMoreFaces(more),
              onTap: () => onOpen(null),
            ),
          ),
        ],
      ),
    );
  }
}
