// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/smart_features.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'smart_features_text.dart';

/// Shows [feature]'s model licence as the consent dialog before its download: Cancel or
/// Accept, true when accepted.
Future<bool> showLicence(BuildContext context, SmartFeature feature) => showDialog<bool>(
  context: context,
  builder: (context) {
    final text = Theme.of(context).textTheme;
    final consent = featureText(feature.feature).consent;
    return AlertDialog(
      title: Text(consent?.title ?? feature.licenceName),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          if (consent != null) Text(consent.intro),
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
          if (consent != null) Text(consent.outro),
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
