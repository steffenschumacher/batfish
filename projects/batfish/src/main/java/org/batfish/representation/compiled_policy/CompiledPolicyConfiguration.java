package org.batfish.representation.compiled_policy;

import static com.google.common.base.Preconditions.checkArgument;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.batfish.common.VendorConversionException;
import org.batfish.common.topology.Layer1Edge;
import org.batfish.common.util.BatfishObjectMapper;
import org.batfish.datamodel.AclIpSpace;
import org.batfish.datamodel.ConcreteInterfaceAddress;
import org.batfish.datamodel.Configuration;
import org.batfish.datamodel.ConfigurationFormat;
import org.batfish.datamodel.DeviceModel;
import org.batfish.datamodel.ExprAclLine;
import org.batfish.datamodel.HeaderSpace;
import org.batfish.datamodel.Interface;
import org.batfish.datamodel.InterfaceAddress;
import org.batfish.datamodel.InterfaceType;
import org.batfish.datamodel.Ip;
import org.batfish.datamodel.IpAccessList;
import org.batfish.datamodel.IpProtocol;
import org.batfish.datamodel.IpSpace;
import org.batfish.datamodel.IpSpaceReference;
import org.batfish.datamodel.LineAction;
import org.batfish.datamodel.Prefix;
import org.batfish.datamodel.StaticRoute;
import org.batfish.datamodel.SubRange;
import org.batfish.datamodel.TraceElement;
import org.batfish.datamodel.Vrf;
import org.batfish.datamodel.acl.MatchHeaderSpace;
import org.batfish.vendor.VendorConfiguration;
import org.batfish.vendor.VendorStructureId;

/** Vendor-independent policy compiled outside Batfish and ingested through structured JSON. */
public final class CompiledPolicyConfiguration extends VendorConfiguration {
  private static final String SOURCE_RULE_STRUCTURE_TYPE =
      CompiledPolicyStructureType.SOURCE_RULE.getDescription();

  public static CompiledPolicyConfiguration fromJson(String filename, String text)
      throws IOException {
    JsonNode document = BatfishObjectMapper.mapper().readTree(text);
    validate(document);
    CompiledPolicyConfiguration configuration =
        new CompiledPolicyConfiguration(
            filename,
            text,
            requiredText(document, "snapshotId"),
            toLayer1Edges(document.path("layer1Edges")));
    configuration.defineSourceRuleStructures(document);
    return configuration;
  }

  /** Validates syntax, schema compatibility, IDs, and all references without converting. */
  public static void validateJson(String text) throws IOException {
    validate(BatfishObjectMapper.mapper().readTree(text));
  }

  private static void validate(JsonNode document) {
    checkArgument(document != null && document.isObject(), "Compiled policy must be a JSON object");
    String schemaVersion = requiredText(document, "schemaVersion");
    checkArgument(
        schemaVersion.matches("1\\.\\d+"),
        "Unsupported compiled-policy schema version '%s'; supported major version is 1",
        schemaVersion);
    String snapshotId = requiredText(document, "snapshotId");
    checkArgument(
        snapshotId.matches("[A-Za-z0-9._-]+"),
        "Invalid snapshotId '%s'; use letters, numbers, '.', '_' or '-'",
        snapshotId);
    JsonNode compiler = document.get("compiler");
    checkArgument(compiler != null && compiler.isObject(), "Missing or invalid object 'compiler'");
    requiredText(compiler, "name");
    requiredText(compiler, "version");
    JsonNode compatibility = document.get("compatibility");
    checkArgument(
        compatibility != null && compatibility.isObject(),
        "Missing or invalid object 'compatibility'");
    requiredArray(compatibility, "supportedFeatures");
    requiredArray(compatibility, "partiallySupportedFeatures");
    JsonNode unsupported = requiredArray(compatibility, "unsupportedFeatures");
    requiredArray(compatibility, "warnings");
    checkArgument(unsupported.isEmpty(), "Document reports unsupported features: %s", unsupported);
    JsonNode nodes = requiredArray(document, "nodes");
    checkArgument(!nodes.isEmpty(), "Compiled policy must contain at least one node");
    Set<String> nodeIds = new HashSet<>();
    Set<String> hostnames = new HashSet<>();
    for (JsonNode node : nodes) {
      String nodeId = requiredText(node, "id");
      checkArgument(nodeIds.add(nodeId), "Duplicate node ID '%s'", nodeId);
      String hostname = requiredText(node, "hostname").toLowerCase(Locale.ROOT);
      checkArgument(hostnames.add(hostname), "Duplicate hostname '%s'", hostname);
      sourcePlatform(node);
      syntheticRole(node);
      validateNode(node, nodeId);
    }
    validateLayer1Edges(document.path("layer1Edges"), nodes);
  }

