// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import 'infrastructure/engine/clients.dart';
import 'infrastructure/engine/fake_engine.dart';
import 'l10n/l10n.dart';
import 'providers/engine_providers.dart';
import 'routing/router.dart';
import 'routing/routes.dart';
import 'ui/first_frame.dart';
import 'ui/image_cache.dart';
import 'ui/theme.dart';

void main() {
  ImageBinding();
  if (kReleaseMode) {
    // Release logs name no file or person, and an uncaught error's message may quote one.
    FlutterError.onError = (details) => debugPrint('${details.exception.runtimeType}\n${details.stack}');
    PlatformDispatcher.instance.onError = (error, stack) {
      debugPrint('${error.runtimeType}\n$stack');
      return true;
    };
  }
  holdFirstFrame();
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
      LicenseEntryWithLineBreaks(
        ['SigLIP 2'],
        'Photo search uses Google\'s SigLIP 2: its image tower converted to LiteRT by litert-community, and its '
        'text tower converted to ONNX by onnx-community, with its Gemma tokenizer, all under the Apache License, '
        'Version 2.0. They are never bundled with Light View: they are downloaded when Photo search is turned on.',
      ),
      LicenseEntryWithLineBreaks(['ONNX Runtime'], _onnxRuntimeLicence),
      LicenseEntryWithLineBreaks(['LiteRT'], _liteRtLicence),
    ]),
  );
  runApp(
    ProviderScope(
      observers: [_FailureLog()],
      overrides: const String.fromEnvironment('ENGINE') == 'fake'
          ? fakeEngineOverrides(FakeEngine(photoSearchTime: const Duration(milliseconds: 900)))
          : const [],
      child: const LightViewApp(),
    ),
  );
}

/// Pages show a plain "couldn't load" without the cause, so the cause goes to the log.
final class _FailureLog extends ProviderObserver {
  @override
  void providerDidFail(ProviderObserverContext context, Object error, StackTrace stackTrace) =>
      debugPrint(kReleaseMode ? '${error.runtimeType}\n$stackTrace' : '${context.provider}: $error\n$stackTrace');
}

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
      onGenerateTitle: (context) => context.l10n.appTitle,
      localizationsDelegates: AppLocalizations.localizationsDelegates,
      supportedLocales: AppLocalizations.supportedLocales,
      theme: appTheme(Brightness.light),
      darkTheme: appTheme(Brightness.dark),
      routerConfig: _router,
      debugShowCheckedModeBanner: false,
    );
  }
}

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

const _liteRtLicence = '''Copyright 2026 Google LLC.

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.''';
