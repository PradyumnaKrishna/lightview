// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'browse/folders_page.dart';
import 'browse/timeline_page.dart';
import 'engine/engine_api.g.dart';
import 'library/library_page.dart';

void main() {
  runApp(LightViewApp(api: EngineHostApi(), statusStream: status().asBroadcastStream()));
}

class LightViewApp extends StatelessWidget {
  const LightViewApp({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;

  /// Broadcast: the timeline, folders and library pages all listen.
  final Stream<StatusMessage> statusStream;

  @override
  Widget build(BuildContext context) {
    const seed = Colors.indigo;
    return MaterialApp(
      title: 'Light View',
      theme: ThemeData(colorSchemeSeed: seed),
      darkTheme: ThemeData(colorSchemeSeed: seed, brightness: Brightness.dark),
      home: HomePage(api: api, statusStream: statusStream),
    );
  }
}

class HomePage extends StatefulWidget {
  const HomePage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  var _tab = 0;

  @override
  Widget build(BuildContext context) {
    // IndexedStack keeps each tab's scroll position when switching.
    return Scaffold(
      body: IndexedStack(
        index: _tab,
        children: [
          TimelinePage(api: widget.api, statusStream: widget.statusStream, active: _tab == 0),
          FoldersPage(api: widget.api, statusStream: widget.statusStream),
          LibraryPage(api: widget.api, statusStream: widget.statusStream),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tab,
        onDestinationSelected: (tab) => setState(() => _tab = tab),
        destinations: const [
          NavigationDestination(icon: Icon(Icons.photo_library_outlined), label: 'Timeline'),
          NavigationDestination(icon: Icon(Icons.folder_outlined), label: 'Folders'),
          NavigationDestination(icon: Icon(Icons.settings_outlined), label: 'Library'),
        ],
      ),
    );
  }
}
