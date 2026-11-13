// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/health.dart';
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
import '../common_strings.dart';
import 'health_strings.dart';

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
    final n = _selected.length;
    final sure = await confirm(
      context,
      title: 'Delete $n file${n == 1 ? '' : 's'} from this phone?',
      message: 'Their previews and details go too. Drive isn\'t changed. If one comes back to Drive, it\'s read again.',
      action: 'Delete',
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
        showToast(context, 'Deleted ${result.deleted} file${result.deleted == 1 ? '' : 's'}');
      case GoneDeletionOutcome.walkRunning:
        showToast(context, 'Not while Drive is being checked. Try again after.', kind: ToastKind.error);
      case GoneDeletionOutcome.sweepHeld:
        showToast(context, 'Answer the missing files in Library health first', kind: ToastKind.error);
    }
  }

  @override
  Widget build(BuildContext context) {
    final folderId = widget.folderId;
    final gone = ref.watch(goneProvider(folderId));
    final folder = ref.watch(libraryFoldersProvider).value?.where((f) => f.id == folderId).firstOrNull;
    final selecting = _selected.isNotEmpty;
    return PopScope(
      canPop: !selecting,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) setState(_selected.clear);
      },
      child: PageScaffold(
        title: selecting ? '${_selected.length} selected' : HealthStrings.gone,
        actions: [
          if (selecting)
            IconButton(icon: const Icon(Icons.delete_outline), tooltip: 'Delete from this phone', onPressed: _delete),
        ],
        body: AsyncBody(
          values: [gone],
          errorTitle: CommonStrings.loadFailed,
          retryLabel: CommonStrings.tryAgain,
          onRetry: () => ref.invalidate(goneProvider(folderId)),
          builder: (context) {
            final (:files, :hidden) = gone.requireValue;
            if (files.isEmpty && hidden == 0) {
              return const StateView.empty(icon: Icons.check_circle_outline, title: 'Nothing gone');
            }
            return ListView(
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, 0),
                  child: Text(
                    'Hidden on this phone. They come back if Drive has them again, or are deleted from this phone '
                    'after 30 days. Touch and hold to delete them now.',
                    style: context.textStyles.muted,
                  ),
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
                    subtitle:
                        '${f.folder.isEmpty ? '' : '${f.folder} · '}${formatBytes(f.bytes)} · ${formatWhen(f.since)}',
                    selected: _selected.contains(f.id),
                    onTap: selecting ? () => _toggle(f.id) : null,
                    onLongPress: () => _toggle(f.id),
                  ),
                if (hidden > 0) ListRow(icon: Icons.visibility_off_outlined, title: HealthStrings.hiddenItems(hidden)),
              ],
            );
          },
        ),
      ),
    );
  }
}
