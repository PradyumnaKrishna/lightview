// SPDX-License-Identifier: GPL-3.0-or-later
/// Wording every area shares.
library;

// For the smart features pages, which still pass AsyncBody's labels; drop once they don't.
export '../ui/components/state_view.dart' show loadFailed, tryAgain;

/// An action that needs Drive, refused while signed out or offline.
const notNow = 'Can\'t right now: signed out or offline';
