// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'folders_text.dart';

class SubfolderTile extends ConsumerStatefulWidget {
  const SubfolderTile({super.key, required this.folderId, required this.subfolder});

  final int folderId;
  final Subfolder subfolder;

  @override
  ConsumerState<SubfolderTile> createState() => _SubfolderTileState();
}

class _SubfolderTileState extends ConsumerState<SubfolderTile> {
  /// The tick asked for, shown until the subfolders load again with it; null shows theirs.
  bool? _asked;
  bool _busy = false;

  @override
  void didUpdateWidget(SubfolderTile old) {
    super.didUpdateWidget(old);
    if (widget.subfolder != old.subfolder) _asked = null;
  }

  Future<void> _show(bool shown) async {
    var everywhere = false;
    final l10n = context.l10n;
    if (!shown && widget.subfolder.byId) {
      final where = await chooseOne(
        context,
        title: l10n.foldersHideTitle,
        options: const [false, true],
        plain: true,
        label: (everywhere) => everywhere ? l10n.foldersOnAllDevices : l10n.foldersOnThisPhone,
      );
      if (where == null || !mounted) return;
      everywhere = where;
    }
    setState(() {
      _asked = shown;
      _busy = true;
    });
    final container = ProviderScope.containerOf(context);
    final ShowSubfolderResult result;
    try {
      result = await ref
          .read(sourcesClientProvider)
          .showSubfolder(widget.folderId, widget.subfolder.path, shown: shown, everywhere: everywhere);
    } on PlatformException {
      if (!mounted) return;
      setState(() {
        _asked = null;
        _busy = false;
      });
      showToast(context, shown ? l10n.foldersCouldntShow : l10n.foldersCouldntHide, kind: ToastKind.error);
      return;
    }
    // Gone since it was listed: nothing changed, and the listings below drop it.
    if (result != ShowSubfolderResult.done && mounted) {
      setState(() => _asked = null);
      showToast(
        context,
        result == ShowSubfolderResult.notFound ? l10n.foldersRemovedFromLibrary : l10n.foldersNoLongerInDrive,
        kind: ToastKind.error,
      );
    }
    // Every listing, as the folders above it fill in part or in full; the library's
    // grids follow on their own: the change moves the library generation.
    container
      ..invalidate(subfoldersProvider)
      ..invalidate(libraryFoldersProvider);
    if (mounted) setState(() => _busy = false);
  }

  @override
  Widget build(BuildContext context) {
    final s = widget.subfolder;
    final shown = _asked ?? s.shown;
    final l10n = context.l10n;
    final contents = [
      folderContentsText(l10n, photos: s.photos, videos: s.videos, folders: s.folders),
      if (s.everywhere && _asked == null) l10n.foldersHiddenEverywhere,
    ].where((part) => part.isNotEmpty).join(' · ');
    final open = s.folders + s.photos + s.videos > 0
        ? () => context.push(Routes.cloudSubfolder(widget.folderId, s.path))
        : null;
    return ListTile(
      contentPadding: const EdgeInsets.only(left: Space.xs, right: Space.l),
      leading: Checkbox(
        tristate: true,
        // Shown with a hidden folder inside.
        value: shown ? (s.hiddenBelow ? null : true) : false,
        onChanged: _busy ? null : (_) => _show(!shown),
      ),
      title: Text(s.name),
      subtitle: contents.isEmpty ? null : Text(contents, style: context.textStyles.muted),
      trailing: open == null ? null : Icon(Icons.chevron_right, color: context.palette.muted),
      onTap: open ?? (_busy ? null : () => _show(!shown)),
    );
  }
}
