// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

extension KeepFor on Ref {
  /// Keeps this provider [keep] after its last listener leaves, and as long when it is only
  /// read, never listened to (an item readied before its page shows). The function returned stops keeping it: it goes
  /// with its last listener.
  void Function() keepFor(Duration keep) {
    final link = keepAlive();
    var listened = false;
    Timer? timer;
    void closeLater() {
      timer?.cancel();
      timer = Timer(keep, () {
        if (!listened) link.close();
      });
    }

    closeLater();
    this
      ..onAddListener(() {
        listened = true;
        timer?.cancel();
      })
      ..onCancel(() {
        listened = false;
        closeLater();
      })
      ..onDispose(() => timer?.cancel());
    return link.close;
  }
}
