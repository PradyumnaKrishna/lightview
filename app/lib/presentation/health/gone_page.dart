// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/health.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

/// Hidden files are counted, never named.
class GonePage extends ConsumerStatefulWidget {
  const GonePage({super.key, this.folderId});

  /// The library folder whose files are listed; null for every one.
  final int? folderId;

  @override
  ConsumerState<GonePage> createState() => _GonePageState();
}

class _GonePageState extends ConsumerState<GonePage> {
  final Set<int> _selected = {};

  void _toggle(int id) => setState(() => _selected.contains(id) ? _selected.remove(id) : _selected.add(id));

  Future<void> _delete() async {
    final l10n = context.l10n;
    final sure = await confirm(
      context,
      title: l10n.healthGoneDeleteTitle(_selected.length),
      message: l10n.healthGoneDeleteMessage,
      action: l10n.commonDelete,
      destructive: true,
    );
    if (!sure || !mounted) return;
    final container = ProviderScope.containerOf(context);
    final result = await container.read(healthClientProvider).deleteGone(_selected);
    container
      ..invalidate(goneProvider(widget.folderId))
      ..invalidate(healthProvider)
      ..invalidate(libraryFoldersProvider);
    if (!mounted) return;
    switch (result.outcome) {
      case GoneDeletionOutcome.deleted:
        setState(_selected.clear);
        showToast(context, l10n.healthGoneDeleted(result.deleted));
      case GoneDeletionOutcome.walkRunning:
        showToast(context, l10n.healthGoneWalkRunning, kind: ToastKind.error);
      case GoneDeletionOutcome.sweepHeld:
        showToast(context, l10n.healthGoneSweepHeld, kind: ToastKind.error);
    }
  }

  @override
  Widget build(BuildContext context) {
    final folderId = widget.folderId;
    final gone = ref.watch(goneProvider(folderId));
    final folder = ref.watch(libraryFoldersProvider).value?.where((f) => f.id == folderId).firstOrNull;
    final selecting = _selected.isNotEmpty;
    final l10n = context.l10n;
    return PopScope(
      canPop: !selecting,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) setState(_selected.clear);
      },
      child: PageScaffold(
        title: selecting ? l10n.healthSelected(_selected.length) : l10n.healthGoneTitle,
        actions: [
          if (selecting)
            IconButton(
              icon: const Icon(Icons.delete_outline),
              tooltip: l10n.healthGoneDeleteTooltip,
              onPressed: _delete,
            ),
        ],
        body: AsyncBody(
          values: [gone],
          onRetry: () => ref.invalidate(goneProvider(folderId)),
          builder: (context) {
            final (:files, :hidden) = gone.requireValue;
            if (files.isEmpty && hidden == 0) {
              return StateView.empty(icon: Icons.check_circle_outline, title: l10n.healthNothingGone);
            }
            return ListView(
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, 0),
                  child: Text(l10n.healthGoneExplanation, style: context.textStyles.muted),
                ),
                if (folder != null) GroupTitle(folder.name, divider: false),
                for (final f in files)
                  ListRow(
                    icon: !selecting
                        ? Icons.insert_drive_file_outlined
                        : _selected.contains(f.id)
                        ? Icons.check_circle
                        : Icons.radio_button_unchecked,
                    iconColor: _selected.contains(f.id) ? context.palette.accent : null,
                    title: f.name,
                    subtitle: [
                      if (f.folder.isNotEmpty) f.folder,
                      formatBytes(l10n, f.bytes),
                      formatWhen(l10n, f.since),
                    ].join(' · '),
                    selected: _selected.contains(f.id),
                    onTap: selecting ? () => _toggle(f.id) : null,
                    onLongPress: () => _toggle(f.id),
                  ),
                if (hidden > 0) ListRow(icon: Icons.visibility_off_outlined, title: l10n.healthHiddenItems(hidden)),
              ],
            );
          },
        ),
      ),
    );
  }
}
