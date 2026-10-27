// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import 'secure_screen.dart';

/// Covers [child] until the user gives the device credential, when the app lock is
/// on: as the app opens, and when it returns after [timeout] in the background.
///
/// It is a gate in the app, not encryption: files on the phone are protected by the
/// device's own storage encryption.
class AppLock extends StatefulWidget {
  const AppLock({
    super.key,
    required this.api,
    required this.statusStream,
    required this.secureScreen,
    required this.child,
    this.timeout = const Duration(minutes: 1),
  });

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;
  final Widget child;
  final Duration timeout;

  @override
  State<AppLock> createState() => _AppLockState();
}

class _AppLockState extends State<AppLock> with WidgetsBindingObserver {
  StreamSubscription<StatusMessage>? _status;

  /// Null until the first status says whether the lock is on, so nothing shows early.
  bool? _enabled;
  bool _locked = true;
  bool _secureHeld = false;
  bool _asking = false;
  DateTime? _backgroundSince;

  bool get _showingLock => _enabled == true && _locked;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _status = widget.statusStream.listen((status) {
      if (status.appLock == _enabled) return;
      final first = _enabled == null;
      setState(() {
        _enabled = status.appLock;
        // Locked as the app opens; turning the lock on in settings does not lock the open app.
        _locked = first && status.appLock;
        _syncSecure();
      });
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    unawaited(_status?.cancel());
    if (_secureHeld) widget.secureScreen.release();
    super.dispose();
  }

  /// Holds the screenshot block exactly while the lock screen shows, and asks for the
  /// credential when it appears.
  void _syncSecure() {
    if (_showingLock && !_secureHeld) {
      widget.secureScreen.hold();
      _secureHeld = true;
      WidgetsBinding.instance.addPostFrameCallback((_) => _unlock());
    } else if (!_showingLock && _secureHeld) {
      widget.secureScreen.release();
      _secureHeld = false;
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (_enabled != true) return;
    if (state == AppLifecycleState.paused || state == AppLifecycleState.hidden) {
      _backgroundSince ??= DateTime.now();
    } else if (state == AppLifecycleState.resumed) {
      final since = _backgroundSince;
      _backgroundSince = null;
      // The credential prompt itself sends the app to the background briefly.
      if (!_asking && since != null && DateTime.now().difference(since) >= widget.timeout) {
        setState(() {
          _locked = true;
          _syncSecure();
        });
      }
    }
  }

  Future<void> _unlock() async {
    if (_asking || !mounted || !_showingLock) return;
    _asking = true;
    final outcome = await widget.api.authenticate('Unlock Light View');
    _asking = false;
    if (!mounted) return;
    if (outcome == AuthOutcome.unavailable) {
      // With no screen lock there is nothing to check; say so rather than lock the user out.
      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
        const SnackBar(
          content: Text('This phone has no screen lock, so the app lock cannot work. Set one in Android settings.'),
        ),
      );
    }
    if (outcome != AuthOutcome.failed) {
      setState(() {
        _locked = false;
        _syncSecure();
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final enabled = _enabled;
    if (enabled == null) return const ColoredBox(color: Colors.black);
    if (!enabled || !_locked) return widget.child;
    return Scaffold(
      body: Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Icon(Icons.lock_outline, size: 64),
            const SizedBox(height: 16),
            const Text('Light View is locked'),
            const SizedBox(height: 16),
            FilledButton.icon(onPressed: _unlock, icon: const Icon(Icons.fingerprint), label: const Text('Unlock')),
          ],
        ),
      ),
    );
  }
}
