// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/outcome.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import '../settings/settings_strings.dart';
import 'add_folder_page.dart';
import 'folders_strings.dart';

class CloudFoldersPage extends ConsumerWidget {
  const CloudFoldersPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final sources = ref.read(sourcesClientProvider);
    final container = ProviderScope.containerOf(context);
    final status = ref.watch(statusProvider);
    final folders = ref.watch(libraryFoldersProvider);
    final account = ref.watch(accountProvider);
    final crypt = ref.watch(cryptRemoteProvider).value;
    // The library's other folders follow once they load; the page never waits for them.
    final notShown = ref.watch(notShownFoldersProvider).value ?? const <LibraryOnlyFolder>[];
    return PageScaffold(
      title: 'Cloud folders',
      actions: [
        IconButton(
          icon: const Icon(Icons.add),
          tooltip: FoldersStrings.addFolder,
          onPressed: () => context.push(Routes.addFolder),
        ),
      ],
      body: AsyncBody(
        values: [status, folders, account],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref
          ..invalidate(statusProvider)
          ..invalidate(libraryFoldersProvider)
          ..invalidate(accountProvider),
        builder: (context) => ListView(
          children: [
            _ReadingHeader(status: status.requireValue),
            const GroupTitle('Folders'),
            if (folders.requireValue.isEmpty)
              ListRow(icon: Icons.add, title: FoldersStrings.addFolder, onTap: () => context.push(Routes.addFolder)),
            for (final f in folders.requireValue) _FolderEntry(folder: f),
            if (notShown.isNotEmpty) ...[
              const GroupTitle('In your library'),
              for (final f in notShown) _NotShownEntry(folder: f),
            ],
            const GroupTitle('Drive'),
            switch (account.requireValue) {
              null => ListRow(
                icon: Icons.account_circle_outlined,
                title: FoldersStrings.signIn,
                onTap: () => signIn(context),
              ),
              final email => ListRow(
                icon: Icons.account_circle_outlined,
                title: email,
                subtitle: 'Read only',
                trailing: TextButton(
                  onPressed: () async {
                    final sure = await confirm(
                      context,
                      title: 'Sign out of Drive?',
                      message: 'Your library stays on this phone. New photos and originals wait until you sign in.',
                      action: 'Sign out',
                    );
                    if (!sure) return;
                    await sources.signOut();
                    container.invalidate(accountProvider);
                  },
                  child: const Text('Sign out'),
                ),
              ),
            },
            ListRow(
              icon: Icons.key_outlined,
              title: FoldersStrings.cryptConfig,
              subtitle: crypt ?? FoldersStrings.noCrypt,
              trailing: TextButton(
                onPressed: () async {
                  final result = await sources.importCrypt();
                  container.invalidate(cryptRemoteProvider);
                  if (result case CryptUnusable(:final reason) when context.mounted) {
                    showToast(context, reason, kind: ToastKind.error);
                  }
                },
                child: Text(crypt == null ? 'Import' : 'Update'),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// How the library's reading of Drive goes, in one row from the status stream: a small
/// state icon, the state and the last check, **Check now**, and **Activity**. The state
/// reads in the danger colour when the user must act (signed out, storage low).
class _ReadingHeader extends ConsumerWidget {
  const _ReadingHeader({required this.status});

  final LibraryStatus status;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final checking = status.state == SyncState.checking;
    final busy = checking || status.state == SyncState.readingDetails || status.state == SyncState.downloadingPreviews;
    // Paused or waiting is how the user set it; signed out or short of space needs them.
    final mustAct = status.state == SyncState.signedOut || status.state == SyncState.storageLow;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.xs, Space.s),
      child: Row(
        spacing: Space.s,
        children: [
          Icon(
            switch (status.state) {
              SyncState.upToDate => Icons.cloud_done_outlined,
              SyncState.paused || SyncState.waiting => Icons.pause_circle_outline,
              SyncState.signedOut => Icons.cloud_off_outlined,
              SyncState.storageLow => Icons.sd_card_alert_outlined,
              SyncState.checking => Icons.sync,
              SyncState.readingDetails || SyncState.downloadingPreviews => Icons.downloading,
            },
            size: IconSizes.regular,
            color: mustAct ? palette.danger : palette.accent,
          ),
          Expanded(
            child: Text.rich(
              TextSpan(
                children: [
                  TextSpan(
                    text: SettingsStrings.syncState(status),
                    style: mustAct ? TextStyle(color: palette.danger) : null,
                  ),
                  TextSpan(
                    text: ' · ${_checked(status.lastCheck)}',
                    style: TextStyle(color: palette.muted),
                  ),
                ],
              ),
            ),
          ),
          TextButton(
            onPressed: checking
                ? null
                : () async {
                    if (await ref.read(sourcesClientProvider).checkNow() is Failed && context.mounted) {
                      showToast(context, CommonStrings.notNow, kind: ToastKind.error);
                    }
                  },
            child: Text(checking ? 'Checking…' : 'Check now'),
          ),
          // What work is doing, file by file: spinning while it works.
          IconButton(
            tooltip: SettingsStrings.activity,
            onPressed: () => context.push(Routes.activity),
            icon: busy
                ? const SizedBox.square(dimension: IconSizes.small, child: CircularProgressIndicator(strokeWidth: 2))
                : const Icon(Icons.timeline),
          ),
        ],
      ),
    );
  }

  /// "checked 09:12" today, else "checked 3 Nov" (with the year when not this one).
  static String _checked(DateTime? at) {
    if (at == null) return 'not checked yet';
    final now = DateTime.now();
    if (at.year == now.year && at.month == now.month && at.day == now.day) {
      return 'checked ${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';
    }
    return 'checked ${formatDay(at, year: at.year != now.year)}';
  }
}

/// What a folder row shows of how reading its folder goes.
enum _Reading {
  /// Read through: line 2 holds the counts.
  upToDate,

  /// Listing, or reading the details of what was listed: line 2 holds a progress bar.
  reading,

  /// Waiting on something that passes by itself (a connection, the next pass): the counts.
  waiting,

  /// Stuck until the user acts: line 2 holds the instruction, in the danger colour.
  needsOwner,
}

/// A library folder, opening its page: the folder icon with a badge for its state, its
/// name, and under it the counts when idle, a progress bar while reading, or what the
/// user must do. Screen readers get one button whose label includes the state.
class _FolderEntry extends StatelessWidget {
  const _FolderEntry({required this.folder});

  final LibraryFolder folder;

  /// The folder icon's size, its badge on its corner.
  static const _iconSize = 40.0;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    // Files awaiting details may include a Live Photo's video, which the counts fold into
    // its still, so the total covers both.
    final total = max(folder.photos + folder.videos, folder.awaitingDetails);
    final read = total - folder.awaitingDetails;
    final (reading, said) = switch (folder.scan) {
      ScanListing(waitingFor: null, :final found) => (_Reading.reading, '${formatCount(found)} found'),
      ScanListing(waitingFor: Cause.offline) ||
      ScanFailed(cause: Cause.offline) => (_Reading.waiting, 'Waiting for a connection'),
      ScanListing(waitingFor: Cause.signedOut) ||
      ScanFailed(cause: Cause.signedOut) => (_Reading.needsOwner, 'Sign in to Drive to read it'),
      // The folder itself stopped answering: gone from where it was, or no access.
      ScanListing() ||
      ScanFailed(cause: Cause.noPermission) => (_Reading.needsOwner, 'Can\'t open it in Drive · Reconnect'),
      ScanFailed(cause: Cause.unreadable) => (_Reading.needsOwner, 'Can\'t read it with these keys'),
      ScanFailed(cause: Cause.noSpace) => (_Reading.needsOwner, 'Phone storage is low'),
      ScanFailed() => (_Reading.needsOwner, 'Couldn\'t read it · Check now'),
      ScanIncomplete(:final at) => (_Reading.waiting, 'Partly read ${formatWhen(at)}'),
      ScanComplete() when folder.awaitingDetails > 0 => (
        _Reading.reading,
        '${formatCount(read)} of ${formatCount(total)}',
      ),
      ScanComplete() => (_Reading.upToDate, 'Up to date'),
    };
    final contents = [
      FoldersStrings.contents(photos: folder.photos, videos: folder.videos, folders: 0),
      if (folder.encryption == Encryption.crypt) 'Encrypted',
    ].where((part) => part.isNotEmpty).join(' · ');
    final (badge, color) = switch (reading) {
      _Reading.upToDate => (Icons.check, palette.accent),
      _Reading.reading => (Icons.sync, palette.accent),
      _Reading.needsOwner => (Icons.priority_high, palette.danger),
      _Reading.waiting when folder.scan is ScanIncomplete => (Icons.pause, palette.muted),
      _Reading.waiting => (Icons.cloud_off, palette.muted),
    };
    final line = switch (reading) {
      _Reading.reading => Row(
        spacing: Space.s,
        children: [
          // Listing knows no total yet: the bar moves without one.
          Expanded(child: ProgressLine(value: folder.scan is ScanComplete ? read / total : null)),
          Text(said, style: TextStyle(color: palette.muted)),
        ],
      ),
      _Reading.needsOwner => Text(said, style: TextStyle(color: palette.danger)),
      _ when contents.isEmpty => null,
      _ => Text(contents, style: TextStyle(color: palette.muted)),
    };
    void open() => context.push(Routes.cloudFolder(folder.id));
    return Semantics(
      button: true,
      excludeSemantics: true,
      label: [
        folder.name,
        if (contents.isNotEmpty) contents,
        reading == _Reading.reading ? 'Reading, $said' : said,
      ].join(', '),
      onTap: open,
      child: InkWell(
        onTap: open,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.s, Space.m),
          child: Row(
            spacing: Space.m,
            children: [
              SizedBox.square(
                dimension: _iconSize,
                child: Stack(
                  children: [
                    Icon(Icons.folder, size: _iconSize, color: palette.accent),
                    Positioned(
                      right: 0,
                      bottom: 0,
                      child: _Badge(icon: badge, color: color),
                    ),
                  ],
                ),
              ),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  spacing: Space.xs,
                  children: [
                    Text(
                      folder.name,
                      style: Theme.of(context).textTheme.titleMedium,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    ?line,
                  ],
                ),
              ),
              Icon(Icons.chevron_right, color: palette.muted),
            ],
          ),
        ),
      ),
    );
  }
}

