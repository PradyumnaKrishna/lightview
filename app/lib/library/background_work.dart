// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';

/// Says when battery management keeps indexing from running while the app is
/// closed, with a button to Android's exemption prompt. Hidden once allowed.
///
/// The state changes outside the app (power saving, system settings), so it is
/// asked again whenever the app comes back to the foreground.
class BackgroundWorkCard extends StatefulWidget {
  const BackgroundWorkCard({super.key, required this.api});

  final EngineHostApi api;

  @override
  State<BackgroundWorkCard> createState() => _BackgroundWorkCardState();
}

class _BackgroundWorkCardState extends State<BackgroundWorkCard> {
  late final AppLifecycleListener _lifecycle;
  BackgroundWorkState? _state;

  @override
  void initState() {
    super.initState();
    _lifecycle = AppLifecycleListener(onResume: _refresh);
    _refresh();
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  Future<void> _refresh() => _show(widget.api.backgroundWork());

  Future<void> _show(Future<BackgroundWorkState> state) async {
    final value = await state;
    if (mounted) setState(() => _state = value);
  }

  @override
  Widget build(BuildContext context) {
    final message = switch (_state) {
      null || BackgroundWorkState.allowed => null,
      BackgroundWorkState.limited =>
        'Android may hold indexing back for hours while Light View is closed. '
            'Allow it to run in the background so the library finishes sooner.',
      BackgroundWorkState.blocked => 'Power saving or battery restrictions stop indexing while Light View is closed.',
    };
    if (message == null) return const SizedBox.shrink();
    final colors = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Card(
        color: colors.tertiaryContainer,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 8, 4),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Icon(Icons.battery_alert_outlined, color: colors.onTertiaryContainer),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Text(message, style: TextStyle(color: colors.onTertiaryContainer)),
                  ),
                ],
              ),
              Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: () => _show(widget.api.allowBackgroundWork()),
                  child: const Text('Allow background work'),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
