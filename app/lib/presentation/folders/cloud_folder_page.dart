// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import '../timeline/timeline_strings.dart';
import '../timeline/timeline_thumbnails.dart';
import '../timeline/timeline_view.dart';
import '../viewer/viewer_page.dart';
import 'folders_strings.dart';

class CloudFolderPage extends ConsumerWidget {
  const CloudFolderPage({super.key, required this.id, this.path = ''});

  /// Null when the link named none, which shows as a folder no longer in the library.
  final int? id;

  /// Below the library folder's root, as [Subfolder.path] has it; "" for the root.
  final String path;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = this.id;
    final folders = ref.watch(libraryFoldersProvider);
    final folder = folders.value?.where((f) => f.id == id).firstOrNull;
    final top = path.isEmpty;
    final at = (folderId: id ?? -1, path: path);
    final subfolders = id == null ? const AsyncData(<Subfolder>[]) : ref.watch(subfoldersProvider(at));
    // Whether this folder is hidden is its parent's to say; the library folder never is.
    final parent = (folderId: at.folderId, path: path.contains('/') ? path.substring(0, path.lastIndexOf('/')) : '');
    final self = top || id == null
        ? null
        : ref.watch(subfoldersProvider(parent)).value?.where((s) => s.path == path).firstOrNull;
    final hidden = self == null || self.shown
        ? null
        : self.everywhere
        ? 'Hidden on all devices'
        : 'Hidden on this phone';
    return PageScaffold(
      title: top ? folder?.name ?? '' : path.split('/').last,
      actions: [
        if (top && folder != null) ...[
          IconButton(
            icon: const Icon(Icons.edit_outlined),
            tooltip: 'Rename',
            onPressed: () => _rename(context, folder),
          ),
          PopupMenuButton<bool>(
            onSelected: (fromLibrary) => _remove(context, folder, fromLibrary: fromLibrary),
            itemBuilder: (_) => const [
              PopupMenuItem(value: false, child: Text('Remove from this phone')),
              PopupMenuItem(value: true, child: Text('Remove from library')),
            ],
          ),
        ],
      ],
      body: AsyncBody(
        values: [folders, subfolders],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref
          ..invalidate(libraryFoldersProvider)
          ..invalidate(subfoldersProvider(at)),
        builder: (context) => folder == null
            // Removed meanwhile, on this page or by a restore.
            ? const StateView.empty(icon: Icons.folder_off_outlined, title: 'This folder is no longer in your library')
            : CustomScrollView(
                slivers: [
                  SliverList.list(
                    children: [
                      for (final s in subfolders.requireValue)
                        _SubfolderTile(key: ValueKey(s.path), folderId: folder.id, subfolder: s),
                      if (top) _ThisFolder(folder: folder, divider: subfolders.requireValue.isNotEmpty),
                    ],
                  ),
                  _OwnPhotos(
                    scope: folderScope('${folder.id}:$path'),
                    hidden: hidden,
                    divider: top || subfolders.requireValue.isNotEmpty,
                  ),
                ],
              ),
      ),
    );
  }

  Future<void> _rename(BuildContext context, LibraryFolder folder) async {
    final container = ProviderScope.containerOf(context);
    final name = await askText(
      context,
      title: 'Rename folder',
      message: 'On all your devices. Drive keeps its own name.',
      action: 'Rename',
      initial: folder.name,
      // Limited without a counter: a folder's name is rarely near it.
      inputFormatters: [LengthLimitingTextInputFormatter(100)],
      textCapitalization: TextCapitalization.sentences,
    );
    if (name == null || name == folder.name) return;
    final renamed = await container.read(sourcesClientProvider).renameFolder(folder.id, name);
    container.invalidate(libraryFoldersProvider);
    if (!renamed && context.mounted) showToast(context, 'Couldn\'t rename this folder', kind: ToastKind.error);
  }

  Future<void> _remove(BuildContext context, LibraryFolder folder, {required bool fromLibrary}) async {
    final container = ProviderScope.containerOf(context);
    final sure = await confirm(
      context,
      title: fromLibrary ? 'Remove from library?' : 'Remove from this phone?',
      message: fromLibrary
          ? 'No device will show it. Favorites, albums and backups stay; Drive doesn\'t change.'
          : 'Your other devices keep it. Favorites, albums and backups stay.',
      action: 'Remove',
      destructive: true,
    );
    if (!sure) return;
    await container.read(sourcesClientProvider).removeFolder(folder.id, fromLibrary: fromLibrary);
    container
      ..invalidate(libraryFoldersProvider)
      ..invalidate(notShownFoldersProvider);
    if (context.mounted) context.pop();
  }
}

