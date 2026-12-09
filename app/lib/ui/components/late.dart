// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/widgets.dart';

/// A wait shorter than this shows no progress, so quick content never flickers behind it.
const lateAfter = Duration(milliseconds: 400);

/// Shows [child] only once it has been in the tree for [lateAfter]; nothing until then.
class Late extends StatefulWidget {
  const Late({super.key, required this.child});

  final Widget child;

  @override
  State<Late> createState() => _LateState();
}

class _LateState extends State<Late> {
  late final Timer _timer;
  bool _shown = false;

  @override
  void initState() {
    super.initState();
    _timer = Timer(lateAfter, () => setState(() => _shown = true));
  }

  @override
  void dispose() {
    _timer.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => _shown ? widget.child : const SizedBox.shrink();
}
