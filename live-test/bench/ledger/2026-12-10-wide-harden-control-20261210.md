# Batch `wide-harden-control-20261210`

The summary of the benchmark batch `wide-harden-control-20261210`. The command `python3 -m bench.triage ledger -batch wide-harden-control-20261210 -rescore` (run from `live-test`) wrote it from the run folders of the batch. The run folders stay in the data root, outside the repository. The tables are the tables of `summary.md` of `python3 -m bench.triage report`. The module text of `bench/triage.py` defines each table, column and flag. The first run of the batch started on 2026-12-10 (UTC).

## Plan

The plan of the batch (`plan.json`):

```json
{
  "rule": "Six candidates for a replacement question of the wide set (METHOD.md, section 5.6), with their final texts and keys, sorted by name.",
  "questions": [
    "jitsi-videobridge-origins-colibri2-error-condition",
    "jitsi-videobridge-taint-receiver-max-height",
    "lychee-origins-checkout-message",
    "lychee-taint-zip-folder-log",
    "spring-framework-taint-sockjs-client-url",
    "spring-framework-taint-sockjs-session-id"
  ],
  "arms": [
    {
      "arm": "C"
    }
  ],
  "models": [
    "claude-haiku-5-5"
  ],
  "runs": 3
}
```

## Versions

The recorded manifest of the batch (`manifest.json`, the values of the last start with a run to do):

| item | value |
|---|---|
| plugin version (each product) | - |
| agent (jitsi-videobridge) | claude-code 2.1.326 |
| agent (lychee) | claude-code 2.1.326 |
| agent (spring-framework) | claude-code 2.1.326 |
| models | claude-haiku-5-5 |
| image (jitsi-videobridge) | sha256:3da01a08c592cf86910962758bd6b9bd9cfd6f5103e3988d1083bdb116b6aa5e |
| image (lychee) | sha256:1c07be9c61167ce4837d9a6d87dd4d871d093bb6d0e9d4fd22a4a2b5ede06b6f |
| image (spring-framework) | sha256:1d54829e2844d3a02f3c15ea75c41ddf7549ffa7f852c521c9a4e85104dfe6eb |
| repository commit | 7a3e782a23be5cc36f4e85a49c47dd9f194debcb |
| login | api-key |
| IDE goland | 2026.3 (build 263.7307.211) |
| IDE pycharm | 2026.3.0.1 (build 263.7307.329) |
| IDE intellij-idea | 2026.3 (build 263.7307.200) |
| IDE webstorm | 2026.3 (build 263.7307.202) |
| IDE phpstorm | 2026.3 (build 263.7307.215) |
| IDE rustrover | 2026.3.1 (build 263.7307.313) |

The values of the run records (the plugin versions and the image ids that the runs had):

| item | value |
|---|---|
| plugin version (jitsi-videobridge) | - |
| plugin version (lychee) | - |
| plugin version (spring-framework) | - |
| models | claude-haiku-5-5 |
| image (jitsi-videobridge) | sha256:3da01a08c592cf86910962758bd6b9bd9cfd6f5103e3988d1083bdb116b6aa5e |
| image (lychee) | sha256:1c07be9c61167ce4837d9a6d87dd4d871d093bb6d0e9d4fd22a4a2b5ede06b6f |
| image (spring-framework) | sha256:1d54829e2844d3a02f3c15ea75c41ddf7549ffa7f852c521c9a4e85104dfe6eb |

## Batch

| outcome | runs |
|---|---|
| ok | 15 |
| runs | 15 |
| set aside | 0 |
| unfinished | 0 |
| left out (changed question) | 3 |
| total cost (USD) | 0.4478 |

The tables leave out 3 runs whose question file changed after the run: `spring-framework-taint-sockjs-client-url`.

## Memory limit

The runs whose container reached its memory limit (oom_killed of run.json), for each product. The column runs holds the same runs as the line runs of the section Batch: also the excluded and the stopped runs, but no left-out run. not read: the record has no value, because the runner could not read the state of the container or an older runner wrote the record.

| product | runs | at the limit | not read | ids (at most 10) |
|---|---|---|---|---|
| jitsi-videobridge | 6 | 0 | 0 | - |
| lychee | 6 | 0 | 0 | - |
| spring-framework | 3 | 0 | 0 | - |

## By question, model and arm

