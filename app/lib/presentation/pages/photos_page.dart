// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/first_frame.dart';
import '../../ui/palette.dart';
import '../folders/sign_in.dart';
import '../onboarding/phone_photos.dart';
import '../timeline/timeline_view.dart';

class PhotosPage extends ConsumerWidget {
  const PhotosPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final index = ref.watch(libraryIndexProvider(timelineScope));
    final loading = !index.hasValue && !index.hasError;
    final hasItems = (index.value?.itemCount ?? 0) > 0;
    if (!loading && !hasItems) WidgetsBinding.instance.addPostFrameCallback((_) => showFirstFrame());
    final Widget body;
    if (loading) {
      body = const StateView.loading();
    } else if (index.hasError || hasItems) {
      body = _timeline(
        context,
        ref,
        signedOut: ref.watch(accountProvider.select((a) => a.hasValue && a.value == null)),
      );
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
    final library = folders.requireValue;
    if (library.isEmpty) return const PhotosWhere();
    // Signing out of Drive leaves the phone's own photos as they were.
    return _timeline(context, ref, signedOut: account.requireValue == null && library.any((f) => !f.onPhone));
  }
}

/// One shape signed in or out, so the timeline keeps its place and decodes when the account answers.
Widget _timeline(BuildContext context, WidgetRef ref, {required bool signedOut}) => Column(
  children: [
    const PhoneAccessBanner(),
    if (signedOut)
      SafeArea(
        bottom: false,
        child: MaterialBanner(
          content: Text(context.l10n.photosSignedOutBanner),
          backgroundColor: context.palette.raised,
          actions: [
            AppButton(
              emphasis: ButtonEmphasis.plain,
              onPressed: () => signIn(context, ref),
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
