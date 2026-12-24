// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_note.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';

/// The user's own Google Cloud client, which every account signs in through.
class GoogleClientPage extends ConsumerWidget {
  const GoogleClientPage({super.key});

  // The Cloud Console's own pages for each step; each picks the project the user last opened.
  static const _console = 'https://console.cloud.google.com';
  static const _steps = [
    '$_console/projectcreate',
    '$_console/apis/library/drive.googleapis.com',
    '$_console/auth/branding',
    '$_console/auth/clients/create',
    '$_console/auth/audience',
  ];

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final client = ref.watch(googleClientProvider);
    return PageScaffold(
      title: l10n.googleClientTitle,
      body: AsyncBody(
        values: [client],
        onRetry: () => ref.invalidate(googleClientProvider),
        builder: (context) => ListView(
          padding: Insets.list,
          children: [
            PageNote(client.requireValue == null ? l10n.googleClientIntro : l10n.googleClientWarning),
            if (client.requireValue case final id?) ...[
              ListRow(title: l10n.googleClientCurrent, subtitle: id),
              ListRow(icon: Icons.upload_file, title: l10n.googleClientReplace, onTap: () => _import(context, ref)),
              ListRow(icon: Icons.content_paste, title: l10n.googleClientPaste, onTap: () => _paste(context, ref)),
              ListRow(title: l10n.googleClientForget, destructive: true, onTap: () => _forget(context, ref)),
              GroupTitle(l10n.googleClientSteps),
            ],
            for (final (i, (title, hint)) in _texts(l10n).indexed)
              ListRow(
                leading: CircleAvatar(radius: 13, child: Text('${i + 1}')),
                title: title,
                subtitle: hint,
                trailing: IconButton(
                  icon: const Icon(Icons.open_in_new),
                  tooltip: l10n.googleClientOpenConsole,
                  onPressed: () => _open(context, ref, _steps[i]),
                ),
              ),
            if (client.requireValue == null)
              Padding(
                padding: const EdgeInsets.all(Space.l),
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  spacing: Space.s,
                  children: [
                    AppButton(
                      emphasis: ButtonEmphasis.plain,
                      label: l10n.googleClientPaste,
                      onPressed: () => _paste(context, ref),
                    ),
                    AppButton(label: l10n.googleClientImport, onPressed: () => _import(context, ref)),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }

  static List<(String, String?)> _texts(AppLocalizations l10n) => [
    (l10n.googleClientStepProject, l10n.googleClientStepProjectHint),
    (l10n.googleClientStepDrive, null),
    (l10n.googleClientStepConsent, l10n.googleClientStepConsentHint),
    (l10n.googleClientStepClient, l10n.googleClientStepClientHint),
    (l10n.googleClientStepPublish, l10n.googleClientStepPublishHint),
  ];

  Future<void> _open(BuildContext context, WidgetRef ref, String url) async {
    final opened = await ref.read(deviceClientProvider).openWebPage(url);
    if (!opened && context.mounted) showToast(context, context.l10n.googleClientNoBrowser, kind: ToastKind.error);
  }

  Future<void> _import(BuildContext context, WidgetRef ref) async {
    final result = await ref.read(googleClientProvider.notifier).import();
    if (!context.mounted) return;
    final l10n = context.l10n;
    switch (result) {
      case ClientImport.imported:
        showToast(context, l10n.googleClientSaved);
      case ClientImport.notDesktop:
        await tell(context, title: l10n.googleClientTitle, message: l10n.googleClientNotDesktop);
      case ClientImport.unreadable:
        await tell(context, title: l10n.googleClientTitle, message: l10n.googleClientUnreadable);
      case ClientImport.cancelled:
    }
  }

  Future<void> _paste(BuildContext context, WidgetRef ref) async {
    final pasted = await showDialog<(String, String)>(context: context, builder: (_) => const _PasteDialog());
    if (pasted == null || !context.mounted) return;
    final saved = await ref.read(googleClientProvider.notifier).set(pasted.$1, pasted.$2);
    if (!context.mounted) return;
    showToast(
      context,
      saved ? context.l10n.googleClientSaved : context.l10n.googleClientInvalid,
      kind: saved ? ToastKind.info : ToastKind.error,
    );
  }

  Future<void> _forget(BuildContext context, WidgetRef ref) async {
    final l10n = context.l10n;
    final sure = await confirm(
      context,
      title: l10n.googleClientForgetTitle,
      message: l10n.googleClientForgetMessage,
      action: l10n.googleClientForget,
      destructive: true,
    );
    if (sure) await ref.read(googleClientProvider.notifier).forget();
  }
}

class _PasteDialog extends StatefulWidget {
  const _PasteDialog();

  @override
  State<_PasteDialog> createState() => _PasteDialogState();
}

class _PasteDialogState extends State<_PasteDialog> {
  final _id = TextEditingController();
  final _secret = TextEditingController();

  @override
  void dispose() {
    _id.dispose();
    _secret.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    return AlertDialog(
      title: Text(l10n.googleClientPasteTitle),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        spacing: Space.m,
        children: [
          TextField(
            controller: _id,
            autofocus: true,
            decoration: InputDecoration(labelText: l10n.googleClientIdLabel),
          ),
          TextField(
            controller: _secret,
            obscureText: true,
            decoration: InputDecoration(labelText: l10n.googleClientSecretLabel),
          ),
        ],
      ),
      actions: [
        TextButton(onPressed: () => Navigator.of(context).pop((_id.text, _secret.text)), child: Text(l10n.commonSave)),
      ],
    );
  }
}
