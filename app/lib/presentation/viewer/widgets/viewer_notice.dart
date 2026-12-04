// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../../l10n/l10n.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';

class ViewerNotice extends StatelessWidget {
  const ViewerNotice(this.message, {super.key, this.retry, this.info});

  final String message;
  final VoidCallback? retry;
  final VoidCallback? info;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final retry = this.retry;
    final info = this.info;
    return Center(
      child: Container(
        margin: const EdgeInsets.all(Space.xl),
        padding: const EdgeInsets.all(Space.l),
        decoration: BoxDecoration(color: palette.scrim, borderRadius: BorderRadius.circular(Radii.s)),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(message, textAlign: TextAlign.center, style: context.textStyles.onMedia),
            if (retry != null || info != null) ...[
              const SizedBox(height: Space.m),
              Wrap(
                spacing: Space.s,
                children: [
                  if (info != null)
                    AppButton(emphasis: ButtonEmphasis.plain, onPressed: info, label: context.l10n.viewerInfo),
                  if (retry != null)
                    AppButton(emphasis: ButtonEmphasis.tonal, onPressed: retry, label: context.l10n.commonTryAgain),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }
}
