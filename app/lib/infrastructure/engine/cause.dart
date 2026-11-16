// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/outcome.dart';

/// Each Pigeon file declares its own copy of the enum, as Pigeon files can't share a type;
/// the value names match [Cause]'s.
Cause causeOf(Enum message) => Cause.values.byName(message.name);
