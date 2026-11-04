// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/scope.dart';
import '../../infrastructure/engine/engine_client.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/state_view.dart';
import '../timeline/timeline_view.dart';
import 'library_strings.dart';

/// The device credential for Hidden: asked when the page opens and again on each return
/// to it from the background.
final _unlockProvider = FutureProvider.autoDispose(
  (ref) => ref.watch(engineProvider).authenticate(LibraryStrings.showHidden),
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
    _lifecycle = AppLifecycleListener(
      onHide: () {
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
          emptyTitle: LibraryStrings.noHidden,
          emptyMessage: null,
        ),
        _ => StateView.empty(
          icon: Icons.lock_outline,
          title: LibraryStrings.hiddenLocked,
          action: FilledButton(
            onPressed: () => ref.invalidate(_unlockProvider),
            child: const Text(LibraryStrings.unlock),
          ),
        ),
      },
    );
  }
}
