// SPDX-License-Identifier: GPL-3.0-or-later

// Package envhack copies the process environment into Go's on Android, where a
// gomobile library starts without one (see envhack.go, from RSAF). Elsewhere Go
// reads the environment itself and this package does nothing.
package envhack
