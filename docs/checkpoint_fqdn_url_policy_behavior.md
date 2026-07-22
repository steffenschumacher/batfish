# Check Point FQDN and URL policy behavior

## Scope and conclusion

This note records how the current Check Point management ingestion path converts FQDN/domain,
application, and URL conditions into Batfish's vendor-independent L3/L4 ACL model. Check Point
allows domain objects in source and destination columns and applications, sites, and web services
in the Services & Applications column. Batfish does not reduce every unsupported case to the same
`permit ip any any` expression; behavior depends on which rule field contains the object.

| Check Point condition | Current Batfish conversion | Practical result |
| --- | --- | --- |
| Unsupported FQDN/domain object in source or destination | Red-flag warning plus a reference to an undefined `unsupported-...` IP space | The positive match is effectively empty/unmatchable |
| Negated unsupported FQDN/domain object | Negation is applied after the empty unsupported match is built | The condition can become effectively `Any` |
| Unsupported application/site object in the service list | Red-flag warning plus `FalseExpr` for that member | It is unmatchable alone; in a mixed list, supported services can still match |
| URL/application UID in the rule's separate `content` field | Parsed and retained in `AccessRule`, but not used when the VI ACL line is built | The content/URL condition disappears; only source, destination, and service constrain the line |
| Unsupported inspect expression inside a supported `service-other` object | Assumed true for a permit rule and false for a deny rule, while supported protocol/port terms remain | Permit is broadened; deny is narrowed/unmatchable for the unsupported term |

Consequently, a permit rule whose source, destination, and service are all Check Point `Any`, and
whose only selective condition is a URL/application in `content`, becomes an unconditional permit
in the VI ACL. In Cisco-like shorthand, that is closest to `permit ip any any`, not
`permit ip any any eq protocol`. If the service is HTTP/HTTPS rather than `Any`, the surviving rule
is constrained to that service's protocol and destination port but is not constrained to the URL.

## Evidence in the implementation

### Object deserialization

[`TypedManagementObject`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_management/TypedManagementObject.java)
lists the management object types Batfish understands. It has no subtype for Check Point
`dns-domain`, application-site, URL category, or similar L7 objects. Jackson therefore uses
[`UnknownTypedManagementObject`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_management/UnknownTypedManagementObject.java),
which deliberately preserves only the object's name, UID, and type so ingestion can continue.

### FQDN/domain objects in source or destination

[`CheckPointGatewayConversions.toAddressMatchExpr`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_gateway/representation/CheckPointGatewayConversions.java)
requires each source or destination object to implement `AddressSpace`. An unknown FQDN/domain
object does not, so conversion emits a red-flag warning and creates an `IpSpaceReference` named
`unsupported-<class>-<uid>`. No IP space with that name is defined. A positive reference therefore
does not broaden the rule to `Any`; it cannot match an IP.

The conversion applies `source-negate` and `destination-negate` after constructing this match.
Negating an empty unsupported match produces the opposite behavior: effectively every IP matches.
This is an important fail-open edge case for a negated FQDN/domain condition.

### Applications and sites in the service column

[`CheckPointGatewayConversions.servicesToMatchExpr`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_gateway/representation/CheckPointGatewayConversions.java)
requires service-list objects to implement `Service`. Unknown application/site objects do not, so
each unsupported member becomes `FalseExpr` and generates a red-flag warning saying it is being
made unmatchable. The service list is an OR: an unsupported-only list matches nothing, while a
mixed list can still match its supported TCP, UDP, ICMP, or other-service members. A negated
unsupported-only service list is inverted and can therefore match everything.

### URL and content fields

[`AccessRule`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_management/AccessRule.java)
deserializes `content`, `content-direction`, and `content-negate`. However,
`CheckPointGatewayConversions.toMatchExpr(AccessRule, ...)` builds exactly three conjuncts: source,
destination, and service. It never reads the content fields. There is currently no conversion
warning at this omission point, so users must not interpret a clean parse as proof that URL or
content semantics were modeled.

### L7 expressions embedded in `service-other`

This is a separate path from URL/application objects. A supported `service-other` preserves its IP
protocol. [`BooleanExprAstNodeToAclLineMatchExpr`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_management/BooleanExprAstNodeToAclLineMatchExpr.java)
converts unsupported inspect terms to true when `permitUnsupported` is true and false otherwise.
[`CheckPointGatewayConversions.toAclLine`](../projects/batfish/src/main/java/org/batfish/vendor/check_point_gateway/representation/CheckPointGatewayConversions.java)
passes true for permit rules and false for deny rules (subject to service negation). Trace output for
the true case says `Assumed matched since unsupported`.

## Operational guidance

1. Treat Check Point conversion red flags involving unsupported source, destination, or service
   objects as correctness failures, not informational warnings.
2. Before relying on reachability answers, query conversion warnings and inspect the generated VI
   ACL with `viModel`, `filterLineReachability`, or filter-testing questions.
3. Pre-resolve FQDNs into explicit, reviewable IP sets when a bounded snapshot-time approximation
   is acceptable. Record DNS time, TTL, resolver view, and wildcard behavior because these values
   are not stable policy semantics.
4. Do not approximate URL paths, categories, or applications as destination IPs. Many sites share
   addresses, use CDNs, and require TLS SNI/HTTP semantics unavailable to an L3/L4 model.
5. For a conservative analysis, compile unsupported L7 rules into explicit upper/lower bounds or
   reject them before Batfish ingestion. The compiled-policy ingestion format rejects declared
   unsupported features rather than silently approximating them.

## External semantic reference

Check Point documents that source/destination columns accept domain and other network objects, and
that Services & Applications can contain services, applications, websites, and categories:

- [Check Point R82: Access Control Rule Base columns](https://sc1.checkpoint.com/documents/R82/WebAdminGuides/EN/CP_R82_SecurityManagement_AdminGuide/Content/Topics-SECMG/The-Columns-of-the-Access-Control-Rule-Base.htm)
- [Check Point Management API reference](https://sc1.checkpoint.com/documents/latest/APIs/)

This note describes the repository state at commit `21b3be85cabff3f5885d072627e1d8de41da7f57`.
