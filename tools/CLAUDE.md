# tools/

Capture, decode and release helper scripts. Not part of the app build.

- After changing `decode-snoop.py`, run the fixture check from `AGENTS.md`
  (`make-snoop-fixture.py` then `decode-snoop.py`; expect 3 ATT packets, 2
  rows tagged `<5A>`).
- Real captures and pulled logs hold a street name and the cluster MAC. They
  stay outside the repo; never commit one as a fixture.
- `bump-version.sh` tags and pushes. Do not run it without the owner asking
  for that version.
- The bridge scripts can write to a real cluster. Never send calibration ids.
