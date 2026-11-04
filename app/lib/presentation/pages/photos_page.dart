// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../timeline/timeline_view.dart';

/// The Photos tab: the timeline, which draws under the status bar and keeps its own
/// insets. With no app bar to set them, it picks status-bar icons that read on its
/// background.
class PhotosPage extends StatelessWidget {
  const PhotosPage({super.key});

  @override
  Widget build(BuildContext context) => AnnotatedRegion<SystemUiOverlayStyle>(
    value: Theme.of(context).brightness == Brightness.dark ? SystemUiOverlayStyle.light : SystemUiOverlayStyle.dark,
    child: const Scaffold(body: TimelineView()),
  );
}
