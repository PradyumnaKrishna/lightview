// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/first_frame.dart';
import '../../ui/palette.dart';
import '../common_text.dart';
import '../folders/folders_text.dart';
import '../folders/sign_in.dart';
import '../timeline/timeline_view.dart';

/// The Photos tab: the timeline, which draws under the status bar and keeps its own
/// insets. It shows as soon as the library has items, from the catalog alone; signed out,
/// under a banner (timeline.md). Before there are items it leads to Sign in, the first run
/// (the library's data in Drive), then Add a folder, which only then needs the account and folders.
/// With no app bar, it picks status-bar icons that read on its background.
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

/// The library has no items yet: Sign in, Add a folder, or the empty timeline once it has folders.
class _NoItems extends ConsumerWidget {
  const _NoItems();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final account = ref.watch(accountProvider);
    final folders = ref.watch(libraryFoldersProvider);
    if ((account.hasError && !account.hasValue) || (folders.hasError && !folders.hasValue)) {
      return StateView.error(
        title: loadFailed,
        action: AppButton(
          onPressed: () => ref
            ..invalidate(accountProvider)
            ..invalidate(libraryFoldersProvider),
          label: tryAgain,
        ),
      );
    }
    if (!account.hasValue || !folders.hasValue) return const StateView.loading();
    return switch ((account.requireValue != null, folders.requireValue.isNotEmpty)) {
      (false, false) => StateView.empty(
        icon: Icons.cloud_outlined,
        title: signInTitle,
        message: signInMessage,
        // A first sign-in looks for the library in Drive before Add a folder (onboarding.md).
        action: AppButton(
          onPressed: () async {
            if (await signIn(context) && context.mounted) await context.push(Routes.firstRun);
          },
          label: 'Sign in',
        ),
      ),
      (true, false) => StateView.empty(
        icon: Icons.photo_library_outlined,
        title: 'No photos yet',
        message: 'Choose the Drive folder that holds your photos.',
        action: AppButton(onPressed: () => context.push(Routes.addFolder), label: 'Add a folder'),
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
          content: const Text('Signed out of Drive: new photos and originals wait'),
          backgroundColor: context.palette.raised,
          actions: [AppButton(emphasis: ButtonEmphasis.plain, onPressed: () => signIn(context), label: 'Sign in')],
        ),
      ),
    Expanded(
      key: const ValueKey('timeline'),
      child: MediaQuery.removePadding(context: context, removeTop: signedOut, child: const TimelineView()),
    ),
  ],
);
