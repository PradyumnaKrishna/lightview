// SPDX-License-Identifier: GPL-3.0-or-later
import '../engine/engine_api.g.dart';

/// Keeps the screen out of screenshots and the recent-apps preview while anything
/// private shows. Several screens can hold it at once (the lock screen over the
/// Hidden page, say); it lifts when the last one releases it.
class SecureScreen {
  SecureScreen(this._api);

  final EngineHostApi _api;
  int _holders = 0;

  void hold() {
    if (_holders++ == 0) _api.setSecureScreen(true);
  }

  void release() {
    assert(_holders > 0, 'released more often than held');
    if (--_holders == 0) _api.setSecureScreen(false);
  }
}
