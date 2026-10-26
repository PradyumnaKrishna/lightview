// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'engine/engine_api.g.dart';
import 'library/library_page.dart';

void main() {
  runApp(LightViewApp(api: EngineHostApi(), statusStream: status()));
}

class LightViewApp extends StatelessWidget {
  const LightViewApp({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  Widget build(BuildContext context) {
    final seed = Colors.indigo;
    return MaterialApp(
      title: 'Light View',
      theme: ThemeData(colorSchemeSeed: seed),
      darkTheme: ThemeData(colorSchemeSeed: seed, brightness: Brightness.dark),
      home: LibraryPage(api: api, statusStream: statusStream),
    );
  }
}