| question | model | arm | runs | outcomes | f1 | precision | recall | exact | USD | seconds | turns | tool calls | IDE calls | tokens | adoption | excluded |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `jitsi-videobridge-origins-colibri2-error-condition` | claude-haiku-5-5 | C | 3 | ok 3 | 0.750 | 0.603 | 1.000 | 0.000 | 0.0229 | 92.0 | 16.3 | 13.3 | 0.0 | 663095 | - | 0 |
| `jitsi-videobridge-taint-receiver-max-height` | claude-haiku-5-5 | C | 3 | ok 3 | 0.838 | 0.896 | 0.788 | 0.000 | 0.0301 | 121.8 | 20.7 | 17.7 | 0.0 | 983284 | - | 0 |
| `lychee-origins-checkout-message` | claude-haiku-5-5 | C | 3 | ok 3 | 0.733 | 0.944 | 0.600 | 0.000 | 0.0135 | 60.0 | 14.0 | 11.0 | 0.0 | 472906 | - | 0 |
| `lychee-taint-zip-folder-log` | claude-haiku-5-5 | C | 3 | ok 3 | 0.860 | 0.972 | 0.778 | 0.000 | 0.0305 | 112.8 | 15.7 | 12.7 | 0.0 | 879637 | - | 0 |
| `spring-framework-taint-sockjs-session-id` | claude-haiku-5-5 | C | 3 | ok 3 | 0.844 | 0.788 | 0.913 | 0.000 | 0.0522 | 172.0 | 17.0 | 14.0 | 0.0 | 1003420 | - | 0 |

## By language, model and arm

Each row holds the questions of one set and one language (the field lang of the key), for a model and an arm. The columns questions, runs and excluded are counts. Each other value is the mean over the questions of the value of each question.

| set | language | model | arm | questions | runs | f1 | precision | recall | exact | USD | seconds | turns | tool calls | IDE calls | tokens | excluded |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| wide | java | claude-haiku-5-5 | C | 1 | 3 | 0.844 | 0.788 | 0.913 | 0.000 | 0.0522 | 172.0 | 17.0 | 14.0 | 0.0 | 1003420 | 0 |
| wide | kotlin | claude-haiku-5-5 | C | 2 | 6 | 0.794 | 0.750 | 0.894 | 0.000 | 0.0265 | 106.9 | 18.5 | 15.5 | 0.0 | 823189 | 0 |
| wide | php | claude-haiku-5-5 | C | 2 | 6 | 0.796 | 0.958 | 0.689 | 0.000 | 0.0220 | 86.4 | 14.8 | 11.8 | 0.0 | 676271 | 0 |

## By kind, model and arm

Each row holds the questions of one set and one kind (the field family of the key), for a model and an arm. The columns questions, runs and excluded are counts. Each other value is the mean over the questions of the value of each question.

| set | kind | model | arm | questions | runs | f1 | precision | recall | exact | USD | seconds | turns | tool calls | IDE calls | tokens | excluded |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| wide | origins | claude-haiku-5-5 | C | 2 | 6 | 0.741 | 0.774 | 0.800 | 0.000 | 0.0182 | 76.0 | 15.2 | 12.2 | 0.0 | 568000 | 0 |
| wide | taint | claude-haiku-5-5 | C | 3 | 9 | 0.848 | 0.885 | 0.826 | 0.000 | 0.0376 | 135.5 | 17.8 | 14.8 | 0.0 | 955447 | 0 |

## Paired differences

Arm - base, for each question of a model, an arm and a base. The base is C for each plugin arm, and also PF for PFN, PFR, PFL, PFG, PFI, PFS, PFK and PF with a variant (for example PF-no-tool-search). The line `all`: the means over the questions; each difference with its bootstrap mean and 95 % interval over the questions.

| model | arm | base | question | f1 arm | f1 base | f1 diff | exact arm | exact base | exact diff | USD arm | USD base | USD diff | seconds arm | seconds base | seconds diff | tool calls arm | tool calls base | tool calls diff |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|

## Paired differences by language

The rows of "Paired differences" for the questions of one set and one language: the means over the questions, and each difference with its bootstrap mean and 95 % interval over these questions.

| set | language | model | arm | base | questions | f1 arm | f1 base | f1 diff | exact arm | exact base | exact diff | USD arm | USD base | USD diff | seconds arm | seconds base | seconds diff | tool calls arm | tool calls base | tool calls diff |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|

## Paired differences by kind

The rows of "Paired differences" for the questions of one set and one kind: the means over the questions, and each difference with its bootstrap mean and 95 % interval over these questions.

| set | kind | model | arm | base | questions | f1 arm | f1 base | f1 diff | exact arm | exact base | exact diff | USD arm | USD base | USD diff | seconds arm | seconds base | seconds diff | tool calls arm | tool calls base | tool calls diff |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|

## Adoption

| arm | model | runs | IDE tool in first_tools | share |
|---|---|---|---|---|

## Flags

| flag | runs | ids (at most 10) |
|---|---|---|
| no_plugin_call | 0 | - |
| ide_calls | 0 | - |
| ide_tools | 0 | - |
| ide_error | 0 | - |
| anchor_error | 0 | - |
| ide_error_texts | 0 | - |
| has_more_no_cursor | 0 | - |
| ide_forbidden_lines | 0 | - |
| answer_repeats_ide_forbidden | 0 | - |
| ide_missed_required | 0 | - |
| answer_miss_not_in_ide | 0 | - |
| text_after_ide | 0 | - |
| edit_then_ide_no_sync | 0 | - |
| repo_access | 0 | - |
| leak_words | 0 | - |
| plugin_wrong_control_right | 0 | - |

## Total cost

| part | count | USD |
|---|---|---|
| runs of the batch | 15 | 0.4478 |
| left-out runs | 3 | 0.0869 |
