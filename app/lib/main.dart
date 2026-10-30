// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'browse/timeline_page.dart';
import 'common/nav_pill.dart';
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
  /// Photos, Library, then Search, which opens from the round button.
  var _tab = 0;
  static const _search = 2;

  /// The timeline is selecting, so its actions take the pill's place.
  var _selecting = false;

  void _go(int tab) => setState(() => _tab = tab);

  @override
  Widget build(BuildContext context) {
    // The pill is always there but on Search, which has the whole screen, and while
    // the timeline's selection actions show in its place.
    final pill = _tab != _search && !(_tab == 0 && _selecting);
    return PopScope(
      // Back from Library or Search returns to Photos; from Photos it leaves.
      canPop: _tab == 0,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) _go(0);
      },
      child: Scaffold(
        body: Stack(
          children: [
            // IndexedStack keeps each tab's scroll position when switching.
            IndexedStack(
              index: _tab,
              children: [
                TimelinePage(
                  api: widget.api,
                  statusStream: widget.statusStream,
                  active: _tab == 0,
                  onSelectingChanged: (selecting) => setState(() => _selecting = selecting),
                ),
                LibraryPage(api: widget.api, statusStream: widget.statusStream, secureScreen: widget.secureScreen),
                SearchPage(api: widget.api, statusStream: widget.statusStream, onBack: () => _go(0)),
              ],
            ),
            if (pill)
              Positioned(
                left: 0,
                right: 0,
                bottom: 24 + MediaQuery.paddingOf(context).bottom,
                child: Center(
                  child: NavPill(
                    items: const [
                      NavPillItem(icon: Icons.photo_outlined, label: 'Photos'),
                      NavPillItem(icon: Icons.photo_library_outlined, label: 'Library'),
                    ],
                    selected: _tab,
                    onSelected: _go,
                    onSearch: () => _go(_search),
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}
