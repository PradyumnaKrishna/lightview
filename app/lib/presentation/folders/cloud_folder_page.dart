// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../providers/sync_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'folders_text.dart';
import 'own_photos_section.dart';
import 'phone_folder_tile.dart';
import 'subfolder_tile.dart';

class CloudFolderPage extends ConsumerStatefulWidget {
  const CloudFolderPage({super.key, required this.id, this.path = ''});

  /// Null when the link named none, which shows as a folder no longer in the library.
  final int? id;

  /// "" for the library folder's root.
  final String path;

  @override
  ConsumerState<CloudFolderPage> createState() => _CloudFolderPageState();
}

class _CloudFolderPageState extends ConsumerState<CloudFolderPage> {
  /// Ticking which of the phone's folders show in the timeline.
  bool _choosing = false;

  /// Optimistic visibility for the app-bar Hide/Show button inside a phone folder.
  bool? _askedShown;
  bool _togglingShown = false;

  @override
  Widget build(BuildContext context) {
    final CloudFolderPage(:id, :path) = widget;
    final l10n = context.l10n;
    final folders = ref.watch(libraryFoldersProvider);
    final folder = folders.value?.where((f) => f.id == id).firstOrNull;
    final top = path.isEmpty;
    final at = (folderId: id ?? -1, path: path);
    final subfolders = id == null ? const AsyncData(<Subfolder>[]) : ref.watch(subfoldersProvider(at));
    final phone = folder?.onPhone ?? false;
    // The phone's folders are one flat list under its root.
    final parent = (
      folderId: at.folderId,
      path: !phone && path.contains('/') ? path.substring(0, path.lastIndexOf('/')) : '',
    );
    final self = top || id == null
        ? null
        : ref.watch(subfoldersProvider(parent)).value?.where((s) => s.path == path).firstOrNull;
    if (!_togglingShown && _askedShown != null && self?.shown == _askedShown) _askedShown = null;
    final selfShown = _askedShown ?? self?.shown ?? true;
    final hidden = self == null || selfShown
        ? null
        : self.everywhere
        ? l10n.foldersHiddenEverywhere
        : l10n.foldersHiddenHere;
    return PageScaffold(
      title: top ? (folder == null ? '' : folderName(l10n, folder)) : path.split('/').last,
      actions: [
        if (_choosing)
          AppButton(
            emphasis: ButtonEmphasis.plain,
            onPressed: () => setState(() => _choosing = false),
            label: l10n.commonDone,
          )
        else if (top && phone)
          IconButton(
            icon: const Icon(Icons.checklist),
            tooltip: l10n.foldersChoose,
            onPressed: () => setState(() => _choosing = true),
          ),
        if (!top && phone && self != null)
          IconButton(
            icon: Icon(selfShown ? Icons.visibility_off_outlined : Icons.visibility_outlined),
            tooltip: selfShown ? l10n.foldersHideTitle : l10n.foldersShowHere,
            onPressed: _togglingShown ? null : () => _togglePhoneFolder(at.folderId, path, !selfShown),
          ),
        if (top && folder != null && folder.onPhone && !_choosing)
          IconButton(
            icon: const Icon(Icons.delete_outline),
            tooltip: l10n.commonRemove,
            onPressed: () => _removePhone(folder),
          ),
        if (top && folder != null && !folder.onPhone) ...[
          IconButton(
            icon: const Icon(Icons.edit_outlined),
            tooltip: l10n.foldersRename,
            onPressed: () => _rename(folder),
          ),
        ],
      ],
      body: AsyncBody(
        values: [folders, subfolders],
        onRetry: () => ref
          ..invalidate(libraryFoldersProvider)
          ..invalidate(subfoldersProvider(at)),
        builder: (context) => folder == null
            ? StateView.empty(icon: Icons.folder_off_outlined, title: l10n.foldersNoLongerInLibrary)
            : phone
            ? CustomScrollView(
                slivers: [
                  if (top)
                    SliverPadding(
                      padding: const EdgeInsets.all(Space.l),
                      sliver: SliverGrid.builder(
                        gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
                          maxCrossAxisExtent: 180,
                          mainAxisSpacing: Space.l,
                          crossAxisSpacing: Space.m,
                          childAspectRatio: 0.78,
                        ),
                        itemCount: subfolders.requireValue.length,
                        itemBuilder: (context, i) {
                          final s = subfolders.requireValue[i];
                          return PhoneFolderTile(
                            key: ValueKey(s.path),
                            folderId: folder.id,
                            folder: s,
                            choosing: _choosing,
                          );
                        },
                      ),
                    ),
                  if (!top)
                    OwnPhotosSection(
                      scope: FolderScope(folder.id, path),
                      hidden: hidden,
                      divider: false,
                      titled: false,
                    ),
                ],
              )
            : CustomScrollView(
                slivers: [
                  SliverList.list(
                    children: [
                      for (final s in subfolders.requireValue)
                        SubfolderTile(key: ValueKey(s.path), folderId: folder.id, subfolder: s),
                      if (top)
                        _ThisFolder(
                          folder: folder,
                          divider: subfolders.requireValue.isNotEmpty,
                          synced: ref.watch(syncStatusProvider.select((s) => s.value?.on ?? false)),
                          onRemove: (fromLibrary, synced) => _remove(folder, fromLibrary: fromLibrary, synced: synced),
                        ),
                    ],
                  ),
                  OwnPhotosSection(
                    scope: FolderScope(folder.id, path),
                    hidden: hidden,
                    divider: top || subfolders.requireValue.isNotEmpty,
                  ),
                ],
              ),
      ),
    );
  }

  Future<void> _togglePhoneFolder(int folderId, String path, bool shown) async {
    final l10n = context.l10n;
    setState(() {
      _askedShown = shown;
      _togglingShown = true;
    });
    final ShowSubfolderResult result;
    try {
      result = await ref.read(libraryFoldersProvider.notifier).showSubfolder(folderId, path, shown: shown);
    } on PlatformException {
      if (!mounted) return;
      setState(() {
        _askedShown = null;
        _togglingShown = false;
      });
      showToast(context, shown ? l10n.foldersCouldntShow : l10n.foldersCouldntHide, kind: ToastKind.error);
      return;
    }
    if (!mounted) return;
    if (result != ShowSubfolderResult.done) {
      showToast(
        context,
        result == ShowSubfolderResult.notFound ? l10n.foldersRemovedFromLibrary : l10n.foldersNoLongerInDrive,
        kind: ToastKind.error,
      );
      setState(() {
        _askedShown = null;
        _togglingShown = false;
      });
      return;
    }
    setState(() => _togglingShown = false);
  }

  Future<void> _removePhone(LibraryFolder folder) async {
    final folders = ref.read(libraryFoldersProvider.notifier);
    final l10n = context.l10n;
    final sure = await confirm(
      context,
      title: l10n.phoneRemoveTitle,
      message: l10n.phoneRemoveMessage,
      action: l10n.commonRemove,
      destructive: true,
    );
    if (!sure) return;
    await folders.remove(folder.id, fromLibrary: true);
    if (mounted) context.pop();
  }

  Future<void> _rename(LibraryFolder folder) async {
    final folders = ref.read(libraryFoldersProvider.notifier);
    final l10n = context.l10n;
    final name = await askText(
      context,
      title: l10n.foldersRenameTitle,
      message: l10n.foldersRenameMessage,
      action: l10n.foldersRename,
      initial: folder.name,
      inputFormatters: [LengthLimitingTextInputFormatter(100)],
      textCapitalization: TextCapitalization.sentences,
    );
    if (name == null || name == folder.name) return;
    final renamed = await folders.rename(folder.id, name);
    if (!mounted) return;
    switch (renamed) {
      case RenameFolderResult.renamed:
        break;
      case RenameFolderResult.notFound:
        showToast(context, l10n.foldersRenameFailed, kind: ToastKind.error);
      case RenameFolderResult.invalidName:
        showToast(context, l10n.foldersNameLength, kind: ToastKind.error);
    }
  }

  Future<void> _remove(LibraryFolder folder, {required bool fromLibrary, required bool synced}) async {
    final folders = ref.read(libraryFoldersProvider.notifier);
    final l10n = context.l10n;
    final sure = await confirm(
      context,
      title: !synced
          ? l10n.foldersRemoveTitle
          : fromLibrary
          ? l10n.foldersRemoveFromLibraryTitle
          : l10n.foldersRemoveHereTitle,
      message: !synced
          ? l10n.foldersRemoveMessage
          : fromLibrary
          ? l10n.foldersRemoveFromLibraryMessage
          : l10n.foldersRemoveHereMessage,
      action: l10n.commonRemove,
      destructive: true,
    );
    if (!sure) return;
    await folders.remove(folder.id, fromLibrary: fromLibrary);
    if (mounted) context.pop();
  }
}

