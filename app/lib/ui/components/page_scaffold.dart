// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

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
