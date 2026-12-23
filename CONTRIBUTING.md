# Contributing to ImagoEdit

Thank you for helping improve ImagoEdit. Bug reports, feature ideas, translations, documentation fixes, and code contributions are welcome.

## Report a bug

Search [existing issues](https://github.com/Perkus007/ImagoEdit/issues) first. If you find the same problem, add any new details there.
Otherwise, [open a bug report](https://github.com/Perkus007/ImagoEdit/issues/new?template=bug_report.yml).
You can also report bugs in Russian in the [4PDA thread](https://4pda.to/forum/index.php?showtopic=1129270).

For a suspected vulnerability, follow the [security policy](SECURITY.md) and report it privately.

## Suggest a feature

[Open a feature request](https://github.com/Perkus007/ImagoEdit/issues/new?template=feature_request.yml) and describe the editing task you want to make easier.
For a major change, discuss the design in the issue or in [Discussions](https://github.com/Perkus007/ImagoEdit/discussions) before starting implementation.

## Improve a translation

For a wording correction, include the language, the screen or tool, the current text, and your suggested translation.
You can submit this as a bug report or a pull request.

When editing Android string resources, keep resource names and format placeholders intact.
Check that translated labels fit the editor panels on a small screen.

## Submit a pull request

1. Fork the repository and create a branch from `main`.
2. Keep the change focused and follow the surrounding code style. Reuse existing controls and image-processing routines where practical.
3. Check the affected workflow on an Android device or emulator. For image-processing changes, compare the preview with the exported image and consider memory use on low-end devices.
4. For native C changes, account for both 32-bit and 64-bit devices. ImagoEdit supports `armeabi-v7a`, `arm64-v8a`, `x86`, and `x86_64`.
5. Open a pull request against `main`. Describe the change, link any related issue, and mention what you tested. Include screenshots for visible interface changes where possible.

## License

By contributing, you agree that your contributions are licensed under the [GNU General Public License](LICENSE), version 3 or later (GPL-3.0-or-later).
