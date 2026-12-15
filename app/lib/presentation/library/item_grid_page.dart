// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/scope.dart';
import '../../ui/components/page_scaffold.dart';
import '../timeline/timeline_view.dart';

class ItemGridPage extends StatelessWidget {
  const ItemGridPage({
    super.key,
    required this.scope,
    required this.title,
    required this.emptyTitle,
    this.emptyMessage,
    this.actions = const [],
    this.header,
  });

  final Scope scope;
  final String title;
  final String emptyTitle;
  final String? emptyMessage;
  final List<Widget> actions;
  final Widget? header;

  @override
  Widget build(BuildContext context) {
    final grid = TimelineView(scope: scope, emptyTitle: emptyTitle, emptyMessage: emptyMessage);
    final header = this.header;
    return PageScaffold(
      title: title,
      actions: actions,
      body: header == null
          ? grid
          : Column(
              children: [
                header,
                Expanded(child: grid),
              ],
            ),
    );
  }
}
