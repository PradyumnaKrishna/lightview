// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'engine_api.g.dart';

/// The engine's status as one stream for the whole app, giving every new listener the
/// latest status at once.
///
/// The engine sends a status only when something changes, so a page built later (a
/// pushed page, or the app lock after a rebuild) would otherwise wait, blank, for the
/// next change. The engine's stream is listened to at once and for the app's lifetime,
/// so call this only after `WidgetsFlutterBinding.ensureInitialized()`.
Stream<StatusMessage> sharedStatus(Stream<StatusMessage> engine) {
  StatusMessage? latest;
  final updates = StreamController<StatusMessage>.broadcast();
  engine.listen((status) {
    latest = status;
    updates.add(status);
  }, onError: updates.addError);
  return Stream<StatusMessage>.multi((listener) {
    final current = latest;
    if (current != null) listener.add(current);
    final subscription = updates.stream.listen(listener.add, onError: listener.addError, onDone: listener.close);
    listener.onCancel = subscription.cancel;
  }, isBroadcast: true);
}
