// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../common_text.dart';

/// Every People page's body: "People is off" with Turn on
/// (Settings › Smart features › People) while it is off; a spinner, or "Couldn't load
/// this" with Try again, until people first arrive; then [builder] with everyone, hidden
/// people included. Once shown, a failed refresh keeps the people shown.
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
          title: 'People is off',
          message: 'Turn it on to find the people in your photos, on this phone.',
          action: AppButton(onPressed: () => context.push(Routes.smartFeature(Feature.people)), label: 'Turn on'),
        );
      case true:
        return switch (ref.watch(peopleProvider)) {
          AsyncValue(value: final people?) => builder(context, people),
          AsyncError(:final error) => StateView.error(
            title: loadFailed,
            message: formatReason(error),
            action: AppButton(onPressed: () => ref.invalidate(peopleProvider), label: tryAgain),
          ),
          _ => const StateView.loading(),
        };
    }
  }
}