  private static void validateLayer1Edges(JsonNode edges, JsonNode nodes) {
    if (edges.isMissingNode()) {
      return;
    }
    checkArgument(edges.isArray(), "Invalid array 'layer1Edges'");
    Map<String, Set<String>> interfacesByNode = new HashMap<>();
    for (JsonNode node : nodes) {
      Set<String> interfaces = new HashSet<>();
      for (JsonNode iface : iterable(node.path("interfaces"))) {
        interfaces.add(requiredText(iface, "name"));
      }
      interfacesByNode.put(requiredText(node, "hostname").toLowerCase(Locale.ROOT), interfaces);
    }
    Set<String> edgeIds = new HashSet<>();
    for (JsonNode edge : edges) {
      String id = requiredText(edge, "id");
      checkArgument(edgeIds.add(id), "Duplicate layer-1 edge ID '%s'", id);
      validateLayer1Endpoint(edge.path("endpoint1"), interfacesByNode, id);
      validateLayer1Endpoint(edge.path("endpoint2"), interfacesByNode, id);
    }
  }

  private static void validateLayer1Endpoint(
      JsonNode endpoint, Map<String, Set<String>> interfacesByNode, String edgeId) {
    checkArgument(endpoint.isObject(), "Layer-1 edge '%s' has an invalid endpoint", edgeId);
    String node = requiredText(endpoint, "node").toLowerCase(Locale.ROOT);
    String iface = requiredText(endpoint, "interface");
    checkArgument(
        interfacesByNode.containsKey(node),
        "Layer-1 edge '%s' references missing node '%s'",
        edgeId,
        node);
    checkArgument(
        interfacesByNode.get(node).contains(iface),
        "Layer-1 edge '%s' references missing interface '%s:%s'",
        edgeId,
        node,
        iface);
  }

  private static Set<Layer1Edge> toLayer1Edges(JsonNode edges) {
    if (!edges.isArray()) {
      return ImmutableSet.of();
    }
    ImmutableSet.Builder<Layer1Edge> result = ImmutableSet.builder();
    for (JsonNode edge : edges) {
      JsonNode endpoint1 = edge.path("endpoint1");
      JsonNode endpoint2 = edge.path("endpoint2");
      String node1 = requiredText(endpoint1, "node").toLowerCase(Locale.ROOT);
      String iface1 = requiredText(endpoint1, "interface");
      String node2 = requiredText(endpoint2, "node").toLowerCase(Locale.ROOT);
      String iface2 = requiredText(endpoint2, "interface");
      result.add(new Layer1Edge(node1, iface1, node2, iface2));
      result.add(new Layer1Edge(node2, iface2, node1, iface1));
    }
    return result.build();
  }

