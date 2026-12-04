// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:clock/clock.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/outcome.dart';
import '../domain/models/settings.dart';
import '../domain/models/storage_use.dart';
import '../infrastructure/engine/clients.dart';
import 'command.dart';
import 'engine_providers.dart';

/// Its state is when the credential last passed; null before.
final deviceProvider = NotifierProvider<Device, DateTime?>(Device.new);

class Device extends Notifier<DateTime?> {
  @override
  DateTime? build() => null;

  /// True once given, or when the phone has no screen lock: the user chose none, so nothing is guarded.
  Future<bool> unlock(String reason) async {
    final outcome = await ref.command((read) => read(deviceClientProvider).authenticate(reason));
    if (outcome == AuthOutcome.passed) state = clock.now();
    return outcome != AuthOutcome.failed;
  }

  /// The phone keeps a recovery key's text only within two minutes of an unlock, and a flow's dialogs can outlast
  /// that. One given in the last minute counts, so a flow that has just asked doesn't ask twice.
  Future<bool> unlockToKeep(String reason) async {
    if (state case final at? when clock.now().difference(at) < const Duration(minutes: 1)) return true;
    return unlock(reason);
  }

  Future<void> setSecureScreen({required bool on}) =>
      ref.command((read) => read(deviceClientProvider).setSecureScreen(on: on));

  /// Cleared from the clipboard after a minute.
  Future<void> copySecret(String text) => ref.command((read) => read(deviceClientProvider).copySecret(text));

  Future<void> shareDiagnostics(String preface) =>
      ref.command((read) => read(deviceClientProvider).shareDiagnostics(preface));
}

final hiddenUnlockProvider = FutureProvider.autoDispose.family(
  (ref, String reason) => ref.watch(deviceClientProvider).authenticate(reason),
);

final storageProvider = AsyncNotifierProvider.autoDispose<Storage, StorageUse>(Storage.new);

class Storage extends AsyncNotifier<StorageUse> {
  @override
  Future<StorageUse> build() => ref.watch(deviceClientProvider).storage();

  Future<int> clearOriginalCache() =>
      ref.command((read) => read(deviceClientProvider).clearOriginalCache(), refresh: [storageProvider]);
}

final previewEstimatesProvider = AsyncNotifierProvider.autoDispose<PreviewEstimates, List<PreviewEstimate>>(
  PreviewEstimates.new,
);

class PreviewEstimates extends AsyncNotifier<List<PreviewEstimate>> {
  @override
  Future<List<PreviewEstimate>> build() => ref.watch(deviceClientProvider).previewEstimates();

  Future<void> keep(PreviewScope scope) => ref.command(
    (read) => read(settingsClientProvider).updateSettings(SetPreviewScope(scope)),
    refresh: [previewEstimatesProvider],
  );

  Future<Outcome<void>> downloadNow({bool onMobileData = false}) => ref.command(
    (read) => read(deviceClientProvider).downloadPreviewsNow(onMobileData: onMobileData),
    refresh: [previewEstimatesProvider],
  );
}
