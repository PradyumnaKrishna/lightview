// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/toast.dart';
import 'crypt_import.dart';

class NotShownEntry extends ConsumerStatefulWidget {
  const NotShownEntry({super.key, required this.folder});

  final LibraryOnlyFolder folder;

  @override
  ConsumerState<NotShownEntry> createState() => _NotShownEntryState();
}

class _NotShownEntryState extends ConsumerState<NotShownEntry> {
  bool _busy = false;

  Future<void> _show() async {
    setState(() => _busy = true);
    final folders = ref.read(libraryFoldersProvider.notifier);
    var result = await folders.show(widget.folder.key);
    if (result case ShowFolderResult.needsConfig || ShowFolderResult.configDoesNotFit when mounted) {
      if ((await importCrypt(context, ref)).isNotEmpty) result = await folders.show(widget.folder.key);
    }
    if (!mounted) return;
    setState(() => _busy = false);
    final l10n = context.l10n;
    final problem = switch (result) {
      ShowFolderResult.shown => null,
      ShowFolderResult.notFound => l10n.foldersNoLongerInLibrary,
      ShowFolderResult.needsConfig => l10n.foldersNeedsConfig,
      ShowFolderResult.configDoesNotFit => l10n.foldersConfigDoesNotFit,
    };
    if (problem != null) showToast(context, problem, kind: ToastKind.error);
  }

  @override
  Widget build(BuildContext context) => ListRow(
    icon: Icons.folder_outlined,
    title: widget.folder.name,
    trailing: AppButton(
      emphasis: ButtonEmphasis.plain,
      onPressed: _busy ? null : _show,
      label: context.l10n.foldersShowHere,
    ),
  );
}
