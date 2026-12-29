// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../providers/settings_providers.dart';
import '../../providers/sync_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/action_pill.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/pinch_zoom.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../ask_mobile_data.dart';
import 'crypt_import.dart';
import 'folder_info.dart';
import 'folder_tile.dart';
import 'folders_text.dart';
import 'own_photos_section.dart';
import 'sign_in.dart';

/// A library folder or one inside it: its folders as tiles, then its own photos, with what can be done in a pill.
/// The phone's folders are one flat list, so its root has tiles alone and each of them photos alone. Only the root
/// of a Drive folder has the pill standing; anywhere else it comes with a selection, which a long press starts.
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
  /// The paths ticked, at least one; null while not selecting.
  Set<String>? _selected;

  /// While hiding or showing runs, so a second tap doesn't ask twice.
  bool _busy = false;

  void _toggle(String path) => setState(() {
    final selected = {...?_selected};
    if (!selected.remove(path)) selected.add(path);
    _selected = selected.isEmpty ? null : selected;
  });

  /// Asked by a pinch, shown until the settings come back with it.
  int? _pinched;

  /// Holds the page still under a pinch.
  ScrollHoldController? _hold;
  final _scroll = ScrollController();

  static const _minColumns = 2;

  static int _maxColumns(double width) => max(_minColumns, width ~/ 120);

  /// The user's own, or as many as keep a tile about as large on any screen.
  int _columns(double width) => (_pinched ?? ref.read(settingsProvider).value?.folderColumns ?? (width / 180).round())
      .clamp(_minColumns, _maxColumns(width));

  void _zoom(int columns) {
    setState(() => _pinched = columns);
    unawaited(ref.read(settingsProvider.notifier).change(SetFolderColumns(columns)));
  }

  void _pinching(bool pinching) {
    _hold?.cancel();
    _hold = pinching && _scroll.hasClients ? _scroll.position.hold(() => _hold = null) : null;
  }

  @override
  void dispose() {
    _hold?.cancel();
    _scroll.dispose();
    super.dispose();
  }

  void _endSelection() => setState(() => _selected = null);

  @override
  Widget build(BuildContext context) {
    final CloudFolderPage(:id, :path) = widget;
    final l10n = context.l10n;
    ref.watch(settingsProvider.select((s) => s.value?.folderColumns));
    final folders = ref.watch(libraryFoldersProvider);
    final accounts = ref.watch(accountsProvider).value ?? const [];
    final folder = folders.value?.where((f) => f.id == id).firstOrNull;
    final at = (folderId: id ?? -1, path: path);
    final subfolders = id == null ? const AsyncData(<Subfolder>[]) : ref.watch(subfoldersProvider(at));
    final phone = folder?.onPhone ?? false;
    final selected = _selected;
    final self = path.isEmpty || id == null ? null : _self(id, path, phone: phone);
    final state = folder == null || phone
        ? null
        : folderState(l10n, folder, signedIn: isSignedIn(accounts, folder.account));
    final tiles = subfolders.value ?? const <Subfolder>[];
    final actions = folder == null
        ? const <PillAction>[]
        : selected != null
        ? _selectionActions([
            for (final s in tiles)
              if (selected.contains(s.path)) s,
          ], phone: phone)
        : path.isNotEmpty || phone
        ? const <PillAction>[]
        : _driveActions(folder, state!);
    return PopScope(
      canPop: selected == null,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) _endSelection();
      },
      child: PageScaffold(
        title: selected != null
            ? l10n.timelineSelectedCount(selected.length)
            : path.isNotEmpty
            ? path.split('/').last
            : folder == null
            ? ''
            : folderName(l10n, folder),
        close: selected != null,
        onClose: _endSelection,
        body: AsyncBody(
          values: [folders, subfolders],
          onRetry: () => ref
            ..invalidate(libraryFoldersProvider)
            ..invalidate(subfoldersProvider(at)),
          builder: (context) => folder == null
              ? StateView.empty(icon: Icons.folder_off_outlined, title: l10n.foldersNoLongerInLibrary)
              : Stack(
                  children: [
                    LayoutBuilder(
                      builder: (context, constraints) {
                        final width = constraints.maxWidth - 2 * Space.l;
                        return PinchZoom(
                          columns: _columns(width),
                          minColumns: _minColumns,
                          maxColumns: _maxColumns(width),
                          onColumns: (columns, _) => _zoom(columns),
                          onPinching: _pinching,
                          child: CustomScrollView(
                            controller: _scroll,
                            slivers: [
                              if (_problem(l10n, state) case final problem? when path.isEmpty)
                                SliverToBoxAdapter(child: _Problem(problem, onTap: _fix(folder, state!.health))),
                              tiles.isEmpty
                                  ? const SliverToBoxAdapter(child: SizedBox(height: Space.s))
                                  : _tiles(folder, tiles),
                              if (!phone || path.isNotEmpty)
                                OwnPhotosSection(
                                  scope: FolderScope(folder.id, path),
                                  hidden: self == null || self.shown
                                      ? null
                                      : self.everywhere
                                      ? l10n.foldersHiddenEverywhere
                                      : l10n.foldersHiddenHere,
                                  columns: 2 * _columns(width),
                                ),
                              SliverToBoxAdapter(
                                child: SizedBox(height: actions.isEmpty ? Space.xl : ActionPill.clearance),
                              ),
                            ],
                          ),
                        );
                      },
                    ),
                    if (actions.isNotEmpty)
                      Positioned(left: 0, right: 0, bottom: 0, child: ActionPill(actions: actions)),
                  ],
                ),
        ),
      ),
    );
  }

  /// This folder as its parent lists it, for whether it is hidden.
  Subfolder? _self(int id, String path, {required bool phone}) {
    final parent = !phone && path.contains('/') ? path.substring(0, path.lastIndexOf('/')) : '';
    return ref.watch(subfoldersProvider((folderId: id, path: parent))).value?.where((s) => s.path == path).firstOrNull;
  }

  static String? _problem(AppLocalizations l10n, FolderState? state) => switch (state?.health) {
    FolderHealth.lost => l10n.foldersAccessLostNote,
    FolderHealth.signedOut => l10n.foldersSignedOutNote,
    FolderHealth.needsConfig || FolderHealth.cantRead => state!.text,
    _ => null,
  };

  /// What the first action of the pill does, where it mends the problem.
  VoidCallback? _fix(LibraryFolder folder, FolderHealth health) => switch (health) {
    FolderHealth.lost => () => context.push(Routes.reconnectFolder(folder.id)),
    FolderHealth.signedOut => () => signIn(context, ref, account: folder.account),
    FolderHealth.needsConfig => () => replaceCrypt(context, ref, folder),
    _ => null,
  };

  Widget _tiles(LibraryFolder folder, List<Subfolder> tiles) {
    final selected = _selected;
    return SliverPadding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.l),
      sliver: SliverLayoutBuilder(
        builder: (context, constraints) {
          return SliverGrid.builder(
            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: _columns(constraints.crossAxisExtent),
              crossAxisSpacing: Space.s,
              mainAxisSpacing: Space.s,
            ),
            itemCount: tiles.length,
            itemBuilder: (context, i) {
              final tile = tiles[i];
              return FolderTile(
                key: ValueKey(tile.path),
                folder: tile,
                selecting: selected != null,
                selected: selected?.contains(tile.path) ?? false,
                onTap: selected != null
                    ? () => _toggle(tile.path)
                    : () => context.push(Routes.cloudSubfolder(folder.id, tile.path)),
                onLongPress: () => _toggle(tile.path),
              );
            },
          );
        },
      ),
    );
  }

  List<PillAction> _driveActions(LibraryFolder folder, FolderState state) {
    final l10n = context.l10n;
    return [
      switch ((_fix(folder, state.health), state.health)) {
        (null, _) => _checkNowAction(),
        (final fix?, FolderHealth.lost) => PillAction(icon: Icons.link, label: l10n.foldersReconnect, onPressed: fix),
        (final fix?, FolderHealth.needsConfig) => PillAction(
          icon: Icons.key_outlined,
          label: l10n.foldersImportConf,
          onPressed: fix,
        ),
        (final fix?, _) => PillAction(icon: Icons.login, label: l10n.commonSignIn, onPressed: fix),
      },
      PillAction(icon: Icons.edit_outlined, label: l10n.foldersRename, onPressed: () => _rename(folder)),
      PillAction(icon: Icons.info_outline, label: l10n.foldersInfo, onPressed: () => _info(folder, state)),
      PillAction(icon: Icons.delete_outline, label: l10n.commonRemove, onPressed: () => _remove(folder)),
    ];
  }

  PillAction _checkNowAction() => PillAction(
    icon: Icons.sync,
    label: context.l10n.foldersCheckNow,
    onPressed: () async {
      final onMobileData = await askMobileData(context, ref, NowAction.check);
      if (onMobileData == null || !mounted) return;
      final asked = await ref.read(libraryFoldersProvider.notifier).checkNow(onMobileData: onMobileData);
      if (!mounted) return;
      _endSelection();
      asked is Failed
          ? showToast(context, context.l10n.commonNotNow, kind: ToastKind.error)
          : showToast(context, context.l10n.foldersChecking);
    },
  );

  List<PillAction> _selectionActions(List<Subfolder> folders, {required bool phone}) => [
    if (!phone) _checkNowAction(),
    if (folders.isNotEmpty) _hideAction(folders, phone: phone),
  ];

  /// Hides [folders], or shows them when all are hidden.
  PillAction _hideAction(List<Subfolder> folders, {required bool phone}) {
    final show = folders.every((f) => !f.shown);
    return PillAction(
      icon: show ? Icons.visibility_outlined : Icons.visibility_off_outlined,
      label: show ? context.l10n.foldersShow : context.l10n.commonHide,
      onPressed: () async {
        final everywhere = show || phone ? false : await _askWhere(folders);
        if (everywhere != null && mounted) await _setShown(folders, shown: show, everywhere: everywhere);
      },
    );
  }

  /// True for every device, null when dismissed. Only a folder whose Drive ID a walk found can be hidden there.
  Future<bool?> _askWhere(List<Subfolder> folders) async {
    if (!folders.every((f) => f.byId)) return false;
    final l10n = context.l10n;
    return chooseOne(
      context,
      title: l10n.foldersHideTitle(folders.length),
      options: const [false, true],
      plain: true,
      label: (everywhere) => everywhere ? l10n.foldersOnAllDevices : l10n.foldersOnThisPhone,
    );
  }

  /// The selection stays when one fails, to try again.
  Future<void> _setShown(List<Subfolder> folders, {required bool shown, required bool everywhere}) async {
    if (_busy) return;
    _busy = true;
    final library = ref.read(libraryFoldersProvider.notifier);
    final l10n = context.l10n;
    String? problem;
    try {
      final paths = [
        for (final folder in folders)
          if (folder.shown != shown) folder.path,
      ];
      for (final result in await library.showSubfolders(widget.id!, paths, shown: shown, everywhere: everywhere)) {
        problem = switch (result) {
          ShowSubfolderResult.done => problem,
          ShowSubfolderResult.notFound => l10n.foldersRemovedFromLibrary,
          ShowSubfolderResult.noSuchSubfolder => l10n.foldersNoLongerInDrive,
        };
      }
    } on PlatformException {
      problem = shown ? l10n.foldersCouldntShow : l10n.foldersCouldntHide;
    } finally {
      _busy = false;
    }
    if (!mounted) return;
    problem == null ? _endSelection() : showToast(context, problem, kind: ToastKind.error);
  }

  Future<void> _info(LibraryFolder folder, FolderState state) async {
    final account = ref.read(accountsProvider).value?.where((a) => a.email == folder.account).firstOrNull;
    final encryption = await showDialog<bool>(
      context: context,
      builder: (_) => FolderInfo(folder: folder, state: state, account: account),
    );
    if ((encryption ?? false) && mounted) await replaceCrypt(context, ref, folder);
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

  /// Without sync this phone is the whole library, so there is only one place to remove it from.
  Future<void> _remove(LibraryFolder folder) async {
    final folders = ref.read(libraryFoldersProvider.notifier);
    final l10n = context.l10n;
    final synced = ref.read(syncStatusProvider).value?.on ?? false;
    final fromLibrary = await chooseOne(
      context,
      title: l10n.foldersRemoveTitle,
      options: [if (synced) false, true],
      plain: true,
      label: (everywhere) => !synced
          ? l10n.commonRemove
          : everywhere
          ? l10n.foldersRemoveFromLibrary
          : l10n.foldersRemoveHere,
      detail: (everywhere) => !synced
          ? l10n.foldersRemoveMessage
          : everywhere
          ? l10n.foldersRemoveFromLibraryMessage
          : l10n.foldersRemoveHereMessage,
      destructive: (_) => true,
    );
    if (fromLibrary == null) return;
    await folders.remove(folder.id, fromLibrary: fromLibrary);
    if (mounted) context.pop();
  }
}

class _Problem extends StatelessWidget {
  const _Problem(this.text, {required this.onTap});

  final String text;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) => InkWell(
    onTap: onTap,
    child: Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.m),
      child: Row(
        spacing: Space.s,
        children: [
          Icon(Icons.error_outline, size: IconSizes.small, color: context.palette.danger),
          Expanded(child: Text(text, style: context.textStyles.danger)),
        ],
      ),
    ),
  );
}
