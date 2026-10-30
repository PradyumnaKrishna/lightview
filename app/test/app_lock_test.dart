// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/lock/app_lock.dart';
import 'package:light_view/lock/secure_screen.dart';

StatusMessage _status({required bool appLock}) => StatusMessage(
  folders: [],
  indexing: false,
  dailyBudgetBytes: 1,
  mobileData: MobileDataChoice.openedOnly,
  previewScope: PreviewScopeChoice.all,
  pausedUntilMillis: null,
  workInForeground: true,
  groupByDate: true,
  originalCacheBytes: 1000000000,
  downloadedTodayBytes: 0,
  mastersWhileChargingOnly: true,
  downloadsPaused: false,
  downloadingPreviews: false,
  keptMasterBytes: 0,
  appLock: appLock,
  choicesGeneration: 0,
  problemFiles: 0,
  unlistedFolders: 0,
  storagePaused: false,
);

class _FakeApi extends EngineHostApi {
  final answers = <Completer<AuthOutcome>>[];

  @override
  Future<AuthOutcome> authenticate(String title) {
    final answer = Completer<AuthOutcome>();
    answers.add(answer);
    return answer.future;
  }

  @override
  Future<void> setSecureScreen(bool secure) async {}
}

void main() {
  testWidgets('with the lock on, the app stays covered until the credential is given', (tester) async {
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: AppLock(
          api: api,
          statusStream: Stream.value(_status(appLock: true)),
          secureScreen: SecureScreen(api),
          child: const Text('library'),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();
    expect(find.text('library'), findsNothing);

    api.answers.single.complete(AuthOutcome.passed);
    await tester.pumpAndSettle();

    expect(find.text('library'), findsOneWidget);
  });
}