  private static void validateNode(JsonNode node, String nodeId) {
    Set<String> ipSpaces = uniqueNames(node.path("ipSpaces"), "IP space", nodeId);
    Set<String> acls = uniqueNames(node.path("acls"), "ACL", nodeId);
    Set<String> vrfs = uniqueNames(node.path("vrfs"), "VRF", nodeId);
    for (JsonNode ipSpace : iterable(node.path("ipSpaces"))) {
      validateIpSpace(ipSpace.path("value"), ipSpaces, nodeId);
    }
    validateIpSpaceCycles(node.path("ipSpaces"), nodeId);
    Set<String> lineIds = new HashSet<>();
    for (JsonNode acl : iterable(node.path("acls"))) {
      Set<Integer> lineOrders = new HashSet<>();
      for (JsonNode line : requiredArray(acl, "lines")) {
        String lineId = requiredText(line, "id");
        checkArgument(
            lineIds.add(lineId), "Duplicate ACL line ID '%s' on node '%s'", lineId, nodeId);
        JsonNode lineOrder = line.get("lineOrder");
        checkArgument(
            lineOrder != null && lineOrder.canConvertToInt() && lineOrder.asInt() >= 0,
            "ACL line '%s' has invalid lineOrder",
            lineId);
        checkArgument(
            lineOrders.add(lineOrder.asInt()),
            "Duplicate lineOrder '%s' in ACL '%s'",
            lineOrder.asInt(),
            requiredText(acl, "name"));
        checkArgument(
            Set.of("PERMIT", "DENY").contains(requiredText(line, "action")),
            "ACL line '%s' has unsupported action",
            lineId);
        requiredText(line, "description");
        checkArgument(
            Set.of(
                    "PRIMARY_FORWARD",
                    "STATEFUL_RETURN_APPROXIMATION",
                    "RELATED_TRAFFIC_APPROXIMATION",
                    "DEFAULT_DENY",
                    "GENERATED_INFRASTRUCTURE_RULE",
                    "OTHER_DERIVED_RULE")
                .contains(requiredText(line, "compilationRole")),
            "ACL line '%s' has unsupported compilationRole",
            lineId);
        JsonNode primary = line.get("primarySourceRule");
        checkArgument(
            primary != null && primary.isObject(),
            "ACL line '%s' is missing primarySourceRule",
            lineId);
        requiredText(primary, "id");
        for (JsonNode sourceObject : iterable(line.path("sourceObjects"))) {
          checkArgument(
              sourceObject.isObject(), "ACL line '%s' has an invalid source object", lineId);
          requiredText(sourceObject, "id");
        }
        validateIpSpace(line.path("sourceIpSpace"), ipSpaces, nodeId);
        validateIpSpace(line.path("destinationIpSpace"), ipSpaces, nodeId);
        if (line.has("ipProtocol")) {
          checkArgument(
              Set.of("TCP", "UDP", "ICMP").contains(requiredText(line, "ipProtocol")),
              "ACL line '%s' has unsupported ipProtocol",
              lineId);
        }
        validateRanges(line, "sourcePorts", lineId);
        validateRanges(line, "destinationPorts", lineId);
      }
    }
    for (JsonNode acl : iterable(node.path("acls"))) {
      for (JsonNode line : requiredArray(acl, "lines")) {
        String lineId = requiredText(line, "id");
        for (JsonNode derivedId : iterable(line.path("derivedFromGeneratedRuleIds"))) {
          checkArgument(
              derivedId.isTextual() && lineIds.contains(derivedId.asText()),
              "ACL line '%s' references missing generated rule '%s'",
              lineId,
              derivedId.asText());
        }
      }
    }
    Set<String> interfaceNames = new HashSet<>();
    for (JsonNode iface : iterable(node.path("interfaces"))) {
      String name = requiredText(iface, "name");
      checkArgument(
          interfaceNames.add(name), "Duplicate interface '%s' on node '%s'", name, nodeId);
      String vrf = iface.path("vrf").asText(Configuration.DEFAULT_VRF_NAME);
      checkArgument(vrfs.contains(vrf), "Interface '%s' references missing VRF '%s'", name, vrf);
      validateAclReference(iface, "incomingFilter", acls, name);
      validateAclReference(iface, "outgoingFilter", acls, name);
      checkArgument(
          !(iface.has("address") && iface.has("addresses")),
          "Interface '%s' cannot define both address and addresses",
          name);
      if (iface.has("address")) {
        ConcreteInterfaceAddress.parse(requiredText(iface, "address"));
      }
      if (iface.has("addresses")) {
        JsonNode addresses = requiredArray(iface, "addresses");
        checkArgument(!addresses.isEmpty(), "Interface '%s' has an empty addresses list", name);
        for (JsonNode address : addresses) {
          checkArgument(address.isTextual(), "Interface '%s' has an invalid address", name);
          ConcreteInterfaceAddress.parse(address.asText());
        }
      }
    }
    for (JsonNode route : iterable(node.path("staticRoutes"))) {
      Prefix.parse(requiredText(route, "network"));
      String vrf = route.path("vrf").asText(Configuration.DEFAULT_VRF_NAME);
      checkArgument(vrfs.contains(vrf), "Static route references missing VRF '%s'", vrf);
      checkArgument(
          route.has("nextHopIp") ^ route.has("nextHopInterface"),
          "Static route '%s' must have exactly one next hop",
          requiredText(route, "network"));
      if (route.has("nextHopIp")) {
        Ip.parse(requiredText(route, "nextHopIp"));
      } else {
        String nextHopInterface = requiredText(route, "nextHopInterface");
        checkArgument(
            interfaceNames.contains(nextHopInterface),
            "Static route '%s' references missing interface '%s'",
            requiredText(route, "network"),
            nextHopInterface);
      }
    }
  }

