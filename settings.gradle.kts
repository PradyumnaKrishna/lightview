// SPDX-License-Identifier: GPL-3.0-or-later
rootProject.name = "lightview"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(
    ":engine:common",
    ":engine:source",
    ":engine:media",
    ":engine:models",
    ":engine:core",
    ":engine:ml",
    ":engine:android",
)
