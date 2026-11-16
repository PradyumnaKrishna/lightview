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
  // Credited in Settings › About › Licence (the licences page): GeoNames requires attribution.
  LicenseRegistry.addLicense(
    () => Stream.fromIterable(const [
      LicenseEntryWithLineBreaks(['GeoNames'], 'Place names from GeoNames (geonames.org), CC BY 4.0.'),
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