  private static void validateIpSpaceCycles(JsonNode definitions, String nodeId) {
    Map<String, JsonNode> byName = new HashMap<>();
    for (JsonNode definition : iterable(definitions)) {
      byName.put(requiredText(definition, "name"), definition.path("value"));
    }
    Set<String> complete = new HashSet<>();
    for (String name : byName.keySet()) {
      validateIpSpaceCycle(name, byName, new HashSet<>(), complete, nodeId);
    }
  }

  private static void validateIpSpaceCycle(
      String name,
      Map<String, JsonNode> definitions,
      Set<String> visiting,
      Set<String> complete,
      String nodeId) {
    if (complete.contains(name)) {
      return;
    }
    checkArgument(
        visiting.add(name), "Cyclic IP-space reference involving '%s' on node '%s'", name, nodeId);
    visitIpSpaceReferences(
        definitions.get(name),
        reference -> validateIpSpaceCycle(reference, definitions, visiting, complete, nodeId));
    visiting.remove(name);
    complete.add(name);
  }

  private static void visitIpSpaceReferences(
      JsonNode value, java.util.function.Consumer<String> consumer) {
    String type = requiredText(value, "type");
    if (type.equals("reference")) {
      consumer.accept(requiredText(value, "name"));
    } else if (type.equals("union")) {
      for (JsonNode member : requiredArray(value, "members")) {
        visitIpSpaceReferences(member, consumer);
      }
    }
  }

  private static void validateRanges(JsonNode line, String field, String lineId) {
    if (!line.has(field)) {
      return;
    }
    for (JsonNode range : requiredArray(line, field)) {
      int start = range.isInt() ? range.asInt() : range.path("start").asInt(-1);
      int end = range.isInt() ? range.asInt() : range.path("end").asInt(-1);
      checkArgument(
          start >= 0 && start <= end && end <= 65535,
          "ACL line '%s' has invalid %s range",
          lineId,
          field);
    }
  }

  private static void validateAclReference(
      JsonNode iface, String field, Set<String> acls, String interfaceName) {
    if (iface.has(field)) {
      String acl = requiredText(iface, field);
      checkArgument(
          acls.contains(acl), "Interface '%s' references missing ACL '%s'", interfaceName, acl);
    }
  }

  private static Set<String> uniqueNames(JsonNode values, String kind, String nodeId) {
    Set<String> names = new HashSet<>();
    for (JsonNode value : iterable(values)) {
      String name = requiredText(value, "name");
      checkArgument(names.add(name), "Duplicate %s '%s' on node '%s'", kind, name, nodeId);
    }
    if (kind.equals("VRF") && names.isEmpty()) {
      names.add(Configuration.DEFAULT_VRF_NAME);
    }
    return names;
  }

  private static void validateIpSpace(JsonNode value, Set<String> names, String nodeId) {
    checkArgument(value.isObject(), "IP space on node '%s' must be an object", nodeId);
    String type = requiredText(value, "type");
    switch (type) {
      case "ip":
        Ip.parse(requiredText(value, "value"));
        return;
      case "prefix":
        Prefix.parse(requiredText(value, "value"));
        return;
      case "reference":
        String name = requiredText(value, "name");
        checkArgument(
            names.contains(name), "Unresolved IP-space reference '%s' on node '%s'", name, nodeId);
        return;
      case "union":
        JsonNode members = requiredArray(value, "members");
        checkArgument(!members.isEmpty(), "Empty IP-space union on node '%s'", nodeId);
        for (JsonNode member : members) {
          validateIpSpace(member, names, nodeId);
        }
        return;
      default:
        throw new IllegalArgumentException(
            String.format("Unsupported IP-space operation '%s' on node '%s'", type, nodeId));
    }
  }

