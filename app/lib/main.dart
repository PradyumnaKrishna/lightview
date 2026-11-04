// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import 'routing/router.dart';
import 'ui/theme.dart';

void main() => runApp(const ProviderScope(child: LightViewApp()));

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
