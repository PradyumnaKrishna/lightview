// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

Future<bool> showLicence(BuildContext context, SmartFeature feature) => showDialog<bool>(
  context: context,
  builder: (context) {
    final text = Theme.of(context).textTheme;
    return AlertDialog(
      title: Text(context.l10n.smartFeaturesLicenceTitle),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          Text(context.l10n.smartFeaturesLicenceIntro),
          Flexible(
            child: DecoratedBox(
              decoration: BoxDecoration(color: context.palette.surface, borderRadius: BorderRadius.circular(Radii.m)),
              child: SingleChildScrollView(
                padding: const EdgeInsets.all(Space.m),
                child: Text(feature.licences.map((l) => l.text).join('\n\n'), style: text.bodySmall),
              ),
            ),
          ),
          Text(context.l10n.smartFeaturesLicenceAccept),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context, false),
          child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
        ),
        FilledButton(onPressed: () => Navigator.pop(context, true), child: Text(context.l10n.smartFeaturesAccept)),
      ],
    );
  },
).then((accepted) => accepted ?? false);
