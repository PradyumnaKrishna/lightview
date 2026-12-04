// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/scope.dart';
import '../../infrastructure/engine/clients.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../timeline/timeline_view.dart';

/// Keyed by the reason the phone's prompt shows.
final _unlockProvider = FutureProvider.autoDispose.family(
  (ref, String reason) => ref.watch(deviceClientProvider).authenticate(reason),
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
        if (ref.read(_unlockProvider(context.l10n.libraryHiddenUnlockReason)).isLoading) return;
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
      appBar: AppBar(title: Text(context.l10n.libraryHidden)),
      body: switch (ref.watch(_unlockProvider(context.l10n.libraryHiddenUnlockReason))) {
        AsyncValue(isLoading: true) => const StateView.loading(),
        AsyncData(value: AuthOutcome.passed || AuthOutcome.unavailable) => TimelineView(
          scope: hiddenScope,
          emptyTitle: context.l10n.libraryNothingHidden,
        ),
        _ => StateView.empty(
          icon: Icons.lock_outline,
          title: context.l10n.libraryHiddenLocked,
          action: AppButton(onPressed: () => ref.invalidate(_unlockProvider), label: context.l10n.libraryUnlock),
        ),
      },
    );
  }
}
