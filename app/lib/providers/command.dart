// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show ProviderListenable, ProviderOrFamily;

typedef Read = T Function<T>(ProviderListenable<T> provider);

extension Command on Ref {
  /// A command that throws refreshes nothing. Both go through the container, never this Ref: a notifier
  /// rebuilds while the engine works, or is asked after its page closed (an Undo), and its Ref throws then.
  Future<T> command<T>(Future<T> Function(Read read) command, {List<ProviderOrFamily> refresh = const []}) async {
    final container = this.container;
    final result = await command(container.read);
    for (final p in refresh) {
      container.invalidate(p);
    }
    return result;
  }
}