/// What this phone keeps of a library folder: the crypt config it reads through, its
/// files gone from Drive, and Reconnect.
class _ThisFolder extends ConsumerWidget {
  const _ThisFolder({required this.folder, required this.divider});

  final LibraryFolder folder;

  final bool divider;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        GroupTitle('This folder', divider: divider),
        // The one config the library keeps: the engine doesn't record one per folder.
        if (folder.encryption == Encryption.crypt)
          ListRow(
            icon: Icons.key_outlined,
            title: FoldersStrings.cryptConfig,
            subtitle: ref.watch(cryptRemoteProvider).value ?? FoldersStrings.noCrypt,
          ),
        if (folder.missing > 0)
          ListRow(
            icon: Icons.cloud_off_outlined,
            title: FoldersStrings.gone(folder.missing),
            trailing: Icon(Icons.chevron_right, color: context.palette.muted),
            onTap: () => context.push(Routes.gone(folderId: folder.id)),
          ),
        ListRow(
          icon: Icons.link,
          title: 'Reconnect',
          subtitle: 'If it moved in Drive. Its photos stay.',
          onTap: () => context.push(Routes.reconnectFolder(folder.id, folder.name)),
        ),
      ],
    );
  }
}

/// The photos directly in a folder ([scope]), newest first, as a plain grid: a folder holds
/// few enough that dates, the scrubber and selection would add nothing. A tile opens the
/// viewer within them. Nothing while there are none, unless the folder is [hidden].
class _OwnPhotos extends ConsumerWidget {
  const _OwnPhotos({required this.scope, required this.hidden, required this.divider});

  final Scope scope;

  /// Where the folder is hidden, said in place of its photos; null while shown.
  final String? hidden;

  /// Draws the divider above, when subfolders or This folder come before.
  final bool divider;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final muted = TextStyle(color: context.palette.muted);
    // A hidden folder's files are out of the library, so its scope is empty.
    if (hidden case final hidden?) {
      return SliverList.list(
        children: [
          GroupTitle('Photos', divider: divider),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Space.l),
            child: Text(hidden, style: muted),
          ),
        ],
      );
    }
    final index = ref.watch(libraryIndexProvider(scope)).value;
    if (index == null || index.itemCount == 0) return const SliverToBoxAdapter();
    final thisYear = DateTime.now().year;
    return SliverMainAxisGroup(
      slivers: [
        SliverToBoxAdapter(child: GroupTitle('Photos', divider: divider)),
        SliverGrid.builder(
          gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
            maxCrossAxisExtent: TimelineView.defaultTile,
            mainAxisSpacing: Space.gap,
            crossAxisSpacing: Space.gap,
          ),
          itemCount: index.itemCount,
          itemBuilder: (context, number) {
            final (day, at) = index.locate(number);
            final items = ref.watch(chunkProvider((scope, index.chunks[index.chunkOfDay[day]]))).value;
            final item = items?[index.days[day].day]?.elementAtOrNull(at);
            if (item == null) return ColoredBox(color: context.palette.placeholder);
            return LayoutBuilder(
              builder: (context, box) => MediaTile(
                image: tileThumbnail(item, box.maxWidth, MediaQuery.devicePixelRatioOf(context)),
                label: TimelineStrings.tile(
                  video: item.kind == MediaKind.video,
                  at: item.capturedAt,
                  thisYear: thisYear,
                ),
                video: item.kind == MediaKind.video,
                // A length not read yet (0) shows nothing rather than "0:00".
                duration: switch (item.duration) {
                  final d? when d > Duration.zero => TimelineStrings.duration(d),
                  _ => null,
                },
                favorite: item.isFavorite,
                heroTag: ViewerPage.heroTag(item.id),
                onTap: () => context.push(Routes.viewerOf(item.id, number, scope)),
              ),
            );
          },
        ),
      ],
    );
  }
}

