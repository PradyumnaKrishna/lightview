// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_banner.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../folders/sign_in.dart';

/// The empty library's first question. The phone comes first: it needs no account and shows at once.
class PhotosWhere extends ConsumerWidget {
  const PhotosWhere({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    return SafeArea(
      child: Center(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(Space.l),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(l10n.phoneWhereTitle, style: Theme.of(context).textTheme.titleLarge, textAlign: TextAlign.center),
              const SizedBox(height: Space.s),
              Text(l10n.phoneWhereMessage, style: context.textStyles.muted, textAlign: TextAlign.center),
              const SizedBox(height: Space.l),
              ListRow(
                icon: Icons.smartphone_outlined,
                title: l10n.phoneOnThisPhone,
                subtitle: l10n.phoneOnThisPhoneDetail,
                chevron: true,
                onTap: () => context.push(Routes.phonePhotos),
              ),
              ListRow(
                icon: Icons.cloud_outlined,
                title: l10n.phoneDrive,
                subtitle: l10n.phoneDriveDetail,
                chevron: true,
                onTap: () async {
                  final signedIn = (await ref.read(accountsProvider.future)).any((a) => a.signedIn);
                  if (!context.mounted) return;
                  if (signedIn) {
                    await addDriveFolder(context, ref);
                  } else if (await signIn(context, ref) != null && context.mounted) {
                    await context.push(Routes.firstRun);
                  }
                },
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Says why before Android asks; once access comes, here or from Android's settings, the phone joins the library.
class PhonePhotosPage extends ConsumerStatefulWidget {
  const PhonePhotosPage({super.key});

  @override
  ConsumerState<PhonePhotosPage> createState() => _PhonePhotosPageState();
}

class _PhonePhotosPageState extends ConsumerState<PhonePhotosPage> {
  bool _asking = false;

  bool _adding = false;

  @override
  void initState() {
    super.initState();
    ref.listenManual(phoneAccessProvider, (_, access) {
      if (access.value case PhoneAccess.full || PhoneAccess.partial) _add();
    });
  }

  Future<void> _add() async {
    if (_adding) return;
    _adding = true;
    await ref.read(libraryFoldersProvider.notifier).addPhone();
    if (mounted) context.go(Routes.photos);
  }

  Future<void> _ask() async {
    setState(() => _asking = true);
    final access = await ref.read(phoneAccessProvider.notifier).ask();
    if (!mounted) return;
    setState(() => _asking = false);
    switch (access) {
      case PhoneAccess.full || PhoneAccess.partial:
        await _add();
      case PhoneAccess.ask:
        showToast(context, context.l10n.phoneAccessRefused, kind: ToastKind.error);
      case PhoneAccess.settings:
        break;
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final settings = ref.watch(phoneAccessProvider).value == PhoneAccess.settings;
    return PageScaffold(
      title: l10n.phoneAccessTitle,
      body: StateView.empty(
        icon: Icons.photo_library_outlined,
        title: l10n.phoneAccessTitle,
        message: settings ? l10n.phoneAccessSettings : l10n.phoneAccessMessage,
        action: AppButton(
          label: settings ? l10n.phoneAccessOpenSettings : l10n.commonContinue,
          onPressed: _asking ? null : _ask,
        ),
      ),
    );
  }
}

/// Partial access is said once and can be put away; no access at all stays, as the phone's photos are out of view.
class PhoneAccessBanner extends ConsumerStatefulWidget {
  const PhoneAccessBanner({super.key, required this.child});

  final Widget child;

  @override
  ConsumerState<PhoneAccessBanner> createState() => _PhoneAccessBannerState();
}

class _PhoneAccessBannerState extends ConsumerState<PhoneAccessBanner> {
  bool _dismissed = false;

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final phoneCount = ref.watch(
      libraryFoldersProvider.select((v) {
        final phone = v.value?.where((f) => f.onPhone).firstOrNull;
        return phone == null ? null : phone.photos + phone.videos;
      }),
    );
    final access = phoneCount == null ? null : ref.watch(phoneAccessProvider).value;
    final partial = access == PhoneAccess.partial;
    return AppBanner(
      message: switch (access) {
        _ when phoneCount == null => null,
        PhoneAccess.partial when !_dismissed => l10n.phonePartialBanner(phoneCount),
        PhoneAccess.ask || PhoneAccess.settings => l10n.phoneNoAccessBanner,
        _ => null,
      },
      actions: [
        if (partial)
          AppButton(
            emphasis: ButtonEmphasis.plain,
            onPressed: () => setState(() => _dismissed = true),
            label: l10n.onboardingNotNow,
          ),
        AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: () => ref.read(phoneAccessProvider.notifier).ask(),
          label: partial ? l10n.phonePickMore : l10n.phoneAllow,
        ),
      ],
      child: widget.child,
    );
  }
}
