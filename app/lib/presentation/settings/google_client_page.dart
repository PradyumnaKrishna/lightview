// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/action_pill.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/bottom_actions.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_note.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

/// The user's own Google Cloud client, which every account signs in through. While [signingIn], setting one up is a
/// step on the way: the page closes with true once it is done.
class GoogleClientPage extends ConsumerWidget {
  const GoogleClientPage({super.key, this.signingIn = false});

  final bool signingIn;

  // The Cloud Console's own pages for each step; each picks the project the user last opened. Signing in, the
  // last, has none.
  static const _console = 'https://console.cloud.google.com';
  static const _steps = [
    '$_console/projectcreate',
    '$_console/apis/library/drive.googleapis.com',
    '$_console/auth/branding',
    '$_console/auth/clients/create',
    '$_console/auth/audience',
    null,
  ];

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final client = ref.watch(googleClientProvider);
    return PageScaffold(
      title: l10n.settingsGoogleClient,
      // Named buttons while setting up: icons alone wouldn't say what comes next.
      bottomBar: client.hasValue && client.value == null
          ? BottomActions(
              children: [
                AppButton(
                  emphasis: ButtonEmphasis.tonal,
                  label: l10n.googleClientPaste,
                  onPressed: () => _paste(context, ref),
                ),
                AppButton(label: l10n.googleClientImport, onPressed: () => _import(context, ref)),
              ],
            )
          : null,
      body: AsyncBody(
        values: [client],
        onRetry: () => ref.invalidate(googleClientProvider),
        builder: (context) {
          final set = client.requireValue != null;
          return Stack(
            children: [
              ListView(
                padding: Insets.list,
                children: [
                  if (set)
                    ListRow(
                      icon: Icons.check_circle_outline,
                      iconColor: context.palette.success,
                      title: l10n.googleClientSet,
                      subtitle: l10n.googleClientWarning,
                    )
                  else ...[
                    PageNote(l10n.googleClientIntro),
                    for (final (i, (title, hint)) in _texts(l10n).indexed)
                      ListRow(
                        leading: CircleAvatar(radius: 13, child: Text('${i + 1}')),
                        title: title,
                        subtitle: hint,
                        trailing: switch (_steps[i]) {
                          null => null,
                          final page => IconButton(
                            icon: const Icon(Icons.open_in_new),
                            tooltip: l10n.googleClientOpenConsole,
                            onPressed: () => _open(context, ref, page),
                          ),
                        },
                      ),
                  ],
                ],
              ),
              if (set)
                Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  child: ActionPill(
                    actions: [
                      (
                        icon: Icons.upload_file,
                        label: l10n.googleClientReplace,
                        onPressed: () => _import(context, ref),
                      ),
                      (icon: Icons.content_paste, label: l10n.googleClientPaste, onPressed: () => _paste(context, ref)),
                      (
                        icon: Icons.delete_outline,
                        label: l10n.googleClientForget,
                        onPressed: () => _forget(context, ref),
                      ),
                    ],
                  ),
                ),
            ],
          );
        },
      ),
    );
  }

  static List<(String, String?)> _texts(AppLocalizations l10n) => [
    (l10n.googleClientStepProject, l10n.googleClientStepProjectHint),
    (l10n.googleClientStepDrive, null),
    (l10n.googleClientStepConsent, l10n.googleClientStepConsentHint),
    (l10n.googleClientStepClient, l10n.googleClientStepClientHint),
    (l10n.googleClientStepPublish, l10n.googleClientStepPublishHint),
    (l10n.googleClientStepSignIn, l10n.googleClientWarning),
  ];

  Future<void> _open(BuildContext context, WidgetRef ref, String url) async {
    final opened = await ref.read(deviceClientProvider).openWebPage(url);
    if (!opened && context.mounted) showToast(context, context.l10n.googleClientNoBrowser, kind: ToastKind.error);
  }

  Future<void> _import(BuildContext context, WidgetRef ref) async {
    if (!await _mayReplace(context, ref)) return;
    final result = await ref.read(googleClientProvider.notifier).import();
    if (!context.mounted) return;
    final l10n = context.l10n;
    switch (result) {
      case ClientImport.imported:
        _saved(context);
      case ClientImport.notDesktop:
        await tell(context, title: l10n.settingsGoogleClient, message: l10n.googleClientNotDesktop);
      case ClientImport.unreadable:
        await tell(context, title: l10n.settingsGoogleClient, message: l10n.googleClientUnreadable);
      case ClientImport.cancelled:
    }
  }

  Future<void> _paste(BuildContext context, WidgetRef ref) async {
    if (!await _mayReplace(context, ref) || !context.mounted) return;
    final pasted = await showDialog<(String, String)>(context: context, builder: (_) => const _PasteDialog());
    if (pasted == null || !context.mounted) return;
    final saved = await ref.read(googleClientProvider.notifier).set(pasted.$1, pasted.$2);
    if (!context.mounted) return;
    saved ? _saved(context) : showToast(context, context.l10n.googleClientInvalid, kind: ToastKind.error);
  }

  /// Another client signs every account out.
  Future<bool> _mayReplace(BuildContext context, WidgetRef ref) async {
    if (ref.read(googleClientProvider).value == null) return true;
    final l10n = context.l10n;
    return confirmRemoval(
      context,
      title: l10n.googleClientReplaceTitle,
      action: l10n.googleClientReplace,
      detail: l10n.googleClientForgetMessage,
    );
  }

  void _saved(BuildContext context) =>
      signingIn ? context.pop(true) : showToast(context, context.l10n.googleClientSaved);

  Future<void> _forget(BuildContext context, WidgetRef ref) async {
    final l10n = context.l10n;
    final sure = await confirmRemoval(
      context,
      title: l10n.googleClientForgetTitle,
      action: l10n.googleClientForget,
      detail: l10n.googleClientForgetMessage,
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
