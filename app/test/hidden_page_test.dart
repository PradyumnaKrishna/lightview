// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/collections.dart';
import 'package:light_view/lock/secure_screen.dart';

/// Answers the credential prompt with [outcome] and records what was asked for.
class _FakeApi extends EngineHostApi {
  _FakeApi(this.outcome);

  AuthOutcome outcome;
  var hiddenListed = false;
  final secure = <bool>[];

  @override
  Future<AuthOutcome> authenticate(String title) async => outcome;

  @override
  Future<List<ItemMessage>> markedItems(MarkKind kind) async {
    if (kind == MarkKind.hidden) hiddenListed = true;
    return [];
  }

  @override
  Future<void> setSecureScreen(bool secure) async => this.secure.add(secure);

  @override
  Future<void> requestVisible(List<String> ids) async {}
}

void main() {
  Widget page(_FakeApi api) => MaterialApp(
    home: HiddenPage(api: api, statusStream: const Stream.empty(), secureScreen: SecureScreen(api)),
  );

  testWidgets('hidden items are listed only after the credential, with screenshots blocked', (tester) async {
    final api = _FakeApi(AuthOutcome.failed);
    await tester.pumpWidget(page(api));
    await tester.pumpAndSettle();
    expect(api.hiddenListed, isFalse);

    api.outcome = AuthOutcome.passed;
    await tester.tap(find.text('Unlock'));
    await tester.pumpAndSettle();

    expect(api.hiddenListed, isTrue);
    expect(api.secure, [true]);
  });
}
