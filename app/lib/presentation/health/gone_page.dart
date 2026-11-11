// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'health_strings.dart';

/// The files complete checks no longer find in Drive, in library folder [folderId] or in
/// all: hidden on this phone, never deleted, and back if Drive has them again,
/// so there is nothing to do here but look. Hidden files are counted, never named.
class GonePage extends ConsumerWidget {
  const GonePage({super.key, this.folderId});

  /// The library folder whose files are listed; null for every one.
  final int? folderId;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final gone = ref.watch(goneProvider(folderId));
    final folder = ref.watch(libraryFoldersProvider).value?.where((f) => f.id == folderId).firstOrNull;
    return PageScaffold(
      title: HealthStrings.gone,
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
                  'Hidden on this phone, not deleted. They come back if Drive has them again.',
                  style: TextStyle(color: context.palette.muted),
                ),
              ),
              if (folder != null) GroupTitle(folder.name, divider: false),
              for (final f in files)
                ListRow(
                  icon: Icons.insert_drive_file_outlined,
                  title: f.name,
                  subtitle:
                      '${f.folder.isEmpty ? '' : '${f.folder} · '}${formatBytes(f.bytes)} · ${formatWhen(f.since)}',
                ),
              if (hidden > 0) ListRow(icon: Icons.visibility_off_outlined, title: HealthStrings.hiddenItems(hidden)),
            ],
          );
        },
      ),
    );
  }
}
