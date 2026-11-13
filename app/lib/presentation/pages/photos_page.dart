// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../common_strings.dart';
import '../folders/add_folder_page.dart';
import '../folders/folders_strings.dart';
import '../timeline/timeline_view.dart';

/// The Photos tab: the timeline, which draws under the status bar and keeps its own
/// insets. Before there is a library it leads to Sign in, the first run (the library's data in Drive), then Add a folder; signed out with a library, the timeline stays, under a banner (timeline.md).
/// With no app bar, it picks status-bar icons that read on its background.
class PhotosPage extends ConsumerWidget {
  const PhotosPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final account = ref.watch(accountProvider);
    final folders = ref.watch(libraryFoldersProvider);
    final Widget body;
    // A failed refresh keeps the page shown (the timeline stays mounted).
    if ((account.hasError && !account.hasValue) || (folders.hasError && !folders.hasValue)) {
      body = StateView.error(
        title: CommonStrings.loadFailed,
        action: AppButton(
          onPressed: () => ref
            ..invalidate(accountProvider)
            ..invalidate(libraryFoldersProvider),
          label: CommonStrings.tryAgain,
        ),
      );
    } else if (!account.hasValue || !folders.hasValue) {
      body = const StateView.loading();
    } else {
      body = switch ((account.requireValue != null, folders.requireValue.isNotEmpty)) {
        (false, false) => StateView.empty(
          icon: Icons.cloud_outlined,
          title: FoldersStrings.signInTitle,
          message: FoldersStrings.signInMessage,
          // A first sign-in looks for the library in Drive before Add a folder (onboarding.md).
          action: AppButton(
            onPressed: () async {
              if (await signIn(context) && context.mounted) await context.push(Routes.firstRun);
            },
            label: FoldersStrings.signIn,
          ),
        ),
        (true, false) => StateView.empty(
          icon: Icons.photo_library_outlined,
          title: 'No photos yet',
          message: 'Choose the Drive folder that holds your photos.',
          action: AppButton(onPressed: () => context.push(Routes.addFolder), label: FoldersStrings.addFolder),
        ),
        (false, true) => Column(
          children: [
            SafeArea(
              bottom: false,
              child: MaterialBanner(
                content: const Text('Signed out of Drive: new photos and originals wait'),
                backgroundColor: context.palette.raised,
                actions: [
                  AppButton(
                    emphasis: ButtonEmphasis.plain,
                    onPressed: () => signIn(context),
                    label: FoldersStrings.signIn,
                  ),
                ],
              ),
            ),
            Expanded(
              child: MediaQuery.removePadding(context: context, removeTop: true, child: const TimelineView()),
            ),
          ],
        ),
        (true, true) => const TimelineView(),
      };
    }
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: Theme.of(context).brightness == Brightness.dark ? SystemUiOverlayStyle.light : SystemUiOverlayStyle.dark,
      child: Scaffold(body: body),
    );
  }
}
