// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../page_motion.dart';
import '../palette.dart';
import '../tokens.dart';

/// A page with a top bar while it has a [title], a [titleWidget] or [close]. [close] puts a close
/// button where back would be, for a page that is a step to finish or leave. [actions] are icon buttons
/// or plain AppButtons, whose own padding then lines them up with the page's content.
class PageScaffold extends StatelessWidget {
  const PageScaffold({
    super.key,
    this.title,
    this.titleWidget,
    this.subtitle,
    this.close = false,
    this.onClose,
    this.floating,
    this.actions = const [],
    this.bottomBar,
    required this.body,
  }) : assert(title == null || titleWidget == null),
       assert(subtitle == null || title != null);

  final String? title;
  final Widget? titleWidget;

  /// Under the [title], what the page is about.
  final String? subtitle;
  final bool close;

  /// In place of leaving the page, such as ending a selection.
  final VoidCallback? onClose;

  /// A button at the page's lower corner.
  final Widget? floating;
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
              leading: close ? CloseButton(onPressed: onClose) : null,
              automaticallyImplyLeading: !BesideList.of(context),
              title:
                  titleWidget ??
                  switch ((title, subtitle)) {
                    (null, _) => null,
                    (final title?, null) => Text(title),
                    (final title?, final subtitle?) => Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(title),
                        Text(
                          subtitle,
                          style: Theme.of(context).textTheme.bodySmall?.copyWith(color: context.palette.muted),
                        ),
                      ],
                    ),
                  },
              actions: actions,
              actionsPadding: const EdgeInsets.only(right: Space.xs),
            )
          : null,
      bottomNavigationBar: bottomBar,
      floatingActionButton: floating,
      body: SafeArea(
        top: !bar,
        child: PageContent(child: body),
      ),
    );
  }
}

/// Around a page shown beside the list that opened it: back belongs to the list.
class BesideList extends InheritedWidget {
  const BesideList({super.key, required super.child});

  static bool of(BuildContext context) => context.dependOnInheritedWidgetOfExactType<BesideList>() != null;

  @override
  bool updateShouldNotify(BesideList old) => false;
}
