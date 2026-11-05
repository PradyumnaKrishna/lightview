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
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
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
      title: FoldersStrings.title,
      actions: [
        IconButton(
          icon: const Icon(Icons.sync),
          tooltip: FoldersStrings.indexNow,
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
              Card(
                margin: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
                color: context.palette.surface,
                child: ListTile(
                  title: Text(f.name),
                  subtitle: Text('${FoldersStrings.counts(f)}\n${FoldersStrings.scan(f.scan)}'),
                  isThreeLine: true,
                  trailing: PopupMenuButton<void>(
                    itemBuilder: (_) => [
                      PopupMenuItem(
                        child: const Text(FoldersStrings.remove),
                        onTap: () async {
                          final sure = await confirm(
                            context,
                            title: FoldersStrings.removeTitle,
                            message: FoldersStrings.removeMessage,
                            action: FoldersStrings.remove,
                          );
                          if (!sure) return;
                          await sources.removeFolder(f.id);
                          container
                            ..invalidate(libraryFoldersProvider)
                            ..invalidate(daysProvider);
                        },
                      ),
                    ],
                  ),
                ),
              ),
            ListRow(icon: Icons.add, title: FoldersStrings.addFolder, onTap: () => context.push(Routes.addFolder)),
            const SectionHeader(FoldersStrings.account),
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
                      title: FoldersStrings.signOutTitle,
                      message: FoldersStrings.signOutMessage,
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
              title: FoldersStrings.cryptConfig,
              subtitle: crypt ?? FoldersStrings.none,
              trailing: TextButton(
                onPressed: () async {
                  final result = await sources.importCrypt();
                  container.invalidate(cryptRemoteProvider);
                  if (result case CryptUnusable(:final reason) when context.mounted) {
                    showToast(context, reason, kind: ToastKind.error);
                  }
                },
                child: Text(crypt == null ? FoldersStrings.importConfig : FoldersStrings.update),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
