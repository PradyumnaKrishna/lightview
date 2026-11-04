// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';

/// The timeline. A placeholder until its screen is built.
class PhotosPage extends StatelessWidget {
  const PhotosPage({super.key});

  @override
  Widget build(BuildContext context) => const PageScaffold(
    body: StateView.empty(icon: Icons.photo_outlined, title: 'Photos', message: 'The timeline comes next.'),
  );
}
