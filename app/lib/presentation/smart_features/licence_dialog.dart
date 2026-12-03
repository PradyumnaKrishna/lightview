// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/smart_features.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

Future<bool> showLicence(BuildContext context, SmartFeature feature) => showDialog<bool>(
  context: context,
  builder: (context) {
    final text = Theme.of(context).textTheme;
    return AlertDialog(
      title: const Text('InsightFace\'s licence'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          const Text(
            'People uses face models from InsightFace. Their licence allows non-commercial research use only:',
          ),
          // The licence alone scrolls, between the lines around it.
          Flexible(
            child: DecoratedBox(
              decoration: BoxDecoration(color: context.palette.surface, borderRadius: BorderRadius.circular(Radii.m)),
              child: SingleChildScrollView(
                padding: const EdgeInsets.all(Space.m),
                child: Text(feature.licenceText, style: text.bodySmall),
              ),
            ),
          ),
          const Text('You accept it for this phone. The models come from InsightFace\'s own release.'),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context, false),
          child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
        ),
        FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Accept')),
      ],
    );
  },
).then((accepted) => accepted ?? false);
