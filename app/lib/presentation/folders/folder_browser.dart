// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

class FolderBrowser extends StatelessWidget {
  const FolderBrowser({
    super.key,
    required this.crumbs,
    required this.folders,
    required this.onCrumb,
    required this.onOpen,
    required this.addLabel,
    required this.note,
    required this.onAdd,
  });

  final List<String> crumbs;
  final List<PickableFolder> folders;
  final ValueChanged<int> onCrumb;
  final ValueChanged<PickableFolder> onOpen;
  final String addLabel;

  final String? note;
  final VoidCallback? onAdd;

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.symmetric(horizontal: Space.s),
        child: Row(
          children: [
            for (final (i, name) in crumbs.indexed) ...[
              if (i > 0) const Icon(Icons.chevron_right, size: IconSizes.small),
              AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: i == crumbs.length - 1 ? null : () => onCrumb(i),
                label: name,
              ),
            ],
          ],
        ),
      ),
      Expanded(
        child: folders.isEmpty
            ? StateView.empty(icon: Icons.folder_outlined, title: context.l10n.foldersNoneInside)
            : ListView(
                children: [
                  for (final f in folders) ListRow(icon: Icons.folder_outlined, title: f.name, onTap: () => onOpen(f)),
                ],
              ),
      ),
      SafeArea(
        top: false,
        child: Padding(
          padding: const EdgeInsets.all(Space.l),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            spacing: Space.s,
            children: [
              if (note case final note?) Text(note, textAlign: TextAlign.center, style: context.textStyles.muted),
              AppButton(onPressed: onAdd, label: addLabel),
            ],
          ),
        ),
      ),
    ],
  );
}
