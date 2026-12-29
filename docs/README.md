# Documentation

These pages describe how Light View is built and how to work on it. Where a page and the code disagree, the code is right. To contribute, read [CONTRIBUTING.md](../CONTRIBUTING.md).

**Architecture** explains how the parts fit together and why.

- [Overview](architecture/README.md): components, from the cloud to the screen, background work, the rules. Start here.
- [The engine](architecture/engine.md): the engine's modules and packages.
- [Databases](architecture/databases.md): the four databases, what losing each costs, opening and squash points.
- [Smart features](architecture/smart-features.md): on-device analysis, People, models and their licences.
- [Sync and backup](architecture/sync-and-backup.md): the choice log, backup files, sync between devices, keys.

**Screens** describe how a screen behaves and why.

- [Search](ui/search.md): words, filters, Photo search's ranked results and its states.
- [Archive](ui/archive.md): a bin for cloud items, and what leaves the phone after 30 days.
- [Trash](ui/trash.md): the phone's photos in Android's trash, restored or deleted for good.

**Developer guides** show you how to do a task.

- [Set up and run](developer/setup.md)
- [Test your change](developer/testing.md)
- [Change a database schema](developer/database-migrations.md)
- [Re-derive after changing output](developer/re-derivation.md)
- [Add or change user-visible text](developer/strings.md)
- [Build a release](developer/release.md)

**Formats** are the reference for what Light View writes outside the phone.

- [Backup file](formats/backup-file.md)
- [App folder](formats/app-folder.md)
