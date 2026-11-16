// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/scope.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../timeline/timeline_view.dart';
import 'library_strings.dart';

/// The device credential for Hidden: asked when the page opens and again on each return
/// to it from the background.
final _unlockProvider = FutureProvider.autoDispose(
  (ref) => ref.watch(deviceClientProvider).authenticate('Show hidden items'),
);

/// Asks for the device credential on every visit, even right after the app was unlocked,
/// and blocks screenshots even before unlocking.
class HiddenPage extends ConsumerStatefulWidget {
  const HiddenPage({super.key});

  @override
  ConsumerState<HiddenPage> createState() => _HiddenPageState();
}

class _HiddenPageState extends ConsumerState<HiddenPage> {
  late final AppLifecycleListener _lifecycle;

  @override
  void initState() {
    super.initState();
    // Leaving the app ends the visit: back to this page, from the viewer too, and locked.
    // Not while the credential is being asked: where the phone asks in a screen of its own,
    // that hides the app, and asking again then would loop.
    _lifecycle = AppLifecycleListener(
      onHide: () {
        if (ref.read(_unlockProvider).isLoading) return;
        final route = ModalRoute.of(context);
        Navigator.of(context).popUntil((r) => r == route);
        ref.invalidate(_unlockProvider);
      },
    );
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    ref.watch(secureScreenProvider);
    return Scaffold(
      appBar: AppBar(title: const Text(LibraryStrings.hidden)),
      body: switch (ref.watch(_unlockProvider)) {
        AsyncValue(isLoading: true) => const StateView.loading(),
        AsyncData(value: AuthOutcome.passed || AuthOutcome.unavailable) => const TimelineView(
          scope: hiddenScope,
          emptyTitle: 'Nothing hidden',
          emptyMessage: null,
        ),
        _ => StateView.empty(
          icon: Icons.lock_outline,
          title: 'Hidden items are locked',
          action: AppButton(onPressed: () => ref.invalidate(_unlockProvider), label: 'Unlock'),
        ),
      },
    );
  }
}
