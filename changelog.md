### Spanish and German Translations ([#1310](https://github.com/scalacenter/scastie/pull/1310))

Scastie now supports Spanish and German as UI languages. Thanks to [@TomCab](https://github.com/TomCab) for this contribution!

### Scala 3 Nightly Versions in sbt ([#1292](https://github.com/scalacenter/scastie/pull/1292))

You can now pick Scala 3 nightly versions when using the sbt build tool.

---

### Bug Fixes

- Fix page freezing when a run prints thousands of lines ([#1302](https://github.com/scalacenter/scastie/pull/1302))
- Reduce Scaladex requests to avoid rate limiting ([#1300](https://github.com/scalacenter/scastie/pull/1300))
- Sync sbt config when changing Scala version ([#1303](https://github.com/scalacenter/scastie/pull/1303))
- Remove the reserved `$` identifier warning from worksheet instrumentation ([#1297](https://github.com/scalacenter/scastie/pull/1297))
- Fix nightly version fetcher not resolving ([#1293](https://github.com/scalacenter/scastie/pull/1293))

### Version Bumps

- Scala 3.10.2-RC3 ([#1311](https://github.com/scalacenter/scastie/pull/1311))
- Scala 3.10.1 ([#1305](https://github.com/scalacenter/scastie/pull/1305))
- Scala 3.9.0 ([#1296](https://github.com/scalacenter/scastie/pull/1296))
- Scala 3.3.10-RC1 ([#1309](https://github.com/scalacenter/scastie/pull/1309))
- Scala 3.3.9 ([#1301](https://github.com/scalacenter/scastie/pull/1301))
- Scala 3.8.4 ([#1288](https://github.com/scalacenter/scastie/pull/1288))
- Metals 1.6.7 ([#1289](https://github.com/scalacenter/scastie/pull/1289))
- Runner images to Alpine 3.24 (OpenJDK 17.0.21.1) ([#1306](https://github.com/scalacenter/scastie/pull/1306))
