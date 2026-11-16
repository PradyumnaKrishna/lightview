// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../common_strings.dart';
import 'folder_entry.dart';
import 'folder_reading_header.dart';
import 'folders_strings.dart';
import 'not_shown_entry.dart';
import 'sign_in.dart';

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
            FolderReadingHeader(status: status.requireValue),
            const GroupTitle('Folders'),
            if (folders.requireValue.isEmpty)
              ListRow(icon: Icons.add, title: FoldersStrings.addFolder, onTap: () => context.push(Routes.addFolder)),
            for (final f in folders.requireValue) FolderEntry(folder: f),
            if (notShown.isNotEmpty) ...[
              const GroupTitle('In your library'),
              for (final f in notShown) NotShownEntry(folder: f),
            ],
            const GroupTitle('Drive'),
            switch (account.requireValue) {
              null => ListRow(title: FoldersStrings.signIn, onTap: () => signIn(context)),
              final email => ListRow(
                title: email,
                subtitle: 'Read only',
                trailing: AppButton(
                  emphasis: ButtonEmphasis.plain,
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
                  label: 'Sign out',
                ),
              ),
            },
            ListRow(
              title: 'rclone crypt config',
              subtitle: crypt ?? 'None loaded',
              trailing: AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: () async {
                  final result = await sources.importCrypt();
                  container.invalidate(cryptRemoteProvider);
                  if (result case final CryptUnusable unusable when context.mounted) {
                    showToast(context, FoldersStrings.cryptUnusable(unusable), kind: ToastKind.error);
                  }
                },
                label: crypt == null ? 'Import' : 'Update',
              ),
            ),
          ],
        ),
      ),
    );
  }
}
