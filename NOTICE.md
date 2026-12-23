# Modifications and Upstream Attribution

Nightingale Music is a modified derivative of **BitChord** (GPL-3.0) and includes
code or protocol/DSP references from NeriPlayer, BoomingMusic, MonsterMusic, Auralis,
JamesDSP (GPL-3.0), Airwindows (MIT), BS2B (MIT), Freeverb (Public Domain),
MeloX-Android, qishui-api, KuGouMusicApi, KuGouLiteVipAutoClaim,
mygo-music-qishui, and kgcheckin. See `README.md` for the full attribution list.

On 2026-12-22 the project was modified to:

- rebrand the application namespace and internal identifiers from BitChord to
  Nightingale (`com.music.bitchord` -> `com.music.nightingale`, `bitchord` ->
  `nightingale`, `BitChord*` -> `Nightingale*`);
- rename native JNI libraries, URI schemes, preference keys and deployment
  service names accordingly;
- remove YouTube/Google runtime integrations and replace branding assets;
- update domestic-source resolution, login and daily VIP handling.

Original copyright and license notices are intentionally preserved in the
affected files and in `LICENSE`. In particular, source files that carried
`Copyright (C) 2026 BitChord Project` or `BitChord adaptation` notices retain
those notices; they are upstream attribution and must not be removed.

The project remains licensed under GNU GPL v3.0. Anyone distributing a modified
version must also provide the corresponding source code under the same license.
