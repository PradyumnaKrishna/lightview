// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'folder_entry.dart';
import 'folder_reading_header.dart';
import 'folders_text.dart';
import 'not_shown_entry.dart';
import 'sign_in.dart';

class CloudFoldersPage extends ConsumerWidget {
  const CloudFoldersPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    // Only whether the status came: it changes up to once a second, which the header alone follows.
    final status = ref.watch(statusProvider.select((s) => s.whenData((_) {})));
    final folders = ref.watch(libraryFoldersProvider);
    final account = ref.watch(accountProvider);
    final crypt = ref.watch(cryptRemoteProvider).value;
    final notShown = ref.watch(notShownFoldersProvider).value ?? const <LibraryOnlyFolder>[];
    return PageScaffold(
      title: l10n.foldersCloudTitle,
      body: AsyncBody(
        values: [status, folders, account],
        onRetry: () => ref
          ..invalidate(statusProvider)
          ..invalidate(libraryFoldersProvider)
          ..invalidate(accountProvider),
        builder: (context) => ListView(
          padding: Insets.list,
          children: [
            const FolderReadingHeader(),
            GroupTitle(l10n.phoneOnThisPhone),
            switch (folders.requireValue.where((f) => f.onPhone).firstOrNull) {
              final phone? => FolderEntry(folder: phone),
              null => ListRow(
                icon: Icons.add,
                title: l10n.phoneAdd,
                accent: true,
                onTap: () => context.push(Routes.phonePhotos),
              ),
            },
            GroupTitle(l10n.foldersGoogleDrive),
            for (final f in folders.requireValue.where((f) => !f.onPhone)) FolderEntry(folder: f),
            ListRow(
              icon: Icons.add,
              title: l10n.foldersAddDrive,
              accent: true,
              onTap: () => context.push(Routes.addFolder),
            ),
            switch (account.requireValue) {
              null => ListRow(
                icon: Icons.account_circle_outlined,
                title: l10n.commonSignIn,
                onTap: () => signIn(context, ref),
              ),
              final email => ListRow(
                icon: Icons.account_circle_outlined,
                title: email,
                subtitle: l10n.foldersReadOnly,
                trailing: AppButton(
                  emphasis: ButtonEmphasis.plain,
                  onPressed: () async {
                    final sure = await confirm(
                      context,
                      title: l10n.foldersSignOutTitle,
                      message: l10n.foldersSignOutMessage,
                      action: l10n.foldersSignOut,
                    );
                    if (sure) await ref.read(accountProvider.notifier).signOut();
                  },
                  label: l10n.foldersSignOut,
                ),
              ),
            },
            ListRow(
              icon: Icons.key_outlined,
              title: l10n.foldersCryptConfig,
              subtitle: crypt ?? l10n.foldersNoneLoaded,
              trailing: AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: () async {
                  final result = await ref.read(cryptRemoteProvider.notifier).import();
                  if (result case final CryptUnusable unusable when context.mounted) {
                    showToast(context, cryptUnusableText(l10n, unusable), kind: ToastKind.error);
                  }
                },
                label: crypt == null ? l10n.foldersImport : l10n.foldersUpdate,
              ),
            ),
            if (notShown.isNotEmpty) ...[
              GroupTitle(l10n.foldersInLibrary),
              for (final f in notShown) NotShownEntry(folder: f),
            ],
          ],
        ),
      ),
    );
  }
}
