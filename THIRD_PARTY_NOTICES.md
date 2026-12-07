# Third-party core notices

The Android APK includes the official sing-box `libbox` library built from
[SagerNet/sing-box](https://github.com/SagerNet/sing-box), tag `v1.14.7`, commit
`36c518d82febfc36a2ce65ab5557ab14948e9afa`. sing-box is licensed under
GPL version 3 or later with the upstream name and association restriction.
Its exact notice is packaged in `app/src/main/assets/licenses/sing-box-LICENSE`.
The corresponding source archive is included at
[`third_party/sing-box-v1.14.7-source.tar.gz`](third_party/sing-box-v1.14.7-source.tar.gz),
and the build instructions are in [`scripts/build-libbox.sh`](scripts/build-libbox.sh).
The build applies a Java binding namespace patch through
[`scripts/patch-gomobile-boxgo.py`](scripts/patch-gomobile-boxgo.py) so libbox
and Xray can load separate Go JNI runtimes in the same APK.

The APK also includes GeoIP and GeoSite sing-box rule sets from
[MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat), commit
`7b9e1a337e03bd83af470c044c72521ff0be6076`, under GPL version 3.
The GPL version 3 text is packaged in `app/src/main/assets/licenses/GPL-3.0.txt`.

The original I application source remains under its MIT license. Distribution
of the combined APK with sing-box is subject to GPL version 3 or later, along
with the upstream sing-box notice. APK recipients can obtain the complete
corresponding source at this repository's release tag, including the pinned
upstream source and build instructions above.

The Connect home screen uses land tile centers from Encom Globe (Rob Scanlon,
MIT) as used by [eDEX-UI](https://github.com/GitSquared/edex-ui), rendered by
native Android Compose. The unused WebGL renderer was removed. The United Sans,
Fira Mono and Noto Sans SC font assets remain under their upstream licenses.
The original eDEX interface sounds `scan.wav`, `stdin.wav`, `granted.wav`, and
`denied.wav` are credited to IceWolf in the eDEX-UI project (GPLv3). They play
only after the silent boot log and respect Android silent mode.
