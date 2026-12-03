# Contributing

Use a focused change with a test that exercises the normal CLI or runner entry point. Describe the previous behavior, the new behavior, and the exact test command and results in your pull request. Explain skipped checks. Update the English entry point and detailed Chinese reference when commands or configuration change.

Use JDK 17 and the Maven 3.9.9 Wrapper. Run `sh ./mvnw -B -Pquick test` on Unix or `.\mvnw.cmd -B -Pquick test` on Windows. The quick profile excludes five slow test classes. For evaluation changes, use the [offline evaluation guide](docs/evaluation-offline-quickstart.md) and include applicable and skipped counts. Use synthetic fixtures and placeholder credentials.

For issues, include the version, OS, JDK, reproduction steps, and a minimal sanitized example. For suspected vulnerabilities, follow the [security reporting guide](SECURITY.md). Maintainers prepare releases using the [release procedure](docs/releasing.md).
