// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/media_item.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../timeline/phone_thumbnail.dart';
import '../timeline/timeline_text.dart';
import '../timeline/timeline_thumbnails.dart';
import '../timeline/timeline_view.dart';

/// The phone's photos in Android's trash. Android empties it 30 days after each went in, so the only action
/// here is Restore, which Android asks about too.
class TrashPage extends ConsumerStatefulWidget {
  const TrashPage({super.key});

  @override
  ConsumerState<TrashPage> createState() => _TrashPageState();
}

class _TrashPageState extends ConsumerState<TrashPage> {
  final _selected = <String>{};

  Future<void> _restore() async {
    final ids = Set.of(_selected);
    if (await moveToTrash(context, ref, ids, trashed: false) > 0 && mounted) {
      setState(_selected.clear);
      ref.invalidate(trashProvider);
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final trash = ref.watch(trashProvider);
    final load = ref.read(libraryClientProvider).phoneThumbnail;
    final thisYear = DateTime.now().year;
    return PageScaffold(
      title: l10n.trashTitle,
      body: AsyncBody(
        values: [trash],
        onRetry: () => ref.invalidate(trashProvider),
        builder: (context) {
          final items = trash.requireValue;
          if (items.isEmpty) {
            return StateView.empty(
              icon: Icons.delete_outline_rounded,
              title: l10n.trashEmptyTitle,
              message: l10n.trashEmptyMessage,
            );
          }
          return Column(
            children: [
              Expanded(
                child: GridView.builder(
                  gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
                    maxCrossAxisExtent: TimelineView.defaultTile,
                    mainAxisSpacing: 2,
                    crossAxisSpacing: 2,
                  ),
                  itemCount: items.length,
                  itemBuilder: (context, i) {
                    final item = items[i];
                    final video = item.kind == MediaKind.video;
                    void toggle() => setState(
                      () => _selected.contains(item.id) ? _selected.remove(item.id) : _selected.add(item.id),
                    );
                    return MediaTile(
                      image: PhoneThumbnail(item.id, thumbnailShortSide, load),
                      label: tileLabel(l10n, video: video, at: item.capturedAt, thisYear: thisYear),
                      video: video,
                      selecting: true,
                      selected: _selected.contains(item.id),
                      onTap: toggle,
                    );
                  },
                ),
              ),
              if (_selected.isNotEmpty)
                SafeArea(
                  top: false,
                  child: Padding(
                    padding: const EdgeInsets.all(Space.l),
                    child: AppButton(label: l10n.trashRestore, onPressed: _restore),
                  ),
                ),
            ],
          );
        },
      ),
    );
  }
}
