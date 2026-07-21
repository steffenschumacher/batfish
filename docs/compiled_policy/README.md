# Compiled-policy JSON ingestion

## Architecture

Compiled-policy JSON is an ingestion format, not a network operating system. An external compiler
resolves controller-specific semantics and emits deterministic, stateless policy and topology
objects. Batfish discovers a document in the normal snapshot `configs/` directory, recognizes its
`schemaVersion` and `nodes` fields as `COMPILED_POLICY`, validates it, and wraps it in a generic
`VendorConfiguration`. The existing conversion job calls that wrapper to construct ordinary VI
`Configuration`, `Vrf`, `Interface`, `IpSpace`, `IpAccessList`, and `ExprAclLine` objects. Normal
post-processing, dataplane computation, and questions are unchanged.

This is the shallowest existing structured-input extension point. It follows the host JSON pattern
while allowing one input document to produce multiple VI nodes, which `VendorConfiguration` already
supports. Directly serializing Batfish Java objects externally was rejected because their Jackson
shape is an internal implementation detail, bypasses domain validation, exposes Batfish enum names,
and would tightly couple the compiler to Batfish upgrades.

## Identity and provenance

The following identities are deliberately separate:

* `schemaVersion` identifies the ingestion format.
* `sourcePlatform` identifies the real controller/platform represented by compiled state.
* `syntheticRole` describes the generated node's analysis role.
* ACL-line `id` is the externally controlled, stable generated-rule identity.
* `primarySourceRule.id` is the stable original vendor-object identity.

`sourcePlatform` and `syntheticRole` translate to `DeviceModel`; they are never inferred from a
hostname. Every generated line has its generated ID as the VI line name, a `TraceElement` containing
its compilation role, and a `VendorStructureId` pointing directly to `primarySourceRule.id`. Thus a
synthetic return rule does not need to traverse the forward generated rule to reach the original
operator-facing object. A richer provenance sidecar is opaque to Batfish and may use the same IDs.

## Loading and validation API

Place a document at `snapshot/configs/compiled-policy.json`. It is then loaded through ordinary
snapshot initialization. Library callers may use
`CompiledPolicyConfiguration.validateJson(String)` for a dry run, or `fromJson(filename, text)` and
`toVendorIndependentConfigurations()` for focused validation/conversion tests.

See [Producer and interface guide](producer-guide.md) for the public JSON contract, snapshot
layout, a minimal example, and integration guidance. The machine-readable contract is
[JSON Schema v1](compiled-policy-schema-v1.json).

The exact initialization sequence is:

1. Snapshot storage lists the ordinary `configs/` input objects.
2. `VendorConfigurationFormatDetector` recognizes the versioned document as `COMPILED_POLICY`.
3. `ParseVendorConfigurationJob` calls the JSON loader, which performs schema and semantic
   validation and registers source structures.
4. Batfish serializes the generic vendor wrapper using its normal vendor-configuration cache.
5. `ConvertConfigurationJob` asks the wrapper for VI configurations, validates native structure
   links, applies normal conversion finalization, and stores independent configurations.
6. Existing topology, dataplane, traceroute, reachability, and question paths consume those VI
   configurations without special cases.

Validation rejects unknown schema major versions, duplicate node/hostname/IP-space/ACL/VRF/
interface IDs, duplicate ACL-line IDs, unresolved IP-space references, missing interface ACL/VRF
references, malformed addresses, unknown platform/role values, and unsupported IP-space operations.
It fails closed rather than approximating unsupported constructs. Input arrays define ACL line order;
maps in the VI model provide deterministic names and repeated loads produce equivalent objects.

## Support envelope

Version 1 supports IPv4 addresses, prefixes, references, and unions; stateless ACL actions and header
fields (IP protocol, source/destination ports, and ICMP type/code); VRFs; interfaces with addresses
and filters; static routes; explicit layer-1 edges; and native rule provenance. It intentionally does not call controller APIs, resolve
groups, interpret ACI contracts, model state, or change ACL/dataplane evaluation. The external
compiler must make all vendor-semantic decisions and explicitly report compatibility limitations.

Producer compatibility warnings are surfaced as red-flag conversion warnings, while a nonempty
`unsupportedFeatures` list rejects the document. Node provenance remains in the sidecar manifest;
encountering unsupported IP-space set operations is an error. Production hardening should add a
dedicated validation answer element and richer node provenance correlation.

## Maintenance and alternatives

Independent schema enums isolate producers from Batfish enum churn; only the translation table and
builders need review on upgrades. Adding `ConfigurationFormat` and `DeviceModel` values is justified
because configuration format and represented platform/role are separate facts already modeled by
those APIs. No central VI class was extended.

`TraceElement`, ACL line names, and `VendorStructureId` survive vendor-wrapper serialization,
conversion finalization, ACL tracing, normal snapshot initialization, and traceroute/dataplane use;
the integration tests exercise those paths. Symbolic reachability answers identify reachability but
do not inherently carry a per-flow matched ACL line, so callers that need operator-facing rule
provenance should request a flow trace or ACL trace. Filter-line reachability continues to identify
the stable generated line name; the richer source-object graph remains in the sidecar manifest.
Batfish does not need to parse that sidecar because every generated line directly links to its
primary original rule, and any supplied secondary source objects are additional native trace links.

Explicit layer-1 relationships use the existing `VendorConfiguration.getLayer1Edges()` hook. They
are stored in JSON and reconstructed as derived transient objects after vendor-wrapper cache reads,
because `Layer1Edge` itself is intentionally not Java-serializable in this revision.

Alternatives considered were synthetic IOS/iptables text (lossy provenance and unnecessary parsing),
a parallel coordinator endpoint/dataplane (duplicates snapshot behavior), direct VI JSON
serialization (unstable internal contract), and a custom parser grammar (unnecessary for JSON).
