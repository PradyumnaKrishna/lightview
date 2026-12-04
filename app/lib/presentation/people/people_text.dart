// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';

String called(AppLocalizations l10n, Person? p) => p?.name ?? l10n.peopleThisPerson;
