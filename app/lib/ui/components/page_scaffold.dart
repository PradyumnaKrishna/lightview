// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

/// The frame of every page: an optional title bar with [actions], and [body] inside the safe
/// area, which includes the nav pill on the home tabs. Pages without a [title] (Photos, the
/// viewer) draw under the status bar.
class PageScaffold extends StatelessWidget {
  const PageScaffold({super.key, this.title, this.actions = const [], required this.body});

  final String? title;
  final List<Widget> actions;
  final Widget body;

  @override
  Widget build(BuildContext context) {
    final title = this.title;
    return Scaffold(
      appBar: title == null ? null : AppBar(title: Text(title), actions: actions),
      body: SafeArea(top: title == null, child: body),
    );
  }
}
