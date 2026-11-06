// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'add_folder_page.dart';
import 'folders_strings.dart';

/// Cloud folders: the library folders with how their last
/// listing went, the account and the encryption keys.
class CloudFoldersPage extends ConsumerWidget {
  const CloudFoldersPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final sources = ref.read(sourcesClientProvider);
    final container = ProviderScope.containerOf(context);
    final folders = ref.watch(libraryFoldersProvider);
    final account = ref.watch(accountProvider);
    final crypt = ref.watch(cryptRemoteProvider).value;
    return PageScaffold(
      title: 'Cloud',
      actions: [
        IconButton(
          icon: const Icon(Icons.sync),
          tooltip: 'Index now',
          onPressed: () async {
            if (await sources.checkNow() is Failed && context.mounted) {
              showToast(context, CommonStrings.notNow, kind: ToastKind.error);
            }
          },
        ),
      ],
      body: AsyncBody(
        values: [folders, account],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref
          ..invalidate(libraryFoldersProvider)
          ..invalidate(accountProvider),
        builder: (context) => ListView(
          children: [
            for (final f in folders.requireValue)
              _FolderCard(
                folder: f,
                onOpen: () => context.push(Routes.folder('${f.id}:')),
                onReconnect: () => context.push(Routes.reconnectFolder(f.id, f.name)),
                onRemove: () async {
                  final sure = await confirm(
                    context,
                    title: 'Remove this folder?',
                    message:
                        'Its photos leave this phone\'s library. Nothing in your Drive changes. '
                        'Favorites and albums come back if you add it again.',
                    action: FoldersStrings.remove,
                  );
                  if (!sure) return;
                  await sources.removeFolder(f.id);
                  container
                    ..invalidate(libraryFoldersProvider)
                    ..invalidate(daysProvider);
                },
              ),
            ListRow(icon: Icons.add, title: FoldersStrings.addFolder, onTap: () => context.push(Routes.addFolder)),
            const GroupTitle(FoldersStrings.account),
            switch (account.requireValue) {
              null => ListRow(
                icon: Icons.account_circle_outlined,
                title: FoldersStrings.signIn,
                onTap: () => signIn(context),
              ),
              final email => ListRow(
                icon: Icons.account_circle_outlined,
                title: email,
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
              title: 'Encryption keys',
              subtitle: crypt ?? 'None',
              trailing: TextButton(
                onPressed: () async {
                  final result = await sources.importCrypt();
                  container.invalidate(cryptRemoteProvider);
                  if (result case CryptUnusable(:final reason) when context.mounted) {
                    showToast(context, reason, kind: ToastKind.error);
                  }
                },
                child: Text(crypt == null ? FoldersStrings.importConfig : 'Update'),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// A library folder: a card with the folder's name and counts, a
/// way to remove it, and how its last listing went on a line of its own, its icon
/// coloured by how it went.
class _FolderCard extends StatelessWidget {
  const _FolderCard({required this.folder, required this.onOpen, required this.onReconnect, required this.onRemove});

  final LibraryFolder folder;

  /// Opens the folder's photos, by their folders in Drive.
  final VoidCallback onOpen;

  /// Picks the folder's new place in Drive, keeping its photos.
  final VoidCallback onReconnect;
  final VoidCallback onRemove;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final (IconData icon, Color color) = switch (folder.scan) {
      ScanListing(waitingForCloud: true) => (Icons.cloud_off_outlined, palette.muted),
      ScanListing() => (Icons.sync, palette.accent),
      ScanComplete() => (Icons.check_circle_outline, palette.accent),
      ScanIncomplete() => (Icons.warning_amber, palette.muted),
      ScanFailed() => (Icons.error_outline, palette.danger),
    };
    return Card(
      margin: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.xs),
      color: palette.surface,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ListTile(
            onTap: onOpen,
            leading: Icon(
              folder.encryption == Encryption.crypt ? Icons.folder_special : Icons.folder,
              color: palette.accent,
            ),
            title: Text(folder.name),
            subtitle: Text(FoldersStrings.counts(folder), style: TextStyle(color: palette.muted)),
            trailing: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                IconButton(tooltip: FoldersStrings.reconnect, icon: const Icon(Icons.link), onPressed: onReconnect),
                IconButton(tooltip: 'Remove folder', icon: const Icon(Icons.delete_outline), onPressed: onRemove),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.l),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: Space.s,
              children: [
                Icon(icon, size: IconSizes.small, color: color),
                Expanded(child: Text(FoldersStrings.scan(folder.scan))),
              ],
            ),
          ),
        ],
      ),
    );
  }
}
