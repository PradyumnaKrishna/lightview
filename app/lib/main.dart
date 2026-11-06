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
  // Credited in Settings › About › Licence (the licences page): GeoNames requires attribution,
  // and ported Immich code keeps its notice.
  LicenseRegistry.addLicense(
    () => Stream.fromIterable(const [
      LicenseEntryWithLineBreaks(['GeoNames'], 'Place names from GeoNames (geonames.org), CC BY 4.0.'),
      LicenseEntryWithLineBreaks(
        ['Immich'],
        'Parts of the timeline, viewer and search are adapted from Immich (github.com/immich-app/immich), '
        'Copyright Immich contributors, GNU AGPL 3.0.',
      ),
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

  @override
  void dispose() {
    _router.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // A notification's tap opens its page.
    ref.listen(navigationProvider, (_, next) {
      if (next case AsyncData(value: Destination.activity)) unawaited(_router.push(Routes.activity));
    });
    return MaterialApp.router(
      title: 'Light View',
      theme: appTheme(Brightness.light),
      darkTheme: appTheme(Brightness.dark),
      routerConfig: _router,
      debugShowCheckedModeBanner: false,
    );
  }
}
