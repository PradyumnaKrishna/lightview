// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';

/// Once shown, a failed refresh keeps the people.
class PeopleGate extends ConsumerWidget {
  const PeopleGate({super.key, required this.builder});

  final Widget Function(BuildContext context, List<Person> people) builder;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    switch (ref.watch(peopleOnProvider)) {
      case null:
        return const StateView.loading();
      case false:
        return StateView.empty(
          icon: Icons.people_outline,
          title: context.l10n.peopleIsOff,
          message: context.l10n.peopleIsOffMessage,
          action: AppButton(
            onPressed: () => context.push(Routes.settingsSmartFeatures),
            label: context.l10n.commonTurnOn,
          ),
        );
      case true:
        return switch (ref.watch(peopleProvider)) {
          AsyncValue(value: final shown?) => builder(context, shown.people),
          AsyncError(:final error) => StateView.error(
            title: context.l10n.commonLoadFailed,
            message: formatReason(error),
            action: AppButton(onPressed: () => ref.invalidate(peopleProvider), label: context.l10n.commonTryAgain),
          ),
          _ => const StateView.loading(),
        };
    }
  }
}
