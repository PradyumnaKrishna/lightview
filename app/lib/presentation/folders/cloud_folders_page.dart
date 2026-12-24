// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/library_status.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/spinner.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'account_section.dart';
import 'folder_entry.dart';
import 'not_shown_entry.dart';
import 'sign_in.dart';

class CloudFoldersPage extends ConsumerWidget {
  const CloudFoldersPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final folders = ref.watch(libraryFoldersProvider);
    final accounts = ref.watch(accountsProvider);
    final notShown = ref.watch(notShownFoldersProvider).value ?? const <LibraryOnlyFolder>[];
    return PageScaffold(
      title: l10n.foldersCloudTitle,
      actions: const [_ActivityButton()],
      floating: folders.hasValue ? _AddButton(phone: !folders.requireValue.any((f) => f.onPhone)) : null,
      body: AsyncBody(
        values: [folders, accounts],
        onRetry: () => ref
          ..invalidate(libraryFoldersProvider)
          ..invalidate(accountsProvider),
        builder: (context) {
          final phone = folders.requireValue.where((f) => f.onPhone).firstOrNull;
          final drive = folders.requireValue.where((f) => !f.onPhone);
          final sections = [
            for (final account in accounts.requireValue)
              (account: account, folders: drive.where((f) => f.account == account.email).toList()),
            // Folders from before accounts were kept, until one signs in and takes them.
            if (drive.where((f) => f.account == null).toList() case final older when older.isNotEmpty)
              (account: null, folders: older),
          ];
          if (phone == null && sections.isEmpty && notShown.isEmpty) {
            return StateView.empty(icon: Icons.folder_outlined, title: l10n.foldersEmpty);
          }
          return ListView(
            // The + never covers the last row.
            padding: Insets.list + const EdgeInsets.only(bottom: 56 + Space.l),
            children: [
              if (phone != null) FolderEntry(folder: phone, onLongPress: () => _removePhone(context, ref, phone)),
              for (final (i, section) in sections.indexed)
                AccountSection(
                  key: ValueKey(section.account?.email),
                  account: section.account,
                  folders: section.folders,
                  divider: i > 0 || phone != null,
                ),
              if (notShown.isNotEmpty) ...[
                GroupTitle(l10n.foldersInLibrary, divider: phone != null || sections.isNotEmpty),
                for (final f in notShown) NotShownEntry(folder: f),
              ],
            ],
          );
        },
      ),
    );
  }

  Future<void> _removePhone(BuildContext context, WidgetRef ref, LibraryFolder phone) async {
    final l10n = context.l10n;
    final folders = ref.read(libraryFoldersProvider.notifier);
    final sure = await confirmRemoval(
      context,
      title: l10n.phoneRemoveTitle,
      action: l10n.commonRemove,
      detail: l10n.phoneRemoveMessage,
    );
    if (sure) await folders.remove(phone.id, fromLibrary: true);
  }
}

class _ActivityButton extends ConsumerWidget {
  const _ActivityButton();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final busy = ref.watch(
      statusProvider.select(
        (s) => switch (s.value?.state) {
          SyncState.checking || SyncState.readingDetails || SyncState.downloadingPreviews => true,
          _ => false,
        },
      ),
    );
    return IconButton(
      tooltip: context.l10n.activityTitle,
      onPressed: () => context.push(Routes.activity),
      icon: busy ? const Spinner() : const Icon(Icons.monitor_heart_outlined),
    );
  }
}

/// Offers what can still be added; with only Google Drive left, it goes straight to its accounts.
class _AddButton extends ConsumerWidget {
  const _AddButton({required this.phone});

  final bool phone;

  @override
  Widget build(BuildContext context, WidgetRef ref) => FloatingActionButton(
    shape: const CircleBorder(),
    backgroundColor: context.palette.accent,
    foregroundColor: context.palette.onAccent,
    tooltip: context.l10n.foldersAddTitle,
    onPressed: () => phone ? _choose(context, ref) : addDriveFolder(context, ref),
    child: const Icon(Icons.add),
  );

  Future<void> _choose(BuildContext context, WidgetRef ref) async {
    final button = context.findRenderObject()! as RenderBox;
    final overlay = Navigator.of(context).overlay!.context.findRenderObject()! as RenderBox;
    final at = button.localToGlobal(Offset.zero, ancestor: overlay);
    PopupMenuItem<bool> item(IconData icon, String label, {required bool drive}) => PopupMenuItem(
      value: drive,
      child: Row(spacing: Space.l, children: [Icon(icon), Text(label)]),
    );
    final drive = await showMenu<bool>(
      context: context,
      position: RelativeRect.fromLTRB(
        overlay.size.width,
        at.dy - 2 * kMinInteractiveDimension - Space.xl,
        overlay.size.width - at.dx - button.size.width,
        0,
      ),
      items: [
        item(Icons.add_to_drive, context.l10n.foldersGoogleDrive, drive: true),
        item(Icons.smartphone_outlined, context.l10n.phonePhotos, drive: false),
      ],
    );
    if (drive == null || !context.mounted) return;
    drive ? await addDriveFolder(context, ref) : await context.push(Routes.phonePhotos);
  }
}
