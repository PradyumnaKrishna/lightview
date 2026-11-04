// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../routing/routes.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';

/// Collections, folders and settings. A placeholder until its screen is built;
/// debug builds link to the component gallery.
class LibraryPage extends StatelessWidget {
  const LibraryPage({super.key});

  @override
  Widget build(BuildContext context) => PageScaffold(
    body: Column(
      children: [
        const Expanded(
          child: StateView.empty(
            icon: Icons.photo_library_outlined,
            title: 'Library',
            message: 'Favorites, albums, folders and settings come next.',
          ),
        ),
        if (kDebugMode)
          ListRow(title: 'Components', icon: Icons.widgets_outlined, onTap: () => context.push(Routes.kit)),
      ],
    ),
  );
}
