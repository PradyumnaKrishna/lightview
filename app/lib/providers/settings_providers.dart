// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/settings.dart';
import 'engine_providers.dart';

final settingsProvider = StreamNotifierProvider<Settings, AppSettings>(Settings.new);

class Settings extends StreamNotifier<AppSettings> {
  @override
  Stream<AppSettings> build() => ref.watch(settingsClientProvider).settings();

  /// Shows once the engine echoes it.
  Future<void> change(SettingChange change) => ref.container.read(settingsClientProvider).updateSettings(change);

  Future<Set<DataKind>> mobileConsentNeeded(NowAction action) =>
      ref.container.read(settingsClientProvider).mobileConsentNeeded(action);
}