  private static String sourcePlatform(JsonNode node) {
    String value = requiredText(node, "sourcePlatform");
    checkArgument(
        Set.of("GENERIC", "CISCO_ACI", "NUTANIX_FLOW", "VMWARE_NSX_T").contains(value),
        "Unsupported sourcePlatform '%s'",
        value);
    return value;
  }

  private static String syntheticRole(JsonNode node) {
    String value = requiredText(node, "syntheticRole");
    checkArgument(
        Set.of(
                "GENERIC_POLICY_BOUNDARY",
                "ACI_CONTRACT_BOUNDARY",
                "DISTRIBUTED_FIREWALL",
                "GATEWAY_FIREWALL",
                "VIRTUAL_ROUTER")
            .contains(value),
        "Unsupported syntheticRole '%s'",
        value);
    return value;
  }

  private static JsonNode requiredArray(JsonNode node, String field) {
    JsonNode value = node.get(field);
    checkArgument(value != null && value.isArray(), "Missing or invalid array '%s'", field);
    return value;
  }

  private static String requiredText(JsonNode node, String field) {
    JsonNode value = node.get(field);
    checkArgument(
        value != null && value.isTextual() && !value.asText().isEmpty(),
        "Missing or invalid string '%s'",
        field);
    return value.asText();
  }

  private static Iterable<JsonNode> iterable(JsonNode value) {
    return value != null && value.isArray() ? value : ImmutableList.of();
  }

  private final String _documentText;
  private transient Set<Layer1Edge> _layer1Edges;
  private String _hostname;

  private CompiledPolicyConfiguration(
      String filename, String documentText, String snapshotId, Set<Layer1Edge> layer1Edges) {
    _filename = filename;
    _documentText = documentText;
    _layer1Edges = ImmutableSet.copyOf(layer1Edges);
    _hostname = "compiled-policy-" + snapshotId;
  }

  private void defineSourceRuleStructures(JsonNode document) {
    for (JsonNode node : requiredArray(document, "nodes")) {
      for (JsonNode acl : iterable(node.path("acls"))) {
        for (JsonNode line : requiredArray(acl, "lines")) {
          defineSingleLineStructure(
              CompiledPolicyStructureType.SOURCE_RULE,
              requiredText(line.path("primarySourceRule"), "id"),
              1);
          for (JsonNode sourceObject : iterable(line.path("sourceObjects"))) {
            defineSingleLineStructure(
                CompiledPolicyStructureType.SOURCE_OBJECT, requiredText(sourceObject, "id"), 1);
          }
        }
      }
    }
  }

  @Override
  public String getHostname() {
    return _hostname;
  }

  @Override
  public Set<Layer1Edge> getLayer1Edges() {
    if (_layer1Edges == null) {
      try {
        _layer1Edges =
            toLayer1Edges(BatfishObjectMapper.mapper().readTree(_documentText).path("layer1Edges"));
      } catch (IOException e) {
        throw new IllegalStateException("Failed to reconstruct compiled-policy layer-1 edges", e);
      }
    }
    return _layer1Edges;
  }

  @Override
  public void setHostname(String hostname) {
    _hostname = hostname;
  }

  @Override
  public void setVendor(ConfigurationFormat format) {
    checkArgument(format == ConfigurationFormat.COMPILED_POLICY, "Unexpected format %s", format);
  }

  @Override
  public List<Configuration> toVendorIndependentConfigurations() throws VendorConversionException {
    try {
      JsonNode document = BatfishObjectMapper.mapper().readTree(_documentText);
      emitCompatibilityWarnings(document.path("compatibility"));
      List<Configuration> configurations = new ArrayList<>();
      List<JsonNode> orderedNodes = new ArrayList<>();
      requiredArray(document, "nodes").forEach(orderedNodes::add);
      orderedNodes.sort((a, b) -> requiredText(a, "id").compareTo(requiredText(b, "id")));
      for (JsonNode node : orderedNodes) {
        configurations.add(convertNode(node));
      }
      return ImmutableList.copyOf(configurations);
    } catch (RuntimeException | IOException e) {
      throw new VendorConversionException("Failed to convert compiled-policy document", e);
    }
  }

