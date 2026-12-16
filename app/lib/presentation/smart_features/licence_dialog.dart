// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

Future<bool> showLicence(BuildContext context, SmartFeature feature) => confirm(
  context,
  title: context.l10n.smartFeaturesLicenceTitle,
  content: Column(
    mainAxisSize: MainAxisSize.min,
    crossAxisAlignment: CrossAxisAlignment.start,
    spacing: Space.m,
    children: licenceParts(context, feature),
  ),
  action: context.l10n.smartFeaturesAccept,
);

/// The licence to accept, for a dialog's column: its scrolling text is [Flexible].
List<Widget> licenceParts(BuildContext context, SmartFeature feature) => [
  Text(context.l10n.smartFeaturesLicenceIntro),
  Flexible(
    child: DecoratedBox(
      decoration: BoxDecoration(color: context.palette.surface, borderRadius: BorderRadius.circular(Radii.m)),
      child: SingleChildScrollView(
        padding: const EdgeInsets.all(Space.m),
        child: Text(feature.licences.map((l) => l.text).join('\n\n'), style: Theme.of(context).textTheme.bodySmall),
      ),
    ),
  ),
  Text(context.l10n.smartFeaturesLicenceAccept),
];
