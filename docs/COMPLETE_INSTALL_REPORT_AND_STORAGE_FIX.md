# Complete install report + storage fix

- JobBus splits multi-line reports into individual scrollable Log rows (up to 6,000).
- PatchWorker: .twee/.js/.meta are reported as MERGED (not skipped). Every real skip lists file + reason,
  a per-extension count, and an "ALL SKIPPED / FAILED FILES" block at the end of the Log.
- Full report saved to private storage; Export button (Log header) saves it as a .txt to a place you choose.
- SetupStore: mod archives are MOVED into the library (no extra space); copy fallback checks free space.
- PatchService: if saving setup fails, staged mod files are kept and the job says "Complete (setup not saved)".
