// SPDX-License-Identifier: GPL-3.0-or-later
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
import '../../ui/components/status_header.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import '../settings/settings_strings.dart';
import 'add_folder_page.dart';
import 'folders_strings.dart';

/// Cloud folders: how reading Drive goes, with Check now and
/// Activity; the library folders, each opening its own page; and the Drive account with
/// the crypt config kept.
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
            for (final f in folders.requireValue)
              _FolderCard(folder: f, onTap: () => context.push(Routes.cloudFolder(f.id))),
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
                      action: FoldersStrings.signOut,
                    );
                    if (!sure) return;
                    await sources.signOut();
                    container.invalidate(accountProvider);
                  },
                  child: const Text(FoldersStrings.signOut),
                ),
              ),
            },
            ListRow(
              icon: Icons.key_outlined,
              title: 'rclone crypt config',
              subtitle: crypt == null ? 'None loaded' : 'Loaded: $crypt',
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

/// How the library's reading of Drive goes, from the status stream: the state, the last
/// and next check, **Check now** and **Activity**.
class _ReadingHeader extends ConsumerWidget {
  const _ReadingHeader({required this.status});

  final LibraryStatus status;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final checking = status.state == SyncState.checking;
    final busy = checking || status.state == SyncState.readingDetails || status.state == SyncState.downloadingPreviews;
    return StatusHeader(
      ok: true,
      icon: switch (status.state) {
        SyncState.upToDate => Icons.cloud_done_outlined,
        SyncState.paused || SyncState.waiting => Icons.pause_circle_outline,
        SyncState.signedOut => Icons.cloud_off_outlined,
        SyncState.storageLow => Icons.sd_card_alert_outlined,
        SyncState.checking => Icons.sync,
        SyncState.readingDetails || SyncState.downloadingPreviews => Icons.downloading,
      },
      title: SettingsStrings.syncState(status),
      lines: [
        SettingsStrings.lastCheck(status.lastCheck),
        if (status.nextCheck != null) SettingsStrings.nextCheck(status.nextCheck),
      ],
      actions: [
        FilledButton.tonal(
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
        TextButton.icon(
          onPressed: () => context.push(Routes.activity),
          icon: busy
              ? const SizedBox.square(dimension: IconSizes.small, child: CircularProgressIndicator(strokeWidth: 2))
              : const Icon(Icons.timeline),
          label: const Text(SettingsStrings.activity),
        ),
      ],
    );
  }
}

/// A library folder as a card that opens its page: name, counts, and how reading it goes
/// on this phone, its icon coloured by how it goes.
class _FolderCard extends StatelessWidget {
  const _FolderCard({required this.folder, required this.onTap});

  final LibraryFolder folder;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final (IconData icon, Color color) = folderStateIcon(folder.scan, palette);
    return Card(
      margin: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.xs),
      color: palette.surface,
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.s, Space.m),
          child: Row(
            spacing: Space.m,
            children: [
              Icon(Icons.folder, color: palette.accent),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  spacing: Space.xs,
                  children: [
                    Text(folder.name, style: Theme.of(context).textTheme.titleMedium),
                    Text(FoldersStrings.counts(folder), style: TextStyle(color: palette.muted)),
                    Row(
                      spacing: Space.xs,
                      children: [
                        Icon(icon, size: IconSizes.small, color: color),
                        Expanded(child: Text(FoldersStrings.state(folder.scan))),
                      ],
                    ),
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

/// The icon and its colour for how reading a folder goes: muted while it waits, the danger
/// colour when the user must act.
(IconData, Color) folderStateIcon(ScanState scan, Palette palette) => switch (scan) {
  ScanListing(waitingFor: Cause.offline) => (Icons.cloud_off_outlined, palette.muted),
  ScanListing(waitingFor: _?) => (Icons.link_off, palette.danger),
  ScanListing() => (Icons.sync, palette.accent),
  ScanComplete() => (Icons.check_circle_outline, palette.accent),
  ScanIncomplete() => (Icons.warning_amber, palette.muted),
  ScanFailed() => (Icons.error_outline, palette.danger),
};