  private void emitCompatibilityWarnings(JsonNode compatibility) {
    if (_w == null) {
      return;
    }
    for (JsonNode feature : requiredArray(compatibility, "partiallySupportedFeatures")) {
      _w.redFlagf("Compiled-policy feature is only partially supported: %s", feature.asText());
    }
    for (JsonNode warning : requiredArray(compatibility, "warnings")) {
      _w.redFlagf("Compiled-policy producer warning: %s", warning.asText());
    }
  }

  private Configuration convertNode(JsonNode node) {
    Configuration c =
        Configuration.builder()
            .setHostname(requiredText(node, "hostname"))
            .setConfigurationFormat(ConfigurationFormat.COMPILED_POLICY)
            .setDeviceModel(deviceModel(sourcePlatform(node), syntheticRole(node)))
            .setDefaultCrossZoneAction(LineAction.DENY)
            .setDefaultInboundAction(LineAction.DENY)
            .build();
    for (JsonNode vrfNode : iterable(node.path("vrfs"))) {
      Vrf.builder().setName(requiredText(vrfNode, "name")).setOwner(c).build();
    }
    if (c.getVrfs().isEmpty()) {
      Vrf.builder().setName(Configuration.DEFAULT_VRF_NAME).setOwner(c).build();
    }
    for (JsonNode named : iterable(node.path("ipSpaces"))) {
      c.getIpSpaces().put(requiredText(named, "name"), toIpSpace(named.path("value")));
    }
    for (JsonNode aclNode : iterable(node.path("acls"))) {
      List<org.batfish.datamodel.AclLine> lines = new ArrayList<>();
      List<JsonNode> orderedLines = new ArrayList<>();
      requiredArray(aclNode, "lines").forEach(orderedLines::add);
      orderedLines.sort(
          (a, b) -> Integer.compare(a.path("lineOrder").asInt(), b.path("lineOrder").asInt()));
      for (JsonNode line : orderedLines) {
        lines.add(toAclLine(line));
      }
      IpAccessList.builder()
          .setOwner(c)
          .setName(requiredText(aclNode, "name"))
          .setSourceName(requiredText(aclNode, "name"))
          .setSourceType("compiled policy")
          .setLines(lines)
          .build();
    }
    for (JsonNode ifaceNode : iterable(node.path("interfaces"))) {
      Interface.Builder builder =
          Interface.builder()
              .setOwner(c)
              .setName(requiredText(ifaceNode, "name"))
              .setType(InterfaceType.PHYSICAL)
              .setVrf(
                  c.getVrfs().get(ifaceNode.path("vrf").asText(Configuration.DEFAULT_VRF_NAME)));
      if (ifaceNode.has("address")) {
        builder.setAddress(ConcreteInterfaceAddress.parse(requiredText(ifaceNode, "address")));
      } else if (ifaceNode.has("addresses")) {
        List<InterfaceAddress> addresses = new ArrayList<>();
        for (JsonNode address : requiredArray(ifaceNode, "addresses")) {
          addresses.add(ConcreteInterfaceAddress.parse(address.asText()));
        }
        builder.setAddresses(addresses.get(0), addresses.subList(1, addresses.size()));
      }
      if (ifaceNode.has("incomingFilter")) {
        builder.setIncomingFilter(
            c.getIpAccessLists().get(requiredText(ifaceNode, "incomingFilter")));
      }
      if (ifaceNode.has("outgoingFilter")) {
        builder.setOutgoingFilter(
            c.getIpAccessLists().get(requiredText(ifaceNode, "outgoingFilter")));
      }
      builder.build();
    }
    for (JsonNode routeNode : iterable(node.path("staticRoutes"))) {
      StaticRoute.Builder builder =
          StaticRoute.builder()
              .setNetwork(Prefix.parse(requiredText(routeNode, "network")))
              .setAdministrativeCost(routeNode.path("administrativeCost").asLong(1));
      if (routeNode.has("nextHopIp")) {
        builder.setNextHopIp(Ip.parse(requiredText(routeNode, "nextHopIp")));
      } else {
        builder.setNextHopInterface(requiredText(routeNode, "nextHopInterface"));
      }
      c.getVrfs()
          .get(routeNode.path("vrf").asText(Configuration.DEFAULT_VRF_NAME))
          .getStaticRoutes()
          .add(builder.build());
    }
    return c;
  }

