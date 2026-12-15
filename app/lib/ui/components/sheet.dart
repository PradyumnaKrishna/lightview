// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

Future<T?> showSheet<T>(BuildContext context, {String? title, required WidgetBuilder builder}) =>
    showModalBottomSheet<T>(
      context: context,
      showDragHandle: true,
      useSafeArea: true,
      backgroundColor: context.palette.surface,
      shape: const RoundedRectangleBorder(borderRadius: BorderRadius.vertical(top: Radius.circular(Radii.l))),
      builder: (context) => Padding(
        padding: const EdgeInsets.only(bottom: Space.l),
        child: title == null
            ? builder(context)
            : Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Padding(
                    padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
                    child: Text(title, style: Theme.of(context).textTheme.titleMedium),
                  ),
                  Flexible(child: builder(context)),
                ],
              ),
      ),
    );
