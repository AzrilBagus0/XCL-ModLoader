# Final file-by-file installation report

When asset installation finishes, the Log panel receives a multiline final report grouped by mod.

| Status | Meaning |
|---|---|
| `COPIED` | The asset was written successfully during this run. |
| `UNCHANGED` | The loader recognized an already-installed asset with the same tracked origin and size, so it kept the existing file. |
| `SKIPPED` | The path was unsafe/protected or its extension is excluded; the report includes the reason. |
| `FAILED` | Installation failed; the report includes the exception type and message. |

The report is appended as a single multiline log entry. This is intentional: ordinary progress
messages use a rolling buffer, while the final report must not be lost when a job processes
thousands of assets.

A failed entry that succeeds during the sequential recovery scan is reported as `COPIED` and is
not left in the final failed list. Archive validation failures are reported against the mod as
`<archive>` with the validation error.
