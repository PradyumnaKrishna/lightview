// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/providers/engine_providers.dart';

/// A new [key] starts the app afresh, as a process restart would.
Future<void> pumpApp(WidgetTester tester, FakeEngine engine, {List<Override> overrides = const [], Key? key}) =>
    tester.pumpWidget(
      ProviderScope(key: key, overrides: [...fakeEngineOverrides(engine), ...overrides], child: const LightViewApp()),
    );