  private ExprAclLine toAclLine(JsonNode line) {
    String id = requiredText(line, "id");
    String role = requiredText(line, "compilationRole");
    JsonNode sourceRule = line.path("primarySourceRule");
    String sourceRuleId = requiredText(sourceRule, "id");
    String displayName = sourceRule.path("name").asText(sourceRuleId);
    VendorStructureId structureId =
        new VendorStructureId(_filename, SOURCE_RULE_STRUCTURE_TYPE, sourceRuleId);
    TraceElement.Builder traceBuilder =
        TraceElement.builder()
            .add(
                "Compiled rule "
                    + id
                    + " ("
                    + role
                    + "): "
                    + requiredText(line, "description")
                    + "; derived directly from source rule ")
            .add(displayName, structureId);
    for (JsonNode sourceObject : iterable(line.path("sourceObjects"))) {
      String sourceObjectId = requiredText(sourceObject, "id");
      traceBuilder
          .add("; source object ")
          .add(
              sourceObject.path("name").asText(sourceObjectId),
              new VendorStructureId(
                  _filename,
                  CompiledPolicyStructureType.SOURCE_OBJECT.getDescription(),
                  sourceObjectId));
    }
    HeaderSpace.Builder header = HeaderSpace.builder();
    header.setSrcIps(toIpSpace(line.path("sourceIpSpace")));
    header.setDstIps(toIpSpace(line.path("destinationIpSpace")));
    if (line.has("ipProtocol")) {
      header.setIpProtocols(IpProtocol.valueOf(requiredText(line, "ipProtocol")));
    }
    if (line.has("sourcePorts")) {
      header.setSrcPorts(toRanges(requiredArray(line, "sourcePorts")));
    }
    if (line.has("destinationPorts")) {
      header.setDstPorts(toRanges(requiredArray(line, "destinationPorts")));
    }
    if (line.has("icmpType")) {
      header.setIcmpTypes(line.path("icmpType").asInt());
    }
    if (line.has("icmpCode")) {
      header.setIcmpCodes(line.path("icmpCode").asInt());
    }
    return ExprAclLine.builder()
        .setName(id)
        .setAction(LineAction.valueOf(requiredText(line, "action")))
        .setMatchCondition(new MatchHeaderSpace(header.build()))
        .setTraceElement(traceBuilder.build())
        .setVendorStructureId(structureId)
        .build();
  }

  private static List<SubRange> toRanges(JsonNode ranges) {
    List<SubRange> result = new ArrayList<>();
    for (JsonNode range : ranges) {
      if (range.isInt()) {
        result.add(SubRange.singleton(range.asInt()));
      } else {
        result.add(new SubRange(range.path("start").asInt(), range.path("end").asInt()));
      }
    }
    return result;
  }

  private static IpSpace toIpSpace(JsonNode value) {
    switch (requiredText(value, "type")) {
      case "ip":
        return Ip.parse(requiredText(value, "value")).toIpSpace();
      case "prefix":
        return Prefix.parse(requiredText(value, "value")).toIpSpace();
      case "reference":
        return new IpSpaceReference(requiredText(value, "name"));
      case "union":
        AclIpSpace.Builder union = AclIpSpace.builder();
        for (JsonNode member : requiredArray(value, "members")) {
          union.thenPermitting(toIpSpace(member));
        }
        return union.build();
      default:
        throw new IllegalArgumentException("Unsupported IP-space operation");
    }
  }

  private static DeviceModel deviceModel(String platform, String role) {
    if (platform.equals("CISCO_ACI") && role.equals("ACI_CONTRACT_BOUNDARY")) {
      return DeviceModel.CISCO_ACI_CONTRACT_BOUNDARY;
    }
    if (platform.equals("NUTANIX_FLOW") && role.equals("DISTRIBUTED_FIREWALL")) {
      return DeviceModel.NUTANIX_FLOW_DISTRIBUTED_FIREWALL;
    }
    if (platform.equals("VMWARE_NSX_T") && role.equals("DISTRIBUTED_FIREWALL")) {
      return DeviceModel.VMWARE_NSX_T_DISTRIBUTED_FIREWALL;
    }
    return DeviceModel.GENERIC_COMPILED_POLICY;
  }
}
