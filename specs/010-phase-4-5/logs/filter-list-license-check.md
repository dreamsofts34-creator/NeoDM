# Filter-list licence check (Phase 4.5, T043 — contracts §5.1, FR-429)

**Checked**: 2026-11-27 (Phase B, lane 4B).
**Official source**: https://easylist.to/pages/licence.html (fetched 2026-11-27 19:05 UTC).

## Verdict: CONFLICT — EasyList / EasyPrivacy must NOT ship

The official EasyList licence page states, verbatim in substance:

> Unless otherwise noted, the contents of the EasyList repository is dual
> licensed under the GNU General Public License version 3 of the License,
> or (at your option) any later version, and Creative Commons
> Attribution-ShareAlike 3.0 Unported, or (at your option) any later
> version.

- **Licence**: GPLv3+ **and** CC BY-SA 3.0+ (dual — the user may pick either).
- **Attribution**: "The EasyList authors (https://easylist.to/)" should be
  attributed as the source of the material.
- **Share-alike terms**: both licences are share-alike/copyleft — a work
  that incorporates the list must be shared under the same terms. GPLv3
  additionally requires the corresponding source of the combined work.
- **Scope note on the same page**: files hosted externally and referenced
  in the repository (subscriptions other than EasyList, EasyPrivacy,
  EasyList Germany and EasyList Italy) may be under other conditions.

## Why this conflicts

The project posture is no-GPL (spec research, contracts §5.1, FR-429):
no GPL code or GPL-licensed data ships in the app. EasyList offers no
permissive option — both of its licences are share-alike, and the GPLv3
option is copyleft. Shipping EasyList (or EasyPrivacy, same licence)
unchanged, or a modified derivative of it, would put the app under
GPLv3+/CC BY-SA 3.0+ terms. **Not shipped.**

Corroboration (secondary source, same statement): Privacy Browser's
licence page (gitweb.stoutner.com, `about_licenses.html`) records that
EasyList and EasyPrivacy "are dual licensed under the GPLv3+ and the
Creative Commons Attribution-ShareAlike 3.0+ Unported licenses".

## Fallback applied (per contracts §5.1): own minimal list

NeoDM ships its own curated list instead:
`feature-browser/src/main/assets/neodm-blocklist.txt`.

- The list contains **hostnames only** — domain names are facts, not
  copied expression. No EasyList rule, pattern, or text was copied; the
  hostnames were curated from general knowledge of the ad/tracker
  ecosystem (well-known ad-serving and analytics domains).
- Format: one hostname per line, `#` comments. Parsed by
  `AdBlocker.parseList` (no per-request scan — compiled into a hash set,
  FR-434).
- Updates (T046, `FilterListUpdater`) download **data only**; a failed
  update keeps the old list. The updater never fetches EasyList.
- If a permissive-licensed list is adopted later, this record must be
  updated first and the new list's licence verified the same way.
