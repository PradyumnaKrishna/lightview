// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/sync.dart';
import 'backup_providers.dart';
import 'command.dart';
import 'engine_providers.dart';

/// The one listener of its channel, while anything watches it.
final syncStatusProvider = StreamNotifierProvider.autoDispose<Sync, SyncStatus>(Sync.new);

class Sync extends StreamNotifier<SyncStatus> {
  @override
  Stream<SyncStatus> build() => ref.watch(syncClientProvider).syncStatus();

  Future<TurnOn> turnOn({String? passphrase}) =>
      ref.command((read) => read(syncClientProvider).turnOn(passphrase: passphrase));

  Future<void> turnOff() => ref.command((read) => read(syncClientProvider).turnOff());

  Future<SyncStatus> syncNow({bool onMobileData = false}) =>
      ref.command((read) => read(syncClientProvider).syncNow(onMobileData: onMobileData));

  Future<void> cancelSync() => ref.command((read) => read(syncClientProvider).cancelSync());

  Future<void> cancelIntent(int id) => ref.command((read) => read(syncClientProvider).cancelIntent(id));

  Future<DeleteDriveData> deleteDriveData() => ref.command((read) => read(syncClientProvider).deleteDriveData());

  Future<bool?> findDriveData() => ref.command((read) => read(syncClientProvider).findDriveData());

  /// The recovery key, which may be replaced, is read again too.
  Future<RemoveDevice> removeDevice(String stream) => ref.command(
    (read) => read(syncClientProvider).removeDevice(stream),
    refresh: [syncDevicesProvider, passphraseStateProvider],
  );
}

/// Null while sync is off or has none. Moves only as it changes, not with a run's progress.
final syncProblemProvider = Provider.autoDispose<SyncTrouble?>(
  (ref) => ref.watch(
    syncStatusProvider.select(
      (s) => switch (s.value) {
        SyncStatus(on: true, problem: final problem?, :final problemDevice) when problem.needsOwner => (
          problem: problem,
          device: problemDevice,
        ),
        _ => null,
      },
    ),
  ),
);

final syncDriveDataProvider = FutureProvider.autoDispose((ref) {
  ref
    ..refreshOnSyncToggle()
    ..refreshWhenIntentsEnd(SyncIntentKind.deleteAll);
  return ref.watch(syncClientProvider).driveDataExists();
});

final driveSpaceProvider = FutureProvider.autoDispose((ref) {
  ref
    ..refreshOnSyncToggle()
    ..refreshWhenIntentsEnd(SyncIntentKind.deleteAll);
  return ref.watch(syncClientProvider).driveSpace();
});

/// Read again as removals come and go: a removal done is a device gone from Drive.
final syncDevicesProvider = FutureProvider.autoDispose((ref) {
  ref
    ..refreshOnSyncToggle()
    ..listen(
      syncStatusProvider.select(
        (s) => [
          for (final i in s.value?.intents ?? const <SyncIntent>[])
            if (i.kind == SyncIntentKind.remove) i.id,
        ].join(','),
      ),
      (_, _) => ref.invalidateSelf(),
    );
  return ref.watch(syncClientProvider).devices();
});

extension on Ref {
  /// Builds this provider again when sync is turned on or off, but not on the status's
  /// first value or a run's progress.
  void refreshOnSyncToggle() => listen(syncStatusProvider.select((s) => s.value?.on), (before, now) {
    if (before != null && before != now) invalidateSelf();
  });

  void refreshWhenIntentsEnd(SyncIntentKind kind) =>
      listen(syncStatusProvider.select((s) => s.value?.intents.any((i) => i.kind == kind)), (was, now) {
        if (was == true && now == false) invalidateSelf();
      });
}