/// A folder with its tick: shown, or hidden here or on every device, filled in part while
/// shown with a folder somewhere inside it hidden. Tapping the tick moves only this
/// folder's own: a shown folder (filled or in part) hides, asking first whether on this
/// phone or on all devices when it can be either; a hidden one shows, everywhere. The tick
/// moves at once and takes no tap until the engine answers; if that fails, it goes back and
/// says so. A folder holding anything, folders or files, opens its page; an empty one only
/// ticks.
class _SubfolderTile extends ConsumerStatefulWidget {
  const _SubfolderTile({super.key, required this.folderId, required this.subfolder});

  final int folderId;
  final Subfolder subfolder;

  @override
  ConsumerState<_SubfolderTile> createState() => _SubfolderTileState();
}

class _SubfolderTileState extends ConsumerState<_SubfolderTile> {
  /// The tick asked for, shown until the subfolders load again with it; null shows theirs.
  bool? _asked;
  bool _busy = false;

  @override
  void didUpdateWidget(_SubfolderTile old) {
    super.didUpdateWidget(old);
    if (widget.subfolder != old.subfolder) _asked = null;
  }

  Future<void> _show(bool shown) async {
    var everywhere = false;
    if (!shown && widget.subfolder.byId) {
      final where = await showDialog<bool>(
        context: context,
        builder: (context) => SimpleDialog(
          title: const Text('Hide this folder'),
          children: [
            SimpleDialogOption(onPressed: () => Navigator.pop(context, false), child: const Text('On this phone')),
            SimpleDialogOption(onPressed: () => Navigator.pop(context, true), child: const Text('On all devices')),
          ],
        ),
      );
      if (where == null || !mounted) return;
      everywhere = where;
    }
    setState(() {
      _asked = shown;
      _busy = true;
    });
    final container = ProviderScope.containerOf(context);
    try {
      await ref
          .read(sourcesClientProvider)
          .showSubfolder(widget.folderId, widget.subfolder.path, shown: shown, everywhere: everywhere);
    } on PlatformException {
      if (!mounted) return;
      setState(() {
        _asked = null;
        _busy = false;
      });
      showToast(context, shown ? 'Couldn\'t show this folder' : 'Couldn\'t hide this folder', kind: ToastKind.error);
      return;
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
    final contents = [
      FoldersStrings.contents(photos: s.photos, videos: s.videos, folders: s.folders),
      if (s.everywhere && _asked == null) 'Hidden on all devices',
    ].where((part) => part.isNotEmpty).join(' · ');
    final open = s.folders + s.photos + s.videos > 0
        ? () => context.push(Routes.cloudSubfolder(widget.folderId, s.path))
        : null;
    return ListTile(
      contentPadding: const EdgeInsets.only(left: Space.xs, right: Space.l),
      leading: Checkbox(
        tristate: true,
        // Shown with a hidden folder inside: the square fill other apps use.
        value: shown ? (s.hiddenBelow ? null : true) : false,
        onChanged: _busy ? null : (_) => _show(!shown),
      ),
      title: Text(s.name),
      subtitle: contents.isEmpty ? null : Text(contents, style: TextStyle(color: context.palette.muted)),
      trailing: open == null ? null : Icon(Icons.chevron_right, color: context.palette.muted),
      onTap: open ?? (_busy ? null : () => _show(!shown)),
    );
  }
}
