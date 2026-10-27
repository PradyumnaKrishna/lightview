// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'albums/albums_page.dart';
import 'browse/timeline_page.dart';
import 'engine/engine_api.g.dart';
import 'engine/status_stream.dart';
import 'library/library_page.dart';
import 'lock/app_lock.dart';
import 'lock/secure_screen.dart';
import 'search/search_page.dart';

void main() {
  // sharedStatus listens to the engine's channel at once, which needs the binding.
  WidgetsFlutterBinding.ensureInitialized();
  runApp(LightViewApp(api: EngineHostApi(), statusStream: sharedStatus(status())));
}

class LightViewApp extends StatelessWidget {
  const LightViewApp({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;

  /// Shared by every page; see [sharedStatus].
  final Stream<StatusMessage> statusStream;

  @override
  Widget build(BuildContext context) {
    const seed = Colors.indigo;
    return MaterialApp(
      title: 'Light View',
      theme: ThemeData(colorSchemeSeed: seed),
      darkTheme: ThemeData(colorSchemeSeed: seed, brightness: Brightness.dark),
      home: _Locked(api: api, statusStream: statusStream),
    );
  }
}

/// The home page behind the app lock, sharing one screenshot block between them.
class _Locked extends StatefulWidget {
  const _Locked({required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<_Locked> createState() => _LockedState();
}

class _LockedState extends State<_Locked> {
  late final _secureScreen = SecureScreen(widget.api);

  @override
  Widget build(BuildContext context) => AppLock(
    api: widget.api,
    statusStream: widget.statusStream,
    secureScreen: _secureScreen,
    child: HomePage(api: widget.api, statusStream: widget.statusStream, secureScreen: _secureScreen),
  );
}

class HomePage extends StatefulWidget {
  const HomePage({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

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
          SearchPage(api: widget.api, statusStream: widget.statusStream),
          AlbumsPage(api: widget.api, statusStream: widget.statusStream),
          LibraryPage(api: widget.api, statusStream: widget.statusStream, secureScreen: widget.secureScreen),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tab,
        onDestinationSelected: (tab) => setState(() => _tab = tab),
        destinations: const [
          NavigationDestination(icon: Icon(Icons.photo_library_outlined), label: 'Timeline'),
          NavigationDestination(icon: Icon(Icons.search), label: 'Search'),
          NavigationDestination(icon: Icon(Icons.photo_album_outlined), label: 'Albums'),
          NavigationDestination(icon: Icon(Icons.collections_bookmark_outlined), label: 'Library'),
        ],
      ),
    );
  }
}