class _ThisFolder extends StatelessWidget {
  const _ThisFolder({required this.folder, required this.divider, required this.synced, required this.onRemove});

  final LibraryFolder folder;

  final bool divider;

  /// Without sync this phone is the whole library, so one removal covers both.
  final bool synced;

  /// With the sync state the rows were built for, so the dialog's wording matches the row tapped.
  final void Function(bool fromLibrary, bool synced) onRemove;

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        GroupTitle(l10n.foldersThisFolder, divider: divider),
        if (folder.missing > 0)
          ListRow(
            title: l10n.foldersGoneCount(folder.missing),
            onTap: () => context.push(Routes.gone(folderId: folder.id)),
          ),
        if (!folder.onPhone)
          ListRow(
            title: l10n.foldersReconnect,
            subtitle: l10n.foldersReconnectHint,
            onTap: () => context.push(Routes.reconnectFolder(folder.id, folder.name)),
          ),
        if (!folder.onPhone && synced)
          ListRow(title: l10n.foldersRemoveHere, destructive: true, onTap: () => onRemove(false, synced)),
        if (!folder.onPhone)
          ListRow(
            title: synced ? l10n.foldersRemoveFromLibrary : l10n.foldersRemove,
            destructive: true,
            onTap: () => onRemove(true, synced),
          ),
      ],
    );
  }
}
