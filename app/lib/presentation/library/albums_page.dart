// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/album.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

class AlbumsPage extends ConsumerWidget {
  const AlbumsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) => Scaffold(
    appBar: AppBar(title: Text(context.l10n.libraryAlbums)),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: () async {
        final name = await askAlbumName(context, title: context.l10n.commonNewAlbum, action: context.l10n.commonCreate);
        if (name == null) return;
        final id = await ref.read(choicesClientProvider).createAlbum(name);
        ref.invalidate(albumsProvider);
        if (id == null && context.mounted) {
          showToast(context, albumNotChangedText(context.l10n, AlbumChange.invalidName), kind: ToastKind.error);
        }
      },
      icon: const Icon(Icons.add),
      label: Text(context.l10n.commonNewAlbum),
    ),
    // A refresh keeps the albums shown; the loading and error views come only before the first.
    body: switch (ref.watch(albumsProvider)) {
      AsyncValue(value: final albums?) when albums.isEmpty => StateView.empty(
        icon: Icons.photo_album_outlined,
        title: context.l10n.libraryNoAlbums,
      ),
      AsyncValue(value: final albums?) => GridView.extent(
        maxCrossAxisExtent: 200,
        childAspectRatio: 0.8,
        padding: EdgeInsets.fromLTRB(
          Space.l,
          Space.l,
          Space.l,
          MediaQuery.paddingOf(context).bottom + Space.l + minTouchTarget + Space.xxl,
        ),
        mainAxisSpacing: Space.m,
        crossAxisSpacing: Space.m,
        children: [for (final album in albums) _AlbumCard(album: album)],
      ),
      AsyncError() => StateView.error(
        title: context.l10n.commonLoadFailed,
        action: AppButton(onPressed: () => ref.invalidate(albumsProvider), label: context.l10n.commonTryAgain),
      ),
      _ => const StateView.loading(),
    },
  );
}

class _AlbumCard extends StatelessWidget {
  const _AlbumCard({required this.album});

  final AlbumSummary album;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return InkWell(
      borderRadius: BorderRadius.circular(Radii.m),
      onTap: () => context.push(Routes.album(album.id)),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          // A placeholder where a cover would go: album covers aren't made yet.
          Expanded(
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: context.palette.placeholder,
                borderRadius: BorderRadius.circular(Radii.m),
              ),
              child: const SizedBox.expand(),
            ),
          ),
          const SizedBox(height: Space.s),
          Text(album.name, style: text.titleSmall, maxLines: 1, overflow: TextOverflow.ellipsis),
          Text(context.l10n.libraryAlbumItems(album.count), style: text.bodySmall),
        ],
      ),
    );
  }
}

Future<String?> askAlbumName(
  BuildContext context, {
  required String title,
  required String action,
  String initial = '',
}) => askText(
  context,
  title: title,
  action: action,
  label: context.l10n.libraryAlbumName,
  initial: initial,
  maxLength: 100,
);

String albumNotChangedText(AppLocalizations l10n, AlbumChange change) => switch (change) {
  AlbumChange.gone => l10n.libraryAlbumGone,
  AlbumChange.invalidName => l10n.libraryAlbumInvalidName,
  AlbumChange.notReady => l10n.libraryAlbumNotReady,
  AlbumChange.done => '',
};
