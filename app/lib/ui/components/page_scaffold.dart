// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

/// A page with a top bar while it has a [title], a [titleWidget] or [close]. [close] puts a close
/// button where back would be, for a page that is a step to finish or leave. [actions] are icon buttons
/// or plain AppButtons, whose own padding then lines them up with the page's content.
class PageScaffold extends StatelessWidget {
  const PageScaffold({
    super.key,
    this.title,
    this.titleWidget,
    this.close = false,
    this.actions = const [],
    this.bottomBar,
    required this.body,
  }) : assert(title == null || titleWidget == null);

  final String? title;
  final Widget? titleWidget;
  final bool close;
  final List<Widget> actions;
  final Widget? bottomBar;
  final Widget body;

  @override
  Widget build(BuildContext context) {
    final title = this.title;
    final bar = title != null || titleWidget != null || close;
    return Scaffold(
      appBar: bar
          ? AppBar(
              leading: close ? const CloseButton() : null,
              title: titleWidget ?? (title == null ? null : Text(title)),
              actions: actions,
              actionsPadding: const EdgeInsets.only(right: Space.xs),
            )
          : null,
      bottomNavigationBar: bottomBar,
      body: SafeArea(top: !bar, child: body),
    );
  }
}
