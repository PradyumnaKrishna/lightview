// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/first_frame.dart';
import '../../ui/palette.dart';
import '../folders/sign_in.dart';
import '../timeline/timeline_view.dart';

class PhotosPage extends ConsumerWidget {
  const PhotosPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final index = ref.watch(libraryIndexProvider(timelineScope));
    final loading = !index.hasValue && !index.hasError;
    final hasItems = (index.value?.itemCount ?? 0) > 0;
    // With items, the timeline shows the first frame once its thumbnails are decoded; otherwise nothing is worth waiting for.
    if (!loading && !hasItems) WidgetsBinding.instance.addPostFrameCallback((_) => showFirstFrame());
    final Widget body;
    if (loading) {
      body = const StateView.loading();
    } else if (index.hasError || hasItems) {
      body = _timeline(context, signedOut: ref.watch(accountProvider.select((a) => a.hasValue && a.value == null)));
    } else {
      body = const _NoItems();
    }
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: Theme.of(context).brightness == Brightness.dark ? SystemUiOverlayStyle.light : SystemUiOverlayStyle.dark,
      child: Scaffold(body: body),
    );
  }
}

class _NoItems extends ConsumerWidget {
  const _NoItems();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final account = ref.watch(accountProvider);
    final folders = ref.watch(libraryFoldersProvider);
    if ((account.hasError && !account.hasValue) || (folders.hasError && !folders.hasValue)) {
      return StateView.error(
        title: context.l10n.commonLoadFailed,
        action: AppButton(
          onPressed: () => ref
            ..invalidate(accountProvider)
            ..invalidate(libraryFoldersProvider),
          label: context.l10n.commonTryAgain,
        ),
      );
    }
    if (!account.hasValue || !folders.hasValue) return const StateView.loading();
    return switch ((account.requireValue != null, folders.requireValue.isNotEmpty)) {
      (false, false) => StateView.empty(
        icon: Icons.cloud_outlined,
        title: context.l10n.foldersSignInTitle,
        message: context.l10n.foldersSignInMessage,
        action: AppButton(
          onPressed: () async {
            if (await signIn(context) && context.mounted) await context.push(Routes.firstRun);
          },
          label: context.l10n.commonSignIn,
        ),
      ),
      (true, false) => StateView.empty(
        icon: Icons.photo_library_outlined,
        title: context.l10n.photosNoFolderTitle,
        message: context.l10n.photosNoFolderMessage,
        action: AppButton(onPressed: () => context.push(Routes.addFolder), label: context.l10n.foldersAddTitle),
      ),
      (final signedIn, true) => _timeline(context, signedOut: !signedIn),
    };
  }
}

/// One shape whether signed out or not, so the timeline keeps its place and decodes when the account answers after it shows.
Widget _timeline(BuildContext context, {required bool signedOut}) => Column(
  children: [
    if (signedOut)
      SafeArea(
        bottom: false,
        child: MaterialBanner(
          content: Text(context.l10n.photosSignedOutBanner),
          backgroundColor: context.palette.raised,
          actions: [
            AppButton(
              emphasis: ButtonEmphasis.plain,
              onPressed: () => signIn(context),
              label: context.l10n.commonSignIn,
            ),
          ],
        ),
      ),
    Expanded(
      key: const ValueKey('timeline'),
      child: MediaQuery.removePadding(
        context: context,
        removeTop: signedOut,
        child: TimelineView(
          emptyTitle: context.l10n.timelineEmptyTitle,
          emptyMessage: context.l10n.timelineEmptyMessage,
        ),
      ),
    ),
  ],
);
