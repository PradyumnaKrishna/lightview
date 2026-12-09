// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';

void main() {
  test('the generated library is the same every time', () async {
    final days = await FakeEngine().days(timelineScope);
    expect((await FakeEngine().days(timelineScope)).map((d) => d.count), days.map((d) => d.count));
  });
}