/// A folder of the library this phone doesn't show, with Show on this phone. An encrypted
/// one needs the crypt config imported here first, and it must open the folder.
class _NotShownEntry extends ConsumerStatefulWidget {
  const _NotShownEntry({required this.folder});

  final LibraryOnlyFolder folder;

  @override
  ConsumerState<_NotShownEntry> createState() => _NotShownEntryState();
}

class _NotShownEntryState extends ConsumerState<_NotShownEntry> {
  /// Showing is under way: the button takes no tap meanwhile.
  bool _busy = false;

  Future<void> _show() async {
    setState(() => _busy = true);
    final container = ProviderScope.containerOf(context);
    final result = await ref.read(sourcesClientProvider).showFolder(widget.folder.key);
    container
      ..invalidate(libraryFoldersProvider)
      ..invalidate(notShownFoldersProvider);
    if (!mounted) return;
    setState(() => _busy = false);
    final problem = switch (result) {
      ShowFolderResult.shown => null,
      ShowFolderResult.notFound => 'This folder is no longer in your library',
      ShowFolderResult.needsConfig => 'Import the rclone crypt config first',
      ShowFolderResult.configDoesNotFit => 'The crypt config on this phone doesn\'t open this folder',
    };
    if (problem != null) showToast(context, problem, kind: ToastKind.error);
  }

  @override
  Widget build(BuildContext context) => ListRow(
    icon: Icons.folder_outlined,
    title: widget.folder.name,
    subtitle: widget.folder.encryption == Encryption.crypt ? 'Encrypted' : null,
    trailing: TextButton(onPressed: _busy ? null : _show, child: const Text('Show on this phone')),
  );
}

/// A folder's state on its icon: [icon] on a dot of [color], ringed in the page's
/// background so it stands apart from the folder under it.
class _Badge extends StatelessWidget {
  const _Badge({required this.icon, required this.color});

  final IconData icon;
  final Color color;

  static const _size = 18.0;

  @override
  Widget build(BuildContext context) {
    final background = context.palette.background;
    return Container(
      width: _size,
      height: _size,
      decoration: BoxDecoration(
        color: color,
        shape: BoxShape.circle,
        border: Border.all(color: background, width: 2),
      ),
      child: Icon(icon, size: 11, color: background),
    );
  }
}
