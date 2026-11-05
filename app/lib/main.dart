// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import 'infrastructure/engine/fake_engine.dart';
import 'routing/router.dart';
import 'ui/theme.dart';

void main() {
  // Credited in Settings › About › Open-source licences: GeoNames requires attribution,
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
class LightViewApp extends StatefulWidget {
  const LightViewApp({super.key});

  @override
  State<LightViewApp> createState() => _LightViewAppState();
}

class _LightViewAppState extends State<LightViewApp> {
  final GoRouter _router = appRouter();

  @override
  void dispose() {
    _router.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => MaterialApp.router(
    title: 'Light View',
    theme: appTheme(Brightness.light),
    darkTheme: appTheme(Brightness.dark),
    routerConfig: _router,
    debugShowCheckedModeBanner: false,
  );
}
