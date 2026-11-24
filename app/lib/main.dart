// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import 'infrastructure/engine/clients.dart';
import 'infrastructure/engine/fake_engine.dart';
import 'providers/engine_providers.dart';
import 'routing/router.dart';
import 'routing/routes.dart';
import 'ui/theme.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  // Room for several screens of decoded grid thumbnails, so scrolling back shows them at
  // once instead of decoding them again; Flutter's 100 MB held two or three screens.
  PaintingBinding.instance.imageCache
    ..maximumSizeBytes = 256 << 20
    ..maximumSize = 3000;
  // Credited in Settings › About › Licence (the licences page): GeoNames requires attribution;
  // the engine's native parts aren't Dart packages, so Flutter doesn't list them by itself.
  LicenseRegistry.addLicense(
    () => Stream.fromIterable(const [
      LicenseEntryWithLineBreaks(['GeoNames'], 'Place names from GeoNames (geonames.org), CC BY 4.0.'),
      LicenseEntryWithLineBreaks(
        ['InsightFace buffalo_sc'],
        'People finds and recognises faces with InsightFace\'s buffalo_sc models (SCRFD and MobileFaceNet), '
        'which are available for non-commercial research purposes only. They are never bundled with Light '
        'View: they are downloaded from InsightFace\'s own release only after the licence is accepted on '
        'this phone.',
      ),
      LicenseEntryWithLineBreaks(['ONNX Runtime'], _onnxRuntimeLicence),
    ]),
  );
  // The real engine, or with --dart-define=ENGINE=fake the generated library.
  runApp(
    ProviderScope(
      overrides: const String.fromEnvironment('ENGINE') == 'fake' ? FakeEngine().overrides : const [],
      child: const LightViewApp(),
    ),
  );
}

/// Light View: the theme for each brightness, and one router for the app's lifetime.
class LightViewApp extends ConsumerStatefulWidget {
  const LightViewApp({super.key});

  @override
  ConsumerState<LightViewApp> createState() => _LightViewAppState();
}

class _LightViewAppState extends ConsumerState<LightViewApp> {
  final GoRouter _router = appRouter();

  /// Notification taps, each opening its page. Read from the stream itself, not through a
  /// provider: a provider drops a value equal to the last, and two taps to one page are two.
  late final StreamSubscription<Destination> _taps;

  @override
  void initState() {
    super.initState();
    _taps = ref.read(deviceClientProvider).navigation().listen((to) {
      unawaited(
        _router.push(switch (to) {
          Destination.activity => Routes.activity,
          Destination.health => Routes.health,
          Destination.backup => Routes.settingsBackup,
        }),
      );
    });
  }

  @override
  void dispose() {
    unawaited(_taps.cancel());
    _router.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp.router(
      title: 'Light View',
      theme: appTheme(Brightness.light),
      darkTheme: appTheme(Brightness.dark),
      routerConfig: _router,
      debugShowCheckedModeBanner: false,
    );
  }
}

/// ONNX Runtime's licence, which runs the smart features' models.
const _onnxRuntimeLicence = '''MIT License

Copyright (c) Microsoft Corporation

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.''';
