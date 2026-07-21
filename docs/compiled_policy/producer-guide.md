# Compiled-policy producer and VI interface guide

The supported external interface to Batfish's vendor-independent (VI) model is the versioned
compiled-policy JSON format. It is intentionally not a JSON serialization of Batfish's internal
Java `Configuration` classes: those classes remain an implementation detail and may change without
preserving a producer-facing JSON shape.

The authoritative v1 machine-readable contract is
[`compiled-policy-schema-v1.json`](compiled-policy-schema-v1.json). Producers should validate their
output against that schema before creating a snapshot. Batfish also performs semantic validation
during ingestion, including reference, uniqueness, address, port-range, and supported-feature
checks.

## Snapshot layout

Put one compiled-policy document in the snapshot's ordinary `configs` directory:

```text
snapshot/
└── configs/
    └── compiled-policy.json
```

Batfish detects the document as `COMPILED_POLICY`, converts every entry in `nodes` into an ordinary
VI node, and passes the resulting configurations through the normal topology, dataplane,
traceroute, and question pipelines. A producer may keep richer provenance in a sidecar file, but
Batfish does not parse that sidecar; include the primary source-rule identity on every generated
ACL line that must be visible in Batfish traces.

## Minimal document

```json
{
  "schemaVersion": "1.0",
  "snapshotId": "example-1",
  "compiler": {"name": "my-policy-compiler", "version": "1.0.0"},
  "nodes": [
    {
      "id": "boundary-1",
      "hostname": "policy-boundary",
      "sourcePlatform": "GENERIC",
      "syntheticRole": "GENERIC_POLICY_BOUNDARY",
      "vrfs": [{"name": "default"}],
      "interfaces": [{"name": "inside", "vrf": "default", "address": "10.0.0.1/24"}],
      "ipSpaces": [],
      "acls": []
    }
  ],
  "compatibility": {
    "supportedFeatures": ["ipv4"],
    "partiallySupportedFeatures": [],
    "unsupportedFeatures": [],
    "warnings": []
  }
}
```

The complete example under
`projects/batfish/src/test/resources/org/batfish/representation/compiled_policy/compiled-policy.json`
shows multiple nodes, named IP spaces, ordered ACL rules, stable provenance, static routes, and
layer-1 edges. `tools/compiled_policy/generate_example.py` demonstrates generating that shape from a
small source-policy model.

## Producer contract

- Set `schemaVersion` to a supported `1.x` version. Unknown major versions fail closed.
- Give every node a stable `id` and unique `hostname`; do not encode platform meaning in hostnames.
- Select `sourcePlatform` and `syntheticRole` from the schema enums.
- Resolve controller-specific groups, priorities, inheritance, state, and policy semantics before
  emitting JSON. The interface accepts compiled behavior, not raw vendor policy.
- Preserve rule order with `lineOrder` and use a stable, unique ACL-line `id`.
- Put the original operator-facing object in `primarySourceRule`. Use `compilationRole` to identify
  generated forward, return, infrastructure, or default-deny behavior.
- Reference declared VRFs, ACLs, interfaces, and named IP spaces only. Cyclic or missing IP-space
  references are rejected.
- List incomplete semantics in `partiallySupportedFeatures` and human-readable caveats in
  `warnings`. A nonempty `unsupportedFeatures` list rejects ingestion rather than silently
  approximating behavior.

Arrays determine ACL rule order. Object and node identifiers should remain stable across compiler
runs so query results and trace provenance can be correlated with the source system.

## Validation and programmatic use

Schema validation can be performed with any JSON Schema Draft 2020-12 validator. For a focused
Batfish-side dry run, Java callers can use:

```java
CompiledPolicyConfiguration.validateJson(jsonText);
```

For conversion tests or embedded use:

```java
CompiledPolicyConfiguration compiled =
    CompiledPolicyConfiguration.fromJson("configs/compiled-policy.json", jsonText);
List<Configuration> viConfigurations =
    compiled.toVendorIndependentConfigurations();
```

Normal integrations should prefer snapshot initialization over calling the conversion API
directly. The repository smoke test exercises detection, validation, conversion, dataplane use, and
provenance tracing:

```shell
tools/compiled_policy/smoke_test.sh
```

## Compatibility

Within schema major version 1, producers may adopt additive minor-version fields while retaining
the required v1 fields and semantics. Producers must not depend on Batfish Java enum names or
internal Jackson serialization. When the public schema changes incompatibly, publish a new schema
major version and add an explicit translation path in the compiled-policy loader.
